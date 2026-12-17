from __future__ import annotations

import logging
import time
from typing import Optional, Any, Sequence
import httpx

from app.config.settings import settings
from app.service.optimize.candidate_reuse import invocation, current as reuse_current
from app.dto.optimization.engine.problem_request import ProblemRequest
from app.dto.optimization.engine.engine_response import (
    EngineOptimizationResponse,
    PlacementData,
    UnplacedData,
    MetricsData,
)
from app.service.auth.keycloak_token_provider import KeycloakTokenProvider



from app.ml.lumo_scorer import get_lumo_scorer, uses_lumo

from app.service.optimize.candidate_plans import (
    LayoutStrategy,
    axle_balance_target_x,
    layout_strategies_for,
    pick_candidates,
)
from app.service.optimize.build_order import lifo_pair_ok, review3_build_key
from app.service.optimize.stop_zone_calculator import StopZoneCalculator
from app.dto.optimization.engine.zone_data import ZoneData, StopZoneCalculationResponse
from app.constant.optimization.violation_codes import LIFO_BLOCKED, MUST_LOAD_UNPLACED
from app.service.optimize.load_balance_search import LoadBalanceSearch, validate_plan
from app.service.optimize.load_order import loading_order
from app.service.optimize import plan_score
from app.service.optimize import job_progress
from app.service.optimize import review3_plans
from app.service.optimize.placement_facts import annotate_result
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.unload_feasibility_validator import (
    UnloadFeasibilityValidator,
)

logger = logging.getLogger(__name__)


def _debug_log(*parts) -> None:
    logger.debug(" ".join(str(part) for part in parts).strip())


def must_load_missing(problem: ProblemRequest, placements) -> list[str]:
    """H13: mã các kiện must_load không có trong phương án (rỗng = đạt). Review 3 (PACKING_REVIEW3) bỏ luật kiện bắt
    buộc: luôn rỗng — không chặn phương án, không dựng hai lượt."""
    if ConstraintEngine.review3():
        return []
    placed = {str(p.package_id) for p in placements}
    return [str(p.id) for p in problem.packages if p.must_load and str(p.id) not in placed]


# Khoá nhóm kiện / khung xếp cả thùng của bộ dựng EP (nội bộ). Không bao giờ ra stop_zone_id hay danh sách vùng.
WHOLE_BAY_ID = "__bay__"


def _lifo_code() -> str:
    return LIFO_BLOCKED if ConstraintEngine.physics_v2() else "MULTI_DROP_LIFO_VIOLATION"


SA_END_MARGIN_SEC = 1.0   # M10: SA lmai (gồm bước kiểm của nó) xong trước hạn chót của job ít nhất từng ấy giây
LMAI_TARGET_BASE_LIMIT_SEC = 60.0   # giới hạn job mà LMAI_JOB_TARGET_SEC được đo


def check_reserve_sec(problem: ProblemRequest) -> float:
    """M8: thời gian giữ lại cho bước kiểm phương án = max(MIN, RATIO × time_limit_sec), không quá nửa giới hạn.
    RATIO <= 0 tắt (bộ dựng chạy tới hạn chót như trước)."""
    ratio = float(settings.OPTIMIZATION_CHECK_RESERVE_RATIO)
    if ratio <= 0:
        return 0.0
    limit = max(float(problem.time_limit_sec or 60), 1)
    return min(max(float(settings.OPTIMIZATION_CHECK_RESERVE_MIN_SEC), ratio * limit), limit / 2)


def lmai_target(start: float, deadline: float) -> float:
    """Hạn cho các bước tối ưu thêm mới (SA lmai, biết tính trước, Lumo Ultimate): min(hạn job, lúc bắt đầu job +
    LMAI_JOB_TARGET_SEC × max(1, giới hạn của job / LMAI_TARGET_BASE_LIMIT_SEC)).
    LMAI_JOB_TARGET_SEC (45 s) được đo với giới hạn 60 s; LoadMasterService cho giới hạn tăng theo số kiện (07/12/2026:
    90 / 120 / 180 s) thì mục tiêu giãn cùng tỉ lệ (120 s → 90 s, 180 s → 135 s) để các bước này dùng được phần thời gian
    thêm. Giới hạn ≤ 60 s: như trước."""
    limit = max(0.0, deadline - start)
    scale = max(1.0, limit / LMAI_TARGET_BASE_LIMIT_SEC)
    return min(deadline, start + float(settings.LMAI_JOB_TARGET_SEC) * scale)


class OptimizationClient:
    """
    Client tương tác với Optimization Engine.
    Hỗ trợ:
      1. In-process zone-aware 3D heuristic packing với Extreme Points (EP) và ConstraintEngine (S5b-04)
      2. External HTTP call qua httpx với Bearer token từ Keycloak
    """

    def __init__(
        self,
        token_provider: Optional[Any] = None,
        engine_url: Optional[str] = None,
        timeout_sec: Optional[int] = None,
        http_client: Optional[httpx.AsyncClient] = None,
    ):
        # self.token_provider = token_provider or KeycloakTokenProvider()
# Không khởi tạo Keycloak khi chỉ chạy solver nội bộ.
        self.token_provider = token_provider
        self.engine_url = engine_url or settings.OPTIMIZATION_ENGINE_URL
        self.timeout_sec = timeout_sec or settings.OPTIMIZATION_ENGINE_TIMEOUT_SEC
        self.http_client = http_client

    async def solve(self, problem: ProblemRequest) -> EngineOptimizationResponse:
        """
        Giải bài toán tối ưu.
        Nếu http_client được inject hoặc engine_url được cấu hình, thực hiện gọi HTTP.
        Nếu không thành công hoặc cấu hình in-process, chạy thuật toán nội bộ.
        """
        if self.http_client is not None or self.engine_url:
            return self._validated_remote(problem, await self._solve_http(problem))
        return self.solve_candidates(problem)

    @invocation(fresh=True)
    def solve_candidates(self, problem: ProblemRequest) -> EngineOptimizationResponse:
        """
        Một job ra ba phương án ứng viên A · B · C (MAX_VOLUME, AXLE_BALANCE, MIN_REHANDLING).
        Xếp thử vài cách (mỗi cách vẫn qua HC-01 → HC-12), rồi mỗi mục tiêu chọn cách tốt nhất
        theo chỉ số của chính nó. Các cách được thử theo hạng thuật toán của job
        (AlgorithmTierService.plan_algorithms_for):
          BASIC    EP + DBLF, bốn chiến lược.
          PRO      + SA (metaheuristic.py) từ cách xếp EP tốt nhất, giải mã bằng chính bộ dựng EP + DBLF.
          ULTIMATE + mô hình Lumo-R1 và Lumo-R1.1 tự xếp (lumo_models.py),
                   mọi chỗ đặt của AI được kiểm lại bằng ConstraintEngine.
                   Lumo Ultimate (lmai_ultimate.py, khi algorithm_tier_service.lumo_ultimate_on()): chạy trước, đã chạy
                   thì thay Lumo-R1 / R1.1 + SA lmai.
        (D2, 26/11/2026: GA, EP_LUMO_R1_1, LUMO_R2 chỉ chạy khi TIER_LEGACY_ALGORITHMS_ENABLED bật.)
        Mỗi cách xếp mang mã thuật toán đã sinh ra nó (`algorithm_name`). Giới hạn thời gian
        của job áp cho cả lượt: hết giờ thì dừng thử cách mới, cách đầu luôn được chạy.
        Kết quả trả về là phương án A, kèm cả ba ở `candidates`.
        """
        from app.constant.optimization.plan_algorithm import PlanAlgorithm
        from app.service.optimize.algorithm_tier_service import AlgorithmTierService

        start = time.monotonic()
        deadline = start + max(int(problem.time_limit_sec or 60), 1)
        reuse_current().deadline = deadline
        allowed = AlgorithmTierService.plan_algorithms_for(problem.algorithm_name)
        tried: list[str] = []
        layouts: list[EngineOptimizationResponse] = []
        ep_runs: list[tuple[str, EngineOptimizationResponse]] = []
        # Cách xếp mang nhãn EP_DBLF phải là EP thuần: gói có Lumo chấm điểm thì tắt nó ở đây
        # (Lumo-R1.1 chấm chỗ đặt là một cách xếp riêng, EP_LUMO_R1_1).
        ep_kwargs = {"use_lumo_scorer": False} if uses_lumo(problem.algorithm_name) else {}
        job_progress.stage(job_progress.BUILDING, PlanAlgorithm.EP_DBLF.value)
        reserve = check_reserve_sec(problem)
        lmai_built = False
        built = None
        if settings.OPTIMIZATION_LMAI_BUILDER_ENABLED:
            # M9 (D1): bộ dựng chung của LoadMaster_AI; không ra cách xếp nào qua kiểm thì chạy bộ dựng cũ bên dưới.
            from app.service.optimize.lmai_builder import build_layouts

            try:
                built = build_layouts(problem, self, deadline - reserve)
            except Exception as exc:  # bộ dựng mới hỏng không được làm hỏng job
                logger.warning("lmai builder failed, falling back to EP: %s", exc)
                built = None
            if built is not None and built.layouts:
                layouts += built.layouts
                for layout in built.layouts:
                    job_progress.layout_done(layout)
                ep_runs += built.ep_runs
                lmai_built = True
            elif built is not None:
                logger.info("lmai builder: no layout (%s %s), falling back to EP", built.skipped, built.rejected)
            if lmai_built and review3_plans.active():
                # Review 3 bước 4.4: dồn nén và xếp nốt các bản dựng; bản đổi được thành một cách xếp nữa của job.
                try:
                    for layout in review3_plans.improved_layouts(self, problem, built, deadline - reserve):
                        layouts.append(layout)
                        job_progress.layout_done(layout)
                except Exception as exc:  # bước cải thiện hỏng không được làm hỏng job
                    logger.warning("Review 3 improve step failed: %s", exc)
        for strategy in layout_strategies_for(problem.vehicle):
            if lmai_built:   # M9: đã có cách xếp từ bộ dựng lmai
                break
            # M8: không mở lượt mới khi phần còn lại chỉ đủ cho bước kiểm của lượt đó.
            if layouts and time.monotonic() >= deadline - reserve:
                break
            layout = self.solve_in_process(problem, strategy=strategy, job_deadline=deadline, **ep_kwargs)
            layout = layout.model_copy(update={"algorithm_name": PlanAlgorithm.EP_DBLF.value})
            layouts.append(layout)
            job_progress.layout_done(layout)
            ep_runs.append((strategy, layout))
        tried.append(PlanAlgorithm.EP_DBLF.value)

        if len(allowed) > 1 and time.monotonic() < deadline:
            layouts += self._advanced_layouts(problem, allowed, ep_runs, start, deadline, tried,
                                              lmai=built if lmai_built else None)

        layouts = self._fill_time_limited(problem, layouts, deadline)

        if review3_plans.active():
            # Review 3 (mục 9): tối đa ba phương án Gọn nhất · Gom theo điểm giao · Vững nhất theo r3_plan — gói không
            # tìm kiếm (BASIC) đúng một; không điểm J, kèm chỉ số và phân loại khi thiếu kiện.
            job_progress.stage(job_progress.SELECTING)
            candidates = review3_plans.candidates(problem, layouts, single=len(allowed) == 1)
            logger.info("Optimization (Review 3) tier=%s tried=%s layouts=%d chosen=%s", problem.algorithm_name or
                        "EP_DBLF", tried, len(layouts), [(c.plan_name, c.result.algorithm_name) for c in candidates])
            head = candidates[0].result
            total_ms = int((time.monotonic() - start) * 1000)
            return head.model_copy(update={
                "metrics": head.metrics.model_copy(update={"computation_ms": total_ms}),
                "candidates": candidates,
                "algorithms_tried": tried,
            })

        job_progress.stage(job_progress.SELECTING)
        selection_start = time.perf_counter()
        candidates = pick_candidates(layouts, problem.vehicle, problem, deadline=deadline)
        selection_sec = time.perf_counter() - selection_start
        # Optional BASIC-only pass is anchored on the COMPLETE original assignment.
        # It never enters ep_runs/lm_results or any advanced producer's seed pool.
        from app.service.optimize.priority_generation import refine_inline
        candidates = refine_inline(problem, self, built if lmai_built else None, layouts,
                                   candidates, deadline, reserve, selection_sec, allowed)
        if plan_score.enabled():
            # Optional explanations are atomic per result; never renew a timeout's budget.
            annotated = []
            for c in candidates:
                if time.monotonic() >= deadline:
                    annotated.append(c)
                    continue
                result = annotate_result(problem, c.result, score_data=c.result.plan_score)
                annotated.append(c.model_copy(update={"result": result}) if time.monotonic() < deadline else c)
            candidates = annotated
        logger.info(
            "Optimization tier=%s tried=%s layouts=%d chosen A/B/C=%s",
            problem.algorithm_name or "EP_DBLF",
            tried,
            len(layouts),
            [c.result.algorithm_name for c in candidates],
        )
        head = candidates[0].result
        total_ms = int((time.monotonic() - start) * 1000)
        return head.model_copy(update={
            "metrics": head.metrics.model_copy(update={"computation_ms": total_ms}),
            "candidates": candidates,
            "algorithms_tried": tried,
        })

    def _fill_time_limited(
        self,
        problem: ProblemRequest,
        layouts: list[EngineOptimizationResponse],
        deadline: float,
    ) -> list[EngineOptimizationResponse]:
        """
        Xếp nốt (fill_remaining.py, 07/12/2026): cách xếp nhiều kiện nhất trong số các cách còn kiện bị bỏ vì hết giờ
        được xếp nốt bằng lượt tham lam nhanh và kiểm lại toàn bộ; qua thì thay cách xếp đó. Chạy tới hạn job + grace
        (đã quá hạn thì từ lúc này + grace), grace = min(OPTIMIZATION_FILL_GRACE_SEC, OPTIMIZATION_FILL_GRACE_RATIO ×
        time_limit_sec) — job vượt giới hạn không quá 60 % giới hạn, kẹp 180 s (300 s → 180 s). Grace = 0 tắt. Lỗi không làm hỏng job.
        """
        limit = max(float(problem.time_limit_sec or 60), 1)
        grace = min(float(settings.OPTIMIZATION_FILL_GRACE_SEC), float(settings.OPTIMIZATION_FILL_GRACE_RATIO) * limit)
        if grace <= 0 or not layouts:
            return layouts
        from app.service.optimize.fill_remaining import fill_remaining, time_limited

        pending = [i for i, layout in enumerate(layouts) if time_limited(layout)]
        if not pending:
            return layouts
        if review3_plans.active():   # Review 3: cùng hàm so sánh với mọi chỗ chọn phương án (r3_plan.compare_key)
            best = review3_plans.best_index(problem, layouts, pending)
        else:
            best = max(pending, key=lambda i: (len(layouts[i].placements), -i))
        try:
            filled = fill_remaining(problem, layouts[best], self, max(deadline, time.monotonic()) + grace)
        except Exception as exc:  # xếp nốt hỏng không được làm hỏng job
            logger.warning("fill remaining failed: %s", exc)
            return layouts
        if filled is None:
            return layouts
        job_progress.layout_done(filled)
        return [filled if i == best else layout for i, layout in enumerate(layouts)]

    def _advanced_layouts(
        self,
        problem: ProblemRequest,
        allowed: list[str],
        ep_runs: list[tuple[str, EngineOptimizationResponse]],
        start: float,
        deadline: float,
        tried: list[str],
        lmai=None,
    ) -> list[EngineOptimizationResponse]:
        """
        Cách xếp của gói PRO / ULTIMATE. Thứ tự: mô hình AI greedy (mỗi mô hình một lượt cố định),
        EP + Lumo-R1.1, rồi GA → SA dùng phần thời gian còn lại (tối đa ngân sách trong settings).
        M10: cờ OPTIMIZATION_LMAI_SA_ENABLED và bước EP đã dựng bằng bộ dựng lmai (`lmai`) → SA tối đa J trên bộ dựng
        lmai thay cho GA + SA cũ (lmai_sa.py).
        Lumo Ultimate (mã LUMO_ULTIMATE có trong `allowed` và `lmai` đã dựng): chạy đầu tiên; đã chạy (có lượt tìm kiếm)
        thì trả luôn, không chạy Lumo-R1 / R1.1 và SA lmai (cấu hình đã đo: M9 + Lumo Ultimate); lỗi / không chạy được
        chuỗi nào thì các bước dưới chạy như cũ.
        Một bước hỏng (thiếu torch, lỗi mô hình) chỉ bị bỏ qua, không làm hỏng job.
        """
        from app.constant.optimization.plan_algorithm import PlanAlgorithm as P
        from app.service.optimize.metaheuristic import run_ga_sa

        if review3_plans.active():
            # Review 3 (mục 9): một chuỗi mỗi job (ULTIMATE Lumo Ultimate không kho, PRO SA), không Lumo-R1 / R1.1.
            return review3_plans.advanced_layouts(self, problem, allowed, start, deadline, tried, lmai=lmai,
                                                  ep_runs=ep_runs)
        layouts: list[EngineOptimizationResponse] = []
        if P.LUMO_ULTIMATE.value in allowed and lmai is not None and time.monotonic() < deadline:
            # Lumo Ultimate (lmai_ultimate.py): đã chạy thì thay Lumo-R1 / R1.1 + SA (cấu hình đã đo: M9 + Lumo
            # Ultimate); lỗi hoặc không chạy được chuỗi nào thì các bước dưới chạy như cũ.
            from app.service.optimize.lmai_ultimate import run_lumo_ultimate

            job_progress.stage(job_progress.IMPROVING, P.LUMO_ULTIMATE.value)
            try:
                meta = run_lumo_ultimate(problem, self, lmai, lmai_target(start, deadline) - SA_END_MARGIN_SEC)
                if meta.tried:
                    tried.extend(meta.tried)
                    for layout in meta.layouts:
                        job_progress.layout_done(layout)
                    return layouts + meta.layouts
            except Exception as exc:  # Lumo Ultimate hỏng không được làm hỏng job
                logger.warning("Lumo Ultimate failed, falling back to Lumo-R1/R1.1 + SA: %s", exc)
        ai_codes = [c for c in allowed if c in (P.LUMO_R1.value, P.LUMO_R1_1.value, P.LUMO_R2.value)]
        if ai_codes:
            try:
                from app.ml.lumo_models import run_lumo_models

                ai = run_lumo_models(problem, ai_codes, self, deadline=deadline, target=lmai_target(start, deadline))
                tried.extend(code for code in ai.tried)
                layouts += ai.layouts
            except Exception as exc:  # không bao giờ làm hỏng job vì AI
                logger.warning("Lumo models skipped: %s", exc)

        if P.EP_LUMO_R1_1.value in allowed and time.monotonic() < deadline:
            # Kiện ghim vẫn giữ nguyên: Lumo-R1.1 chỉ chọn trong các chỗ đặt hợp lệ của EP.
            scorer = None
            try:
                scorer = get_lumo_scorer()
            except Exception as exc:
                logger.warning("EP_LUMO_R1_1 skipped: %s", exc)
            if scorer is not None:
                job_progress.stage(job_progress.IMPROVING, P.EP_LUMO_R1_1.value)
                layout = self.solve_in_process(problem, strategy=LayoutStrategy.CENTER_FIRST,
                                               use_lumo_scorer=True, quiet=True, job_deadline=deadline)
                layouts.append(layout.model_copy(update={"algorithm_name": P.EP_LUMO_R1_1.value}))
                job_progress.layout_done(layout)
                tried.append(P.EP_LUMO_R1_1.value)
            else:
                logger.info("EP_LUMO_R1_1 skipped: Lumo-R1.1 scorer unavailable (torch or weights missing)")

        if (settings.OPTIMIZATION_LMAI_SA_ENABLED and lmai is not None and P.SA.value in allowed
                and time.monotonic() < deadline):
            from app.service.optimize.lmai_sa import run_lmai_sa

            job_progress.stage(job_progress.IMPROVING, P.SA.value)
            try:
                meta = run_lmai_sa(problem, self, lmai, lmai_target(start, deadline) - SA_END_MARGIN_SEC)
                tried.extend(meta.tried)
                layouts += meta.layouts
                for layout in meta.layouts:
                    job_progress.layout_done(layout)
            except Exception as exc:  # SA mới hỏng không được làm hỏng job
                logger.warning("lmai SA failed: %s", exc)
            return layouts

        if (P.GA.value in allowed or P.SA.value in allowed) and time.monotonic() < deadline:
            # Chuyến lớn: một lần giải mã (một lượt EP + DBLF) có thể mất vài giây, nên ngân sách
            # được nới tới đủ METAHEURISTIC_MIN_DECODES lần giải mã — vẫn trong giới hạn của request.
            decode_sec = max(((r.metrics.computation_ms or 0) / 1000.0 for _, r in ep_runs), default=0.0)
            budget = min(
                max(float(settings.METAHEURISTIC_TIME_BUDGET_SEC),
                    int(settings.METAHEURISTIC_MIN_DECODES) * decode_sec),
                max(0.0, deadline - time.monotonic() - 0.2),
            )
            if budget > 0:
                meta = run_ga_sa(self, problem, ep_runs, budget_sec=budget,
                                 max_evaluations=int(settings.METAHEURISTIC_MAX_EVALUATIONS),
                                 run_sa=P.SA.value in allowed, run_ga=P.GA.value in allowed)
                tried.extend(meta.tried)
                layouts += meta.layouts
        return layouts

    async def _solve_http(self, problem: ProblemRequest) -> EngineOptimizationResponse:
        headers = {}

# Chỉ tạo token provider khi thực sự gọi HTTP.
        if self.token_provider is None:
            self.token_provider = KeycloakTokenProvider()

        token = await self.token_provider.get_service_token()
        headers["Authorization"] = f"Bearer {token}"

        url = f"{self.engine_url.rstrip('/')}/api/v1/optimization/jobs"

        if self.http_client:
            resp = await self.http_client.post(
                url,
                json=problem.model_dump(mode="json"),
                headers=headers,
            )
            resp.raise_for_status()
            return EngineOptimizationResponse.model_validate(resp.json())
        else:
            async with httpx.AsyncClient(timeout=float(self.timeout_sec)) as client:
                resp = await client.post(
                    url,
                    json=problem.model_dump(mode="json"),
                    headers=headers,
                )
                resp.raise_for_status()
                return EngineOptimizationResponse.model_validate(resp.json())

    @staticmethod
    def _validated_remote(problem, result):
        from app.dto.optimization.engine.rotation_contract import validate_result_rotations
        validate_result_rotations(problem, result)
        metadata = {str(p.id): p for p in problem.packages}
        for plan_result in [result, *[candidate.result for candidate in result.candidates]]:
            ids = ([str(p.package_id) for p in plan_result.placements]
                   + [str(p.package_id) for p in plan_result.unplaced])
            if len(ids) != len(set(ids)) or set(ids) != set(metadata):
                raise ValueError("Remote result has invalid package partition")
        # Một hạn cho cả bước kiểm (mọi phương án), tính một lần: trước 04/12/2026 mỗi phương án được hạn mới nên kiểm
        # dỡ hàng chậm có thể kéo bước này tới ~4 × time_limit_sec. Hết giờ → validate_plan trả mã lỗi → không nhận.
        deadline = time.monotonic() + max(float(problem.time_limit_sec or 60), 1)
        for placements in [result.placements, *[candidate.result.placements for candidate in result.candidates]]:
            violations = validate_plan(placements, problem.vehicle, metadata, deadline)
            if violations:
                raise ValueError("Remote result violates hard constraints: " + ",".join(violations))
            if placements and ConstraintEngine.v2_rules() and must_load_missing(problem, placements):
                raise ValueError("Remote result violates hard constraints: " + MUST_LOAD_UNPLACED)
        if plan_score.enabled():
            # M6: J + phân rã + lý do đặt do service tính (không tin số của engine ngoài).
            known = plan_score.profiles()
            result = annotate_result(problem, result).model_copy(update={"candidates": [
                c.model_copy(update={
                    "profile": c.label if c.label in known else None,
                    "result": annotate_result(problem, c.result, profile=known.get(c.label)),
                })
                for c in result.candidates
            ]})
        return result

    def solve_in_process(
        self,
        problem: ProblemRequest,
        strategy: str = LayoutStrategy.CENTER_FIRST,
        order: Optional[Sequence[str]] = None,
        orientation_pref: Optional[dict[str, int]] = None,
        use_lumo_scorer: Optional[bool] = None,
        quiet: bool = False,
        job_deadline: Optional[float] = None,
    ) -> EngineOptimizationResponse:
        """
        Nâng cấp S5b-04: Zone-aware 3D Packing Heuristic với Extreme Points (EP)
        và ConstraintEngine (Fragility, Stacking, Support Area, Rotation, COG, Axle Load).

        `strategy` chỉ đổi thứ tự xét kiện và cách chấm điểm chỗ đặt (xem LayoutStrategy);
        mọi ràng buộc cứng giữ nguyên.

        Lối của metaheuristic (GA / SA giải mã nhiễm sắc thể bằng chính bộ dựng này):
          order             mã kiện theo thứ tự xét; chỉ đổi thứ tự TRONG mỗi vùng điểm giao
                            (vùng vẫn xếp sâu trước, kiện ghim vẫn đặt trước và không xếp lại).
          orientation_pref  mã kiện → chỉ số hướng ưu tiên trong các hướng được phép (lấy theo modulo);
                            có chỗ đặt hợp lệ với hướng đó thì chọn trong số đó, không thì như thường.
                            Vắng hoặc âm: không ưu tiên.
        use_lumo_scorer: True thì Lumo-R1.1 chọn trong các chỗ đặt hợp lệ (nếu nạp được trọng số);
        None giữ cách cũ (theo algorithm_name của job). quiet: tắt bản ghi gỡ lỗi trước HC-11 / HC-12.
        job_deadline: explicit monotonic parent deadline, authoritative when supplied.
        Standalone callers without a parent retain their own time_limit_sec budget.
        """
        start_time = time.time()
        own_end = time.monotonic() + max(float(problem.time_limit_sec or 60), 1)
        deadline = min(own_end, job_deadline) if job_deadline is not None else own_end
        ids = [str(p.id) for p in problem.packages]
        if len(ids) != len(set(ids)): raise ValueError("Duplicate package identity")
        stop_ids = [str(stop.id) for stop in problem.stops]
        stop_sequences = [stop.sequence for stop in problem.stops]
        if len(stop_ids) != len(set(stop_ids)) or len(stop_sequences) != len(set(stop_sequences)):
            raise ValueError("Stop IDs and sequences must be unique")
        # M8: bộ dựng (EP, dựng lại hai lượt H13) dừng ở build_deadline; phần còn lại dành cho kiểm phương án
        # (lần kiểm đầu trong LoadBalanceSearch và kiểm cuối) để phương án đã dựng không bị bỏ vì hết giờ.
        build_deadline = deadline - check_reserve_sec(problem)
        search = LoadBalanceSearch(problem, deadline)
        input_codes = [code for code in search.input_violations() if code != "PINNED_PLACEMENT_UNSUPPORTED"]
        logger.info("[INPUT CHECK] Packages=%d Violations=%s", len(ids), input_codes)
        if input_codes:
            return EngineOptimizationResponse(placements=[], unplaced=[UnplacedData(package_id=p.id,
                reason="CONSTRAINT_VIOLATED", violated_constraints=["PACKAGE_CANNOT_PASS_DOOR" if code in {"DOOR_CONFIG_MISSING","DOOR_CONFIG_INVALID"} else code for code in input_codes]) for p in problem.packages],
                metrics=MetricsData(packed_count=0,volume_utilization=0,weight_utilization=0,computation_ms=0))
        # Bản ghi gỡ lỗi trước HC-11 / HC-12 đi qua logger ở mức DEBUG, không in ra console.
        _debug_print = (
            (lambda *args, **kwargs: None)
            if quiet or not logger.isEnabledFor(logging.DEBUG)
            else _debug_log
        )
        lumo = None
        if ConstraintEngine.review3():
            use_lumo_scorer = False   # Review 3 (bước 4.6): mạng Lumo-R1.1 không còn trên đường chạy, kể cả khi nơi gọi xin
        if use_lumo_scorer is None:
            use_lumo_scorer = uses_lumo(problem.algorithm_name)
        if use_lumo_scorer:
            lumo = get_lumo_scorer()
        rank = {str(pid): i for i, pid in enumerate(order)} if order is not None else None
        physics_v2 = ConstraintEngine.v2_rules()   # chỉ cho H13 (kiện bắt buộc) — Review 3 bỏ
        vt = problem.vehicle
        placements: list[PlacementData] = []
        unplaced: list[UnplacedData] = []
        reached: set[str] = set()   # kiện bộ dựng đã bắt đầu xét (còn lại: chưa kịp xét vì hết giờ)

        total_placed_weight = 0.0
        total_placed_volume = 0.0
        vehicle_volume = float(vt.inner_l * vt.inner_w * vt.inner_h)

        # Map packages by ID
        packages_map = {str(p.id): p for p in problem.packages}

        # 1. Phân nhóm packages theo stop. Phương án không chia vùng theo điểm giao (Review 3): bộ dựng xếp trong một
        # khung phủ cả thùng (_whole_bay) — khung đó chỉ là cửa sổ xếp của vòng dưới, không phải vùng của điểm giao
        # nào: không ghi vào stop_zone_id, không dùng để đếm dỡ-xếp lại (zone_calc_res.zones rỗng).
        stops_dict, zone_calc_res, package_stop = self._stop_groups(problem)
        bay = self._whole_bay(vt)
        zones_by_id = {str(bay.stop_id): bay}
        sorted_zones = [bay]

        # Kiện đã ghim (chạy lại giữ ghim): đặt trước đúng vị trí và hướng cũ,
        # là vật cản cho các kiện còn lại; không xếp lại chúng.
        pinned_placements = self._pinned_placements(problem, packages_map, package_stop)
        pinned_ids = {str(p.package_id) for p in pinned_placements}
        for pinned_placement in pinned_placements:
            placements.append(pinned_placement)
            total_placed_weight += float(packages_map[str(pinned_placement.package_id)].weight)
            total_placed_volume += (
                pinned_placement.packed_l
                * pinned_placement.packed_w
                * pinned_placement.packed_h
            )

        # Context cho ConstraintEngine

        context = {
            "vehicle": vt,
            "existing_placements": placements,
            "packages_map": packages_map,

            # HC-11/HC-12 chưa hoàn thiện.
            # Không kiểm tra COG/Axle tại từng placement.
            "check_cog": False,
            "check_axle": False,
        }
        # Heuristic scoring: đánh giá COG tạm thời của các kiện đã xếp
        # cộng với candidate hiện tại.
        # Không thay thế final validation HC-11/HC-12.
        # Đích trọng tâm theo X: giữa thùng, hoặc điểm chia đều mức dùng hai nhóm trục (AXLE_TARGET).
        target_x = float(vt.inner_l) / 2.0
        if strategy == LayoutStrategy.AXLE_TARGET:
            axle_x = axle_balance_target_x(
                vt, sum(float(p.weight) for p in problem.packages)
            )
            if axle_x is not None:
                target_x = axle_x

        def candidate_cog_score(candidate: PlacementData) -> float:
            total_weight = 0.0
            weighted_x = 0.0
            weighted_y = 0.0

            for placed in [*placements, candidate]:
                package = packages_map[str(placed.package_id)]
                weight = float(package.weight)

                total_weight += weight

                weighted_x += weight * (
                        float(placed.x) + float(placed.packed_l) / 2.0
                )
                weighted_y += weight * (
                        float(placed.y) + float(placed.packed_w) / 2.0
                )

            if total_weight <= 0:
                return 0.0

            cog_x = weighted_x / total_weight
            cog_y = weighted_y / total_weight

            center_x = target_x
            center_y = float(vt.inner_w) / 2.0

            # Chuẩn hóa hai trục để X không áp đảo Y.
            normalized_x = (cog_x - center_x) / float(vt.inner_l)
            normalized_y = (cog_y - center_y) / float(vt.inner_w)

            return normalized_x ** 2 + normalized_y ** 2


        # Review 3 (PACKING_REVIEW3): không còn vùng điểm giao giữ thứ tự dỡ, nên mỗi chỗ đặt phải qua luật LIFO từng
        # cặp với kiện đã đặt, và đỉnh kiện không cao hơn mép trên cửa (mô phỏng dỡ chỉ nâng, không hạ). Cả bề rộng
        # thùng dùng được: biên Y là lòng thùng; kiện ngoài khung cửa dịch ngang vào khung lúc dỡ.
        review3 = ConstraintEngine.review3()
        door_top = float(vt.door_h) if vt.door_h else float(vt.inner_h)

        def review3_fits(candidate: PlacementData) -> bool:
            return (float(candidate.z) + float(candidate.packed_h) <= door_top + 1e-4
                    and lifo_pair_ok(candidate, placements, packages_map))

        # Điểm ứng viên "sát cuối vùng" dưới đây dùng kích thước của `pkg` còn lại từ vòng lặp trước
        # (kiện cuối của danh sách kiện ở vùng đầu, kiện xét cuối của vùng trước ở các vùng sau).
        # Giữ đúng hành vi đó để EP + DBLF ra cùng kết quả như trước khi tách _stop_groups.
        pkg = problem.packages[-1] if problem.packages else None

# 2. Xếp hàng theo từng zone
        # H13 dựng lại hai lượt (luật mới + bài có kiện bắt buộc chưa ghim + H13_TWO_PASS): xếp một lượt như cũ; nếu thiếu
        # kiện bắt buộc thì dựng lại từ đầu bằng hai lượt — lượt 1 chỉ kiện must_load của mọi vùng, lượt 2 phần còn lại —
        # để hàng tràn từ vùng sâu không chiếm chỗ của kiện bắt buộc ở vùng sát cửa. Bản hai lượt chỉ được giữ khi đủ kiện
        # bắt buộc và qua validate_plan; không thì giữ bản một lượt. Bài một lượt đã đủ kiện bắt buộc: y hệt trước.
        two_pass_allowed = False
        two_pass = False
        one_pass_state = None
        base_weight, base_volume = total_placed_weight, total_placed_volume
        zone_passes = [(zone, None) for zone in sorted_zones]
        pass_i = 0
        while True:
            if pass_i == len(zone_passes):
                if (two_pass_allowed and not two_pass and time.monotonic() < build_deadline
                        and must_load_missing(problem, placements)):
                    one_pass_state = (placements, unplaced, total_placed_weight, total_placed_volume)
                    placements, unplaced = list(pinned_placements), []
                    context["existing_placements"] = placements
                    total_placed_weight, total_placed_volume = base_weight, base_volume
                    pkg = problem.packages[-1] if problem.packages else None
                    zone_passes = [(zone, True) for zone in sorted_zones] + [(zone, False) for zone in sorted_zones]
                    pass_i, two_pass = 0, True
                    continue
                break
            zone, must_pass = zone_passes[pass_i]
            pass_i += 1
            if time.monotonic() >= build_deadline: break
            zone_pkgs = [
                p for p in stops_dict.get(zone.stop_id, [])
                if str(p.id) not in pinned_ids and (must_pass is None or bool(p.must_load) == must_pass)
            ]
            if must_pass is not None and not zone_pkgs:
                continue
            # Sắp xếp kiện hàng trong zone: giảm dần theo thể tích
            if ConstraintEngine.review3():
                # Review 3: thứ tự ba cấp (build_order). Thứ tự của GA / SA chỉ xáo trong một điểm giao, không xáo cấp 1.
                if rank is not None:
                    sorted_pkgs = sorted(zone_pkgs, key=lambda p: (-int(p.stop_index or 0),
                                                                   rank.get(str(p.id), len(rank))))
                else:
                    sorted_pkgs = sorted(zone_pkgs, key=review3_build_key)
            elif rank is not None:
                # Thứ tự do GA / SA đưa vào; kiện không có trong order đứng cuối, giữ thứ tự cũ.
                sorted_pkgs = sorted(zone_pkgs, key=lambda p: rank.get(str(p.id), len(rank)))
            elif strategy == LayoutStrategy.HEAVY_FIRST:
                sorted_pkgs = sorted(zone_pkgs, key=lambda p: (int(p.stop_index or 0), p.weight, p.l * p.w * p.h), reverse=True)
            else:
                sorted_pkgs = sorted(zone_pkgs, key=lambda p: (int(p.stop_index or 0), p.l * p.w * p.h, p.weight), reverse=True)


            # Các vị trí ứng viên ban đầu trong stop zone.
            # Giữ điểm gốc DBLF và bổ sung điểm gần tâm thùng
            # để solver có cơ hội tạo phương án cân bằng HC-11.

            zone_start = float(zone.zone_start_x)
            zone_end = float(zone.zone_end_x)
            zone_mid_x = (zone_start + zone_end) / 2.0

            vehicle_mid_y = float(vt.inner_w) / 2.0


# HC-09: Khẩu độ cửa sau theo trục Y.
# Cửa nằm giữa chiều rộng thùng xe.
            # Xe chưa khai cửa: không có điểm mép cửa; ConstraintEngine (HC-10) trả
            # PACKAGE_CANNOT_PASS_DOOR cho từng kiện thay vì solver gãy ở float(None).
            door_y_min = (
                (float(vt.inner_w) - float(vt.door_w)) / 2.0
                if vt.door_w is not None and vt.door_w > 0
                else 0.0
            )

            ep_list = [
                (zone_start, 0.0, 0.0),
                (zone_mid_x, 0.0, 0.0),
                (zone_start, vehicle_mid_y, 0.0),
                (zone_mid_x, vehicle_mid_y, 0.0),

                # Thêm Extreme Points nằm tại mép cửa.
                (zone_start, door_y_min, 0.0),
                (zone_mid_x, door_y_min, 0.0),
            ]

            # Điểm ứng viên sát các kiện đã ghim (mặt sau, mặt bên, mặt trên); ở lượt 2 của H13 hai lượt, sát cả các
            # kiện bắt buộc đã đặt ở lượt 1 (danh sách điểm dựng lại theo từng vùng nên không còn điểm của chúng).
            anchors = list(pinned_placements)
            if must_pass is False:
                anchors += [
                    p for p in placements
                    if str(p.package_id) not in pinned_ids and packages_map[str(p.package_id)].must_load
                ]
            for pinned_placement in anchors:
                for npt in self._extreme_points_of(pinned_placement):
                    if (
                        npt[0] < vt.inner_l
                        and npt[1] < vt.inner_w
                        and npt[2] < vt.inner_h
                        and npt not in ep_list
                    ):
                        ep_list.append(npt)


            # HC-11: Sinh thêm Extreme Points gần cuối Stop Zone.
# Candidate chỉ được sử dụng sau khi qua bounds,
# overlap và ConstraintEngine như các EP khác.
#
# Không thay đổi giới hạn zone hoặc các Hard Constraints.

            for orientation_l in ({float(pkg.l), float(pkg.w)} if pkg is not None else ()):
                right_aligned_x = zone_end - orientation_l

                if right_aligned_x >= zone_start:
                    for candidate_y in (door_y_min, vehicle_mid_y):
                        candidate_pt = (
                            right_aligned_x,
                            candidate_y,
                            0.0,
                        )

                        if candidate_pt not in ep_list:
                            ep_list.append(candidate_pt)

            for pkg in sorted_pkgs:
                if time.monotonic() >= build_deadline: break
                reached.add(str(pkg.id))
                if vt.max_payload_kg > 0 and (total_placed_weight + pkg.weight > vt.max_payload_kg):
                    unplaced.append(UnplacedData(
                        package_id=pkg.id,
                        reason="OVER_WEIGHT",
                        violated_constraints=["WEIGHT_LIMIT_EXCEEDED"],
                    ))
                    continue


                # HC-03: Chỉ sinh orientation được PackageData cho phép.
                #
                # Quy ước hiện tại:
                # 0 = (length, width, height)
                # 1 = (width, length, height)
                #
                # Chưa mở rộng 2-5 cho đến khi thống nhất
                # quy ước xoay với 3D Viewer.

                rotation_enabled = pkg.rotation_allowed is True

                allowed_rotations = {
                    int(rotation)
                    for rotation in (pkg.allowed_rotations or [])
                }

                # Công tắc tổng luôn có độ ưu tiên cao nhất.
                if not rotation_enabled:
                    allowed_rotations = {0}

                orientation_candidates = [
                    (float(pkg.l), float(pkg.w), float(pkg.h), 0),  # LWH
                    (float(pkg.w), float(pkg.l), float(pkg.h), 1),  # WLH
                    (float(pkg.l), float(pkg.h), float(pkg.w), 2),  # LHW
                    (float(pkg.w), float(pkg.h), float(pkg.l), 3),  # WHL
                    (float(pkg.h), float(pkg.l), float(pkg.w), 4),  # HLW
                    (float(pkg.h), float(pkg.w), float(pkg.l), 5),  # HWL
                ]

                orientations = [
                    orientation
                    for orientation in orientation_candidates
                    if orientation[3] in allowed_rotations
                       and (
                               orientation[0] <= vt.inner_l
                               and orientation[1] <= vt.inner_w
                               and orientation[2] <= vt.inner_h
                       )
                ]

                # Lượt 2 của H13 hai lượt: thứ tự vùng không còn đảm bảo HC-09 với kiện bắt buộc đã đặt ở lượt 1 — kiện
                # của điểm giao sau không được chắn lối ra hay đè lên kiện bắt buộc của điểm giao trước (luật từng cặp).
                early_must = (
                    [
                        p for p in placements
                        if str(p.package_id) not in pinned_ids
                        and packages_map[str(p.package_id)].must_load
                        and int(packages_map[str(p.package_id)].stop_index) < int(pkg.stop_index)
                    ]
                    if must_pass is False
                    else []
                )

                def blocks_early_must(candidate: PlacementData) -> bool:
                    return any(
                        not ConstraintEngine.check_multi_drop_lifo(candidate, [early], packages_map).passed
                        for early in early_must
                    )

                if not orientations:
                    unplaced.append(
                        UnplacedData(
                            package_id=pkg.id,
                            reason="CONSTRAINT_VIOLATED",
                            violated_constraints=[
                                "ORIENTATION_NOT_ALLOWED"
                            ],
                        )
                    )
                    continue


                # Thử tìm vị trí trong zone hiện tại
                chosen_placement = None
                last_violations: list[str] = []
                valid_candidates: list[PlacementData] = []
                best_candidate_score: Optional[tuple] = None

                # Sắp xếp EP theo DBLF: x tăng dần (sâu), z tăng dần (dưới đáy), y tăng dần (trái)
                # Ưu tiên Extreme Points gần tâm xe.
# Giữ Z thấp để ưu tiên xếp hàng trên sàn.
# HC-11 vẫn được kiểm tra trên LoadPlan hoàn chỉnh.

                vehicle_center_x = float(vt.inner_l) / 2.0
                vehicle_center_y = float(vt.inner_w) / 2.0

                sorted_eps = sorted(
                    ep_list,
                    key=lambda pt: (
                        pt[2],
                        abs(pt[0] - vehicle_center_x),
                        abs(pt[1] - vehicle_center_y),
                        pt[0],
                        pt[1],
                    ),
                )

                # Hướng ưu tiên của GA / SA (nếu có): một mã hướng trong các hướng được phép.
                preferred_rot = None
                if orientation_pref:
                    pref_index = orientation_pref.get(str(pkg.id))
                    if pref_index is not None and int(pref_index) >= 0:
                        preferred_rot = orientations[int(pref_index) % len(orientations)][3]

                # 1–2. Chỗ đặt qua biên vùng và không chồng lấn, kèm điểm chấm của chiến lược.
                geometric: list[tuple[tuple, PlacementData]] = []
                for pt in sorted_eps:
                    px, py, pz = pt
                    for (ol, ow, oh, rot_type) in orientations:
                        if time.monotonic() >= build_deadline: break
                        # 1. Bounds check trong zone
                        if px + ol > zone.zone_end_x + 1e-4:
                            continue
                        if py + ow > vt.inner_w + 1e-4:
                            continue
                        if pz + oh > vt.inner_h + 1e-4:
                            continue

                        # 2. Overlap check với placements đã có
                        if self._check_overlap(px, py, pz, ol, ow, oh, placements):
                            continue

                        candidate = PlacementData(
                            package_id=pkg.id,
                            x=px,
                            y=py,
                            z=pz,
                            packed_l=ol,
                            packed_w=ow,
                            packed_h=oh,
                            rotation_type=rot_type,
                            step_sequence=len(placements) + 1,
                            stop_zone_id=None,
                        )
                        if review3 or strategy == LayoutStrategy.DEEP_FIRST:
                            # Review 3: trọng tâm không còn là luật — mọi chiến lược xếp DBLF để kiện giao sau nằm sâu,
                            # kiện giao trước đứng phía cửa của chúng (giữ LIFO khi không còn vùng điểm giao).
                            # DBLF: thấp nhất, sâu nhất, sát vách trái.
                            score = (float(pz), float(px), float(py))
                        else:
                            # Ưu tiên placement trên sàn trước,
                            # sau đó mới tối ưu COG.
                            score = (
                                candidate_cog_score(candidate)
                                + (float(pz) / float(vt.inner_h)) * 0.1,
                            )
                        if early_must and blocks_early_must(candidate):
                            continue
                        if review3 and not review3_fits(candidate):
                            continue
                        geometric.append((score, candidate))

                # 3. ConstraintEngine check.
                if lumo is not None:
                    # Lumo-R1.1 cần mọi chỗ đặt hợp lệ để chọn.
                    for score, candidate in geometric:
                        violations = ConstraintEngine.check_all(candidate, context)
                        if not violations:
                            valid_candidates.append(candidate)
                            if best_candidate_score is None or score < best_candidate_score:
                                best_candidate_score = score
                                chosen_placement = candidate
                        else:
                            last_violations = [v.violation_code for v in violations]
                else:
                    # Chọn chỗ đặt hợp lệ có điểm nhỏ nhất (hoà: đứng trước) — kết quả y hệt việc kiểm
                    # mọi chỗ rồi lấy min, nhưng chỉ kiểm ConstraintEngine tới chỗ hợp lệ đầu tiên theo
                    # thứ tự điểm. Có hướng ưu tiên thì các chỗ đúng hướng đó được xét trước.
                    ordered = sorted(
                        range(len(geometric)),
                        key=lambda i: (
                            preferred_rot is not None and geometric[i][1].rotation_type != preferred_rot,
                            geometric[i][0],
                            i,
                        ),
                    )
                    failed: dict[int, list[str]] = {}
                    for i in ordered:
                        violations = ConstraintEngine.check_all(geometric[i][1], context)
                        if not violations:
                            chosen_placement = geometric[i][1]
                            break
                        failed[i] = [v.violation_code for v in violations]
                    if chosen_placement is None and failed:
                        # Như vòng cũ: lý do của chỗ đặt cuối cùng theo thứ tự Extreme Points.
                        last_violations = failed[max(failed)]

                if lumo is not None and valid_candidates:
                    remaining = sum(1 for zone_pkgs in stops_dict.values() for _ in zone_pkgs) - len(placements)
                    picked = lumo.pick(
                        vt,
                        packages_map,
                        placements,
                        valid_candidates,
                        max(remaining - 1, 0),
                        len(problem.packages),
                        zone_start,
                        zone_end,
                    )
                    if picked is not None:
                        chosen_placement = valid_candidates[picked]

                # Nếu không đặt được trong zone (zone đầy), thử fallback xếp ở vị trí khác trong xe
                if not chosen_placement:
                    # Thử toàn bộ xe
                    all_vehicle_eps = sorted(
                        ep_list + [(0.0, 0.0, 0.0)],
                        key=lambda pt: (pt[0], pt[2], pt[1]),
                    )
                    for pt in all_vehicle_eps:
                        px, py, pz = pt
                        for (ol, ow, oh, rot_type) in orientations:
                            if time.monotonic() >= build_deadline: break
                            if px + ol > vt.inner_l + 1e-4 or py + ow > vt.inner_w + 1e-4 or pz + oh > vt.inner_h + 1e-4:
                                continue
                            if self._check_overlap(px, py, pz, ol, ow, oh, placements):
                                continue

                            candidate = PlacementData(
                                package_id=pkg.id,
                                x=px,
                                y=py,
                                z=pz,
                                packed_l=ol,
                                packed_w=ow,
                                packed_h=oh,
                                rotation_type=rot_type,
                                step_sequence=len(placements) + 1,
                                stop_zone_id=None,
                            )
                            if early_must and blocks_early_must(candidate):
                                continue
                            if review3 and not review3_fits(candidate):
                                continue
                            violations = ConstraintEngine.check_all(candidate, context)
                            if not violations:
                                chosen_placement = candidate
                                break
                            else:
                                last_violations = [v.violation_code for v in violations]
                        if chosen_placement:
                            break

                if chosen_placement:
                    placements.append(chosen_placement)
                    total_placed_weight += pkg.weight
                    total_placed_volume += chosen_placement.packed_l * chosen_placement.packed_w * chosen_placement.packed_h

                    # Sinh thêm Extreme Points mới
                    cx = chosen_placement.x
                    cy = chosen_placement.y
                    cz = chosen_placement.z
                    cl = chosen_placement.packed_l
                    cw = chosen_placement.packed_w
                    ch = chosen_placement.packed_h

                    new_pts = [
                        (cx + cl, cy, cz),
                        (cx, cy + cw, cz),
                        (cx, cy, cz + ch),
                        (cx + cl, cy + cw, cz),
                    ]
                    for npt in new_pts:
                        if npt[0] < vt.inner_l and npt[1] < vt.inner_w and npt[2] < vt.inner_h:
                            if npt not in ep_list:
                                ep_list.append(npt)
                else:
                    # Hết giờ giữa lúc tìm chỗ cho kiện này: lý do là hết giờ (chưa xét hết chỗ đặt), để bước xếp nốt
                    # (fill_remaining.py) còn thử lại nó.
                    unplaced.append(UnplacedData(
                        package_id=pkg.id,
                        reason="CONSTRAINT_VIOLATED",
                        violated_constraints=(
                            ["OPTIMIZATION_TIME_LIMIT_REACHED"] if time.monotonic() >= build_deadline
                            else last_violations or ["NO_FEASIBLE_SPACE"]
                        ),
                    ))


        if one_pass_state is not None:
            # Đã dựng lại hai lượt: giữ khi đủ kiện bắt buộc và hợp lệ, không thì quay về bản một lượt.
            keep_two_pass = (
                time.monotonic() < deadline
                and not must_load_missing(problem, placements)
                and not validate_plan(placements, vt, packages_map, deadline)
            )
            logger.info("[H13] two-pass rebuild: placed=%d kept=%s", len(placements), keep_two_pass)
            if not keep_two_pass:
                placements, unplaced, total_placed_weight, total_placed_volume = one_pass_state
                two_pass = False
        _debug_print("=== BEFORE HC-11 / HC-12 ===")
        logger.info("[INITIAL PLAN] Placed=%d Unplaced=%d",len(placements),len(unplaced))
        if problem.pinned:
            codes = validate_plan(placements, vt, packages_map, deadline)
            placements = [] if codes else placements
        else:
            placements = search.improve(placements, zones_by_id)
            validated = search.validated_copy(placements)
            if validated is not None:
                placements = validated
                codes = []
            else:
                codes = validate_plan(placements, vt, packages_map, deadline)
                if codes: placements = search.best_plan_copy()
        logger.info("[FINAL VALIDATION] Placed=%d Violations=%s",len(placements),codes)
        previous = {str(p.package_id): p for p in unplaced}
        missing_must = must_load_missing(problem, placements) if physics_v2 else []
        if missing_must:
            # H13: thiếu kiện bắt buộc → cả phương án không hợp lệ (0 kiện); kiện bắt buộc giữ lý do riêng + mã H13.
            logger.info("[H13] must_load packages not placed: %s", missing_must)
            placements, codes = [], [MUST_LOAD_UNPLACED]
            for key in missing_must:
                old = previous.get(key)
                previous[key] = UnplacedData(
                    package_id=packages_map[key].id, reason="CONSTRAINT_VIOLATED",
                    violated_constraints=[*(old.violated_constraints if old else []), MUST_LOAD_UNPLACED])
        if two_pass and placements:
            placements = loading_order(placements)
        placed_ids = {str(p.package_id) for p in placements}
        expired = time.monotonic() >= deadline
        fallback_codes = ["OPTIMIZATION_TIME_LIMIT_REACHED"] if expired else codes or search.last_violations or ["NO_FEASIBLE_SPACE"]
        # Kiện bộ dựng chưa kịp xét (hết giờ dựng) mang mã hết giờ, không phải lý do của kiện khác (07/12/2026).
        unplaced = [previous.get(str(pkg.id),UnplacedData(package_id=pkg.id,
                    reason="CONSTRAINT_VIOLATED",violated_constraints=(fallback_codes if str(pkg.id) in reached
                                                                       else ["OPTIMIZATION_TIME_LIMIT_REACHED"])))
                    for pkg in problem.packages if str(pkg.id) not in placed_ids]
        # LoadBalanceSearch gắn khung cả thùng làm stop_zone_id cho kiện điểm giao 1 khi xếp lại: khung đó không phải vùng.
        placements = [p.model_copy(update={"stop_zone_id": None}) if str(p.stop_zone_id) == WHOLE_BAY_ID else p
                      for p in placements]
        total_placed_weight = sum(float(packages_map[str(p.package_id)].weight) for p in placements)
        total_placed_volume = sum(p.packed_l*p.packed_w*p.packed_h for p in placements)
        rehandling_count = StopZoneCalculator.count_rehandling(zone_calc_res.zones, placements, package_stop)
        metrics = self._plan_metrics(placements,packages_map,vt,total_placed_weight,total_placed_volume,
                                   rehandling_count,int((time.time()-start_time)*1000))
        logger.info("[OPTIMIZATION SUMMARY] Placed=%d Unplaced=%d",len(placements),len(unplaced))
        return EngineOptimizationResponse(placements=placements,unplaced=unplaced,metrics=metrics)


    def evaluate_fixed_layout(
        self,
        problem: ProblemRequest,
        placements_in: Sequence[PlacementData],
        algorithm_name: str,
        started_at: Optional[float] = None,
        deadline: Optional[float] = None,
    ) -> tuple[Optional[EngineOptimizationResponse], Optional[str]]:
        """
        Kiểm lại một cách xếp do bộ giải khác (mô hình AI) dựng, bằng đúng các luật và cách tính
        chỉ số của solve_in_process: từng chỗ đặt qua ConstraintEngine.check_all theo thứ tự xếp
        (mỗi kiện so với các kiện đặt trước nó), rồi HC-11 / HC-12 trên cả phương án và
        UnloadFeasibilityValidator. Không sửa chỗ đặt nào (không dời khối cân trọng tâm).
        Trả (cách xếp, None) khi đạt; (None, lý do) khi vi phạm ràng buộc cứng — cả cách xếp bị bỏ.
        `deadline` (time.monotonic): giới hạn cho cả bước kiểm (từng chỗ đặt + kiểm dỡ hàng); hết giờ = chưa chứng
        minh được → bỏ (OPTIMIZATION_TIME_LIMIT_REACHED / UNLOAD_TIME_LIMIT_REACHED, fail-closed). None = không giới
        hạn (như trước).
        """
        if deadline is not None and time.monotonic() >= deadline:
            return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
        start_time = started_at if started_at is not None else time.time()
        vt = problem.vehicle
        packages_map = {str(p.id): p for p in problem.packages}
        _, zone_calc_res, package_stop = self._stop_groups(problem)

        placements: list[PlacementData] = []
        seen: set[str] = set()
        context = {
            "vehicle": vt,
            "existing_placements": placements,
            "packages_map": packages_map,
            "check_cog": False,
            "check_axle": False,
        }
        for item in placements_in:
            key = str(item.package_id)
            pkg = packages_map.get(key)
            if pkg is None:
                return None, f"UNKNOWN_PACKAGE:{key}"
            if key in seen:
                return None, f"DUPLICATE_PACKAGE:{key}"
            seen.add(key)
            placement = item.model_copy(update={
                "package_id": pkg.id,
                "step_sequence": len(placements) + 1,
                "stop_zone_id": package_stop.get(key),
                "pinned": False,
            })
            if deadline is not None and time.monotonic() >= deadline:
                return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
            violations = ConstraintEngine.check_all(placement, context)
            if deadline is not None and time.monotonic() >= deadline:
                return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
            if violations:
                return None, f"{violations[0].violation_code}:{key}"
            placements.append(placement)

        if placements:
            # Review 3 (PACKING_REVIEW3): trọng tâm / tải trục chỉ là số tham khảo, không chặn phương án.
            for check_fn in ((ConstraintEngine.check_cog, ConstraintEngine.check_axle_load)
                             if ConstraintEngine.balance_rules() else ()):
                if deadline is not None and time.monotonic() >= deadline:
                    return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
                verdict = check_fn(all_placements=placements, vehicle=vt, packages_map=packages_map)
                if deadline is not None and time.monotonic() >= deadline:
                    return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
                if not verdict.passed:
                    return None, verdict.violation_code
            unload = UnloadFeasibilityValidator.validate(
                placements=placements, packages_map=packages_map, vehicle=vt, deadline=deadline
            )
            if not unload.passed:
                return None, unload.violation_code or _lifo_code()
        if ConstraintEngine.v2_rules() and must_load_missing(problem, placements):
            return None, MUST_LOAD_UNPLACED

        if deadline is not None and time.monotonic() >= deadline:
            return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
        unplaced = [
            UnplacedData(package_id=p.id, reason="CONSTRAINT_VIOLATED", violated_constraints=["NO_FEASIBLE_SPACE"])
            for p in problem.packages
            if str(p.id) not in seen
        ]
        total_weight = sum(float(packages_map[str(p.package_id)].weight) for p in placements)
        total_volume = sum(p.packed_l * p.packed_w * p.packed_h for p in placements)
        rehandling = StopZoneCalculator.count_rehandling(zone_calc_res.zones, placements, package_stop)
        metrics = self._plan_metrics(
            placements, packages_map, vt, total_weight, total_volume, rehandling,
            int((time.time() - start_time) * 1000),
        )
        if deadline is not None and time.monotonic() >= deadline:
            return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
        return EngineOptimizationResponse(
            placements=placements, unplaced=unplaced, metrics=metrics, algorithm_name=algorithm_name
        ), None

    @staticmethod
    def _plan_metrics(
        placements: list[PlacementData],
        packages_map: dict[str, PackageData],
        vt,
        total_placed_weight: float,
        total_placed_volume: float,
        rehandling_count: int,
        comp_ms: int,
    ) -> MetricsData:
        """Chỉ số của một cách xếp: thể tích, tải trọng, trọng tâm, tải trục (HC-12), số dỡ-xếp lại."""
        vehicle_volume = float(vt.inner_l * vt.inner_w * vt.inner_h)
        cog_x, cog_y, cog_z = None, None, None
        front_axle_load, rear_axle_load = None, None

        if placements and total_placed_weight > 0:
            weighted_x = sum((p.x + p.packed_l / 2.0) * float(packages_map.get(str(p.package_id)).weight) for p in placements if str(p.package_id) in packages_map)
            weighted_y = sum((p.y + p.packed_w / 2.0) * float(packages_map.get(str(p.package_id)).weight) for p in placements if str(p.package_id) in packages_map)
            weighted_z = sum((p.z + p.packed_h / 2.0) * float(packages_map.get(str(p.package_id)).weight) for p in placements if str(p.package_id) in packages_map)

            cog_x = round(weighted_x / total_placed_weight, 3)
            cog_y = round(weighted_y / total_placed_weight, 3)
            cog_z = round(weighted_z / total_placed_weight, 3)


            # HC-12: Tải trục tổng = tải xe rỗng + tải hàng. Loại xe không khai đủ vị trí trục và tải xe rỗng
            # (HC-12 được bỏ qua) thì không có số tải trục: để None.
            axle_values = (vt.front_axle_x, vt.rear_axle_x, vt.empty_front_axle_load_kg, vt.empty_rear_axle_load_kg)
            if all(v is not None for v in axle_values) and float(vt.rear_axle_x) > float(vt.front_axle_x):
                front_x = float(vt.front_axle_x)
                rear_x = float(vt.rear_axle_x)
                wheelbase = rear_x - front_x

                rear_cargo_load = sum(
                    float(packages_map[str(p.package_id)].weight)
                    * (
                            float(p.x)
                            + float(p.packed_l) / 2.0
                            - front_x
                    )
                    / wheelbase
                    for p in placements
                )

                front_cargo_load = (
                        total_placed_weight - rear_cargo_load
                )

                front_axle_load = round(
                    float(vt.empty_front_axle_load_kg)
                    + front_cargo_load,
                    2,
                    )

                rear_axle_load = round(
                    float(vt.empty_rear_axle_load_kg)
                    + rear_cargo_load,
                    2,
                    )


        if ConstraintEngine.review3() and front_axle_load is None:
            # Review 3: trọng tâm và tải trục là chỉ số tham khảo, chỉ có số khi xe khai trục (spec mục 1).
            cog_x = cog_y = cog_z = None

        vol_util = round(total_placed_volume / vehicle_volume, 4) if vehicle_volume > 0 else 0.0
        wt_util = round(total_placed_weight / vt.max_payload_kg, 4) if vt.max_payload_kg > 0 else 0.0

        metrics = MetricsData(
            volume_utilization=vol_util,
            weight_utilization=wt_util,
            packed_count=len(placements),
            computation_ms=comp_ms,
            cog_x=cog_x,
            cog_y=cog_y,
            cog_z=cog_z,
            front_axle_load=front_axle_load,
            rear_axle_load=rear_axle_load,
            rehandling_count=rehandling_count,
        )
        return metrics

    @staticmethod
    def _stop_groups(problem: ProblemRequest):
        """Kiện theo điểm giao, vùng điểm giao (StopZoneCalculator) và điểm giao của từng kiện."""
        vt = problem.vehicle
        stops_dict: dict[Any, list[PackageData]] = {}
        if problem.stops:
            for s in problem.stops:
                stops_dict[s.id] = []

        for pkg in problem.packages:
            # Map by stop_index or stop ID if available
            matched_stop_id = None
            if problem.stops:
                # stop_index là thứ tự điểm (stop_sequence). Khớp theo thứ tự trước:
                # so với id trước thì kiện của điểm thứ tự 2 rơi vào điểm có id 2.
                matched_stop_id = next(
                    (s.id for s in problem.stops if s.sequence == pkg.stop_index),
                    None,
                )
                if matched_stop_id is None:
                    matched_stop_id = next(
                        (s.id for s in problem.stops if str(s.id) == str(pkg.stop_index)),
                        None,
                    )
                if matched_stop_id is None and problem.stops:
                    matched_stop_id = problem.stops[0].id
            else:
                matched_stop_id = "default-stop"

            if matched_stop_id not in stops_dict:
                stops_dict[matched_stop_id] = []
            stops_dict[matched_stop_id].append(pkg)

        package_stop = {
            str(p.id): stop_id
            for stop_id, pkgs in stops_dict.items()
            for p in pkgs
        }
        # Review 3: xếp toàn thùng (LIFO theo stop_index), không cắt zone theo điểm giao. Một nhóm kiện cho cả thùng
        # (khoá WHOLE_BAY_ID, cùng khung _whole_bay của bộ dựng); không có vùng theo điểm giao nào — zones rỗng, nên
        # số dỡ-xếp lại (count_rehandling), S1 của J và mã lý do vùng (placement_facts) đều không có gì để đếm.
        merged = [pkg for pkgs in stops_dict.values() for pkg in pkgs]
        merged.sort(key=lambda p: int(p.stop_index or 0), reverse=True)
        stops_dict = {WHOLE_BAY_ID: merged}
        return stops_dict, StopZoneCalculationResponse(zones=[]), package_stop

    @staticmethod
    def _whole_bay(vt) -> ZoneData:
        """Khung xếp phủ cả thùng của bộ dựng EP (cửa sổ X của vòng xếp). Không phải vùng của điểm giao."""
        inner_l = float(getattr(vt, "inner_l", 0) or 0)
        inner_w = float(getattr(vt, "inner_w", 0) or 0)
        inner_h = float(getattr(vt, "inner_h", 0) or 0)
        return ZoneData(
            stop_id=WHOLE_BAY_ID,
            zone_start_x=0.0,
            zone_end_x=inner_l,
            zone_volume=inner_l * inner_w * inner_h,
            zone_weight_limit=float(getattr(vt, "max_payload_kg", 0) or 0),
            volume_ratio=1.0,
            zone_length=inner_l,
            sequence=1,
        )

    @staticmethod
    def _rebalance_along_x(
        placements: list[PlacementData],
        packages_map: dict[str, PackageData],
        vt,
    ) -> Optional[list[PlacementData]]:
        """Dời theo trục X, không xoay, không đổi Y/Z: khối kiện của từng điểm giao đi nguyên khối,
        điểm giao muộn nhất sát vách trước, các khối nối liền nhau về phía cửa (giữ LIFO); rồi dời cả
        hàng cho trọng tâm X gần giữa thùng nhất trong lòng thùng. Trả None khi có kiện ghim, khi các
        khối chồng lên nhau theo X, hoặc khi một kiện sau khi dời không qua ConstraintEngine."""
        if not placements or any(p.pinned for p in placements):
            return None
        groups: dict[int, list[PlacementData]] = {}
        for p in placements:
            pkg = packages_map.get(str(p.package_id))
            if pkg is None:
                return None
            groups.setdefault(int(pkg.stop_index), []).append(p)

        moved: list[PlacementData] = []
        cursor = 0.0
        previous_end = None
        for stop_index in sorted(groups, reverse=True):
            group = groups[stop_index]
            start = min(p.x for p in group)
            end = max(p.x + p.packed_l for p in group)
            if previous_end is not None and start < previous_end - 1e-6:
                return None
            previous_end = end
            shift = cursor - start
            moved.extend(p.model_copy(update={"x": p.x + shift}) for p in group)
            cursor += end - start

        total_weight = sum(float(packages_map[str(p.package_id)].weight) for p in moved)
        if total_weight <= 0:
            return None
        cog_x = sum(
            float(packages_map[str(p.package_id)].weight) * (p.x + p.packed_l / 2.0) for p in moved
        ) / total_weight
        min_x = min(p.x for p in moved)
        max_end = max(p.x + p.packed_l for p in moved)
        dx = float(vt.inner_l) / 2.0 - cog_x
        dx = max(-min_x, min(dx, float(vt.inner_l) - max_end))
        moved = [p.model_copy(update={"x": round(p.x + dx, 4)}) for p in moved]

        for p in moved:
            others = [o for o in moved if o is not p]
            context = {
                "vehicle": vt,
                "existing_placements": others,
                "packages_map": packages_map,
                "check_cog": False,
                "check_axle": False,
            }
            if ConstraintEngine.check_all(p, context):
                return None
        return moved

    @staticmethod
    def _check_overlap(
        x: float, y: float, z: float, l: float, w: float, h: float,
        placements: list[PlacementData]
    ) -> bool:
        """Kiểm tra xem hộp (x, y, z, l, w, h) có va chạm với placements không."""
        eps = 1e-4
        for p in placements:
            if not (
                x >= p.x + p.packed_l - eps
                or x + l <= p.x + eps
                or y >= p.y + p.packed_w - eps
                or y + w <= p.y + eps
                or z >= p.z + p.packed_h - eps
                or z + h <= p.z + eps
            ):
                return True
        return False

    @staticmethod
    def _oriented_size(pkg: PackageData, rotation_type: int) -> tuple[float, float, float]:
        """Kích thước (dài, rộng, cao) theo mã hướng 0..5, cùng quy ước với vòng xếp."""
        l, w, h = float(pkg.l), float(pkg.w), float(pkg.h)
        by_rotation = {
            0: (l, w, h),  # LWH
            1: (w, l, h),  # WLH
            2: (l, h, w),  # LHW
            3: (w, h, l),  # WHL
            4: (h, l, w),  # HLW
            5: (h, w, l),  # HWL
        }
        return by_rotation.get(rotation_type, (l, w, h))

    @classmethod
    def _pinned_placements(
        cls,
        problem: ProblemRequest,
        packages_map: dict[str, PackageData],
        package_stop: dict[str, Any],
    ) -> list[PlacementData]:
        """Placement cố định của các kiện đã ghim. Kiện không thuộc chuyến bị bỏ qua."""
        result: list[PlacementData] = []
        seen: set[str] = set()
        for pin in problem.pinned or []:
            key = str(pin.package_id)
            pkg = packages_map.get(key)
            if pkg is None or key in seen:
                continue
            seen.add(key)
            try:
                rotation = int(pin.rotation_type)
            except (TypeError, ValueError):
                rotation = 0
            size = cls._oriented_size(pkg, rotation)
            result.append(PlacementData(
                package_id=pkg.id,
                x=float(pin.pos_x),
                y=float(pin.pos_y),
                z=float(pin.pos_z),
                packed_l=float(pin.packed_l) if pin.packed_l is not None else size[0],
                packed_w=float(pin.packed_w) if pin.packed_w is not None else size[1],
                packed_h=float(pin.packed_h) if pin.packed_h is not None else size[2],
                rotation_type=rotation,
                step_sequence=len(result) + 1,
                stop_zone_id=package_stop.get(key),
                pinned=True,
            ))
        return result

    @staticmethod
    def _extreme_points_of(p: PlacementData) -> list[tuple[float, float, float]]:
        return [
            (p.x + p.packed_l, p.y, p.z),
            (p.x, p.y + p.packed_w, p.z),
            (p.x, p.y, p.z + p.packed_h),
            (p.x + p.packed_l, p.y + p.packed_w, p.z),
        ]

