from __future__ import annotations

import logging
import time
from typing import Optional, Any, Sequence
import httpx

from app.config.settings import settings
from app.dto.optimization.engine.problem_request import ProblemRequest
from app.dto.optimization.engine.engine_response import (
    EngineOptimizationResponse,
    PlacementData,
    UnplacedData,
    MetricsData,
)
from app.service.auth.keycloak_token_provider import KeycloakTokenProvider

from app.service.optimize.candidate_plans import (
    LayoutStrategy,
    layout_strategies_for,
)
from app.service.optimize.build_order import lifo_pair_ok, review3_build_key
from app.dto.optimization.engine.zone_data import ZoneData
from app.constant.optimization.violation_codes import LIFO_BLOCKED
from app.service.optimize.load_balance_search import LoadBalanceSearch, validate_plan
from app.service.optimize import job_progress
from app.service.optimize import review3_plans
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.unload_feasibility_validator import (
    UnloadFeasibilityValidator,
)

logger = logging.getLogger(__name__)


def _debug_log(*parts) -> None:
    logger.debug(" ".join(str(part) for part in parts).strip())


# Khoá nhóm kiện / khung xếp cả thùng của bộ dựng EP (nội bộ). Không bao giờ ra stop_zone_id hay danh sách vùng.
WHOLE_BAY_ID = "__bay__"


def _lifo_code() -> str:
    """Mã LIFO của phương án không dỡ được theo thứ tự điểm giao (như mã của mô phỏng dỡ khi nó không trả mã)."""
    return LIFO_BLOCKED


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
      1. In-process 3D packing (Review 3: bộ dựng lmai, bộ dựng EP dự phòng) với ConstraintEngine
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

    def solve_candidates(self, problem: ProblemRequest) -> EngineOptimizationResponse:
        """
        Một job Review 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 9): tối đa ba phương án Gọn nhất · Gom theo điểm giao · Vững
        nhất (review3_plans), cùng một hàm so sánh (r3_plan.compare_key). Các cách xếp theo hạng thuật toán của job
        (AlgorithmTierService.plan_algorithms_for):
          BASIC    bộ dựng lmai (M9: EP-DBLF, EP-trọng-tâm, bốn Heuristic-4) + dồn nén / xếp nốt; một phương án.
          PRO      + một chuỗi SA trên bộ dựng lmai (R3_PRO_SEARCH_SEC).
          ULTIMATE + một chuỗi Lumo Ultimate không kho (R3_ULTIMATE_SEARCH_SEC).
        Bộ dựng lmai không dùng được (kiện ghim, thiếu numpy, không cách xếp nào qua kiểm) thì lùi về bộ dựng EP của
        `solve_in_process` (PRO: GA / SA cũ giải mã bằng chính bộ dựng đó). Mỗi cách xếp mang mã thuật toán đã sinh ra nó
        (`algorithm_name`). Giới hạn thời gian của job áp cho cả lượt: hết giờ thì dừng thử cách mới, cách đầu luôn chạy.
        Kết quả trả về là phương án đầu, kèm mọi phương án ở `candidates`.
        """
        from app.constant.optimization.plan_algorithm import PlanAlgorithm
        from app.service.optimize.algorithm_tier_service import AlgorithmTierService

        start = time.monotonic()
        deadline = start + max(int(problem.time_limit_sec or 60), 1)
        allowed = AlgorithmTierService.plan_algorithms_for(problem.algorithm_name)
        tried: list[str] = []
        layouts: list[EngineOptimizationResponse] = []
        ep_runs: list[tuple[str, EngineOptimizationResponse]] = []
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
            if lmai_built:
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
            layout = self.solve_in_process(problem, strategy=strategy, job_deadline=deadline)
            layout = layout.model_copy(update={"algorithm_name": PlanAlgorithm.EP_DBLF.value})
            layouts.append(layout)
            job_progress.layout_done(layout)
            ep_runs.append((strategy, layout))
        tried.append(PlanAlgorithm.EP_DBLF.value)

        if len(allowed) > 1 and time.monotonic() < deadline:
            layouts += self._advanced_layouts(problem, allowed, ep_runs, start, deadline, tried,
                                              lmai=built if lmai_built else None)

        layouts = self._fill_time_limited(problem, layouts, deadline)

        # Review 3 (mục 9): tối đa ba phương án Gọn nhất · Gom theo điểm giao · Vững nhất theo r3_plan — gói không tìm
        # kiếm (BASIC) đúng một; không điểm J, kèm chỉ số và phân loại khi thiếu kiện.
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
        # Review 3: cùng hàm so sánh với mọi chỗ chọn phương án (r3_plan.compare_key).
        best = review3_plans.best_index(problem, layouts, pending)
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
        Cách xếp của gói PRO / ULTIMATE (Review 3, mục 9): một chuỗi mỗi job — ULTIMATE Lumo Ultimate không kho, PRO
        SA — trên bộ dựng lmai; bộ dựng lmai không dùng được thì GA / SA cũ giải mã bằng bộ dựng EP
        (review3_plans.advanced_layouts). Một bước hỏng chỉ bị bỏ qua, không làm hỏng job.
        """
        return review3_plans.advanced_layouts(self, problem, allowed, start, deadline, tried, lmai=lmai,
                                              ep_runs=ep_runs)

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
        return result

    def solve_in_process(
        self,
        problem: ProblemRequest,
        strategy: str = LayoutStrategy.CENTER_FIRST,
        order: Optional[Sequence[str]] = None,
        orientation_pref: Optional[dict[str, int]] = None,
        quiet: bool = False,
        job_deadline: Optional[float] = None,
    ) -> EngineOptimizationResponse:
        """
        Bộ dựng EP dự phòng (Review 3): Extreme Points + ConstraintEngine, xếp cả thùng theo thứ tự ba cấp
        (build_order), chấm chỗ đặt DBLF (thấp nhất, sâu nhất, sát vách trái), mỗi chỗ đặt qua luật LIFO từng cặp và
        không cao hơn mép trên cửa.

        `strategy` (LayoutStrategy) không còn đổi cách dựng dưới Review 3 — mọi chiến lược ra cùng một cách xếp; nhãn chỉ
        còn làm điểm xuất phát cho GA / SA cũ (metaheuristic.seed_genome).

        Lối của metaheuristic (GA / SA giải mã nhiễm sắc thể bằng chính bộ dựng này):
          order             mã kiện theo thứ tự xét; chỉ xáo trong một điểm giao (không xáo cấp 1),
                            kiện ghim vẫn đặt trước và không xếp lại.
          orientation_pref  mã kiện → chỉ số hướng ưu tiên trong các hướng được phép (lấy theo modulo);
                            có chỗ đặt hợp lệ với hướng đó thì chọn trong số đó, không thì như thường.
                            Vắng hoặc âm: không ưu tiên.
        quiet: tắt bản ghi gỡ lỗi.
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
        # M8: bộ dựng EP dừng ở build_deadline; phần còn lại dành cho kiểm phương án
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
        rank = {str(pid): i for i, pid in enumerate(order)} if order is not None else None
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
        # nào: không ghi vào stop_zone_id, không dùng để đếm dỡ-xếp lại.
        stops_dict, package_stop = self._stop_groups(problem)
        bay = self._whole_bay(vt)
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
        }

        # Review 3: không còn vùng điểm giao giữ thứ tự dỡ, nên mỗi chỗ đặt phải qua luật LIFO từng cặp với kiện đã đặt,
        # và đỉnh kiện không cao hơn mép trên cửa (mô phỏng dỡ chỉ nâng, không hạ). Cả bề rộng thùng dùng được: biên Y là
        # lòng thùng; kiện ngoài khung cửa dịch ngang vào khung lúc dỡ.
        door_top = float(vt.door_h) if vt.door_h else float(vt.inner_h)

        def review3_fits(candidate: PlacementData) -> bool:
            return (float(candidate.z) + float(candidate.packed_h) <= door_top + 1e-4
                    and lifo_pair_ok(candidate, placements, packages_map))

        # Điểm ứng viên "sát cuối vùng" dưới đây dùng kích thước của `pkg` còn lại từ vòng lặp trước
        # (kiện cuối của danh sách kiện ở vùng đầu, kiện xét cuối của vùng trước ở các vùng sau).
        # Giữ đúng hành vi đó để EP + DBLF ra cùng kết quả như trước khi tách _stop_groups.
        pkg = problem.packages[-1] if problem.packages else None

# 2. Xếp hàng trong khung cả thùng
        for zone in sorted_zones:
            if time.monotonic() >= build_deadline: break
            zone_pkgs = [p for p in stops_dict.get(zone.stop_id, []) if str(p.id) not in pinned_ids]
            # Thứ tự ba cấp (build_order). Thứ tự của GA / SA chỉ xáo trong một điểm giao, không xáo cấp 1.
            if rank is not None:
                sorted_pkgs = sorted(zone_pkgs, key=lambda p: (-int(p.stop_index or 0),
                                                               rank.get(str(p.id), len(rank))))
            else:
                sorted_pkgs = sorted(zone_pkgs, key=review3_build_key)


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

            # Điểm ứng viên sát các kiện đã ghim (mặt sau, mặt bên, mặt trên).
            for pinned_placement in pinned_placements:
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


                # Thử tìm vị trí trong khung
                chosen_placement = None
                last_violations: list[str] = []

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
                        # Trọng tâm không còn là luật: xếp DBLF (thấp nhất, sâu nhất, sát vách trái) để kiện giao sau
                        # nằm sâu, kiện giao trước đứng phía cửa của chúng (giữ LIFO khi không còn vùng điểm giao).
                        score = (float(pz), float(px), float(py))
                        if not review3_fits(candidate):
                            continue
                        geometric.append((score, candidate))

                # 3. ConstraintEngine check. Chọn chỗ đặt hợp lệ có điểm nhỏ nhất (hoà: đứng trước) — kết quả y hệt
                # việc kiểm mọi chỗ rồi lấy min, nhưng chỉ kiểm ConstraintEngine tới chỗ hợp lệ đầu tiên theo thứ tự
                # điểm. Có hướng ưu tiên thì các chỗ đúng hướng đó được xét trước.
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
                            if not review3_fits(candidate):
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


        _debug_print("=== BEFORE FINAL VALIDATION ===")
        logger.info("[INITIAL PLAN] Placed=%d Unplaced=%d",len(placements),len(unplaced))
        if problem.pinned:
            codes = validate_plan(placements, vt, packages_map, deadline)
            placements = [] if codes else placements
        else:
            placements = search.improve(placements)
            validated = search.validated_copy(placements)
            if validated is not None:
                placements = validated
                codes = []
            else:
                codes = validate_plan(placements, vt, packages_map, deadline)
                if codes: placements = search.best_plan_copy()
        logger.info("[FINAL VALIDATION] Placed=%d Violations=%s",len(placements),codes)
        previous = {str(p.package_id): p for p in unplaced}
        placed_ids = {str(p.package_id) for p in placements}
        expired = time.monotonic() >= deadline
        fallback_codes = ["OPTIMIZATION_TIME_LIMIT_REACHED"] if expired else codes or search.last_violations or ["NO_FEASIBLE_SPACE"]
        # Kiện bộ dựng chưa kịp xét (hết giờ dựng) mang mã hết giờ, không phải lý do của kiện khác (07/12/2026).
        unplaced = [previous.get(str(pkg.id),UnplacedData(package_id=pkg.id,
                    reason="CONSTRAINT_VIOLATED",violated_constraints=(fallback_codes if str(pkg.id) in reached
                                                                       else ["OPTIMIZATION_TIME_LIMIT_REACHED"])))
                    for pkg in problem.packages if str(pkg.id) not in placed_ids]
        total_placed_weight = sum(float(packages_map[str(p.package_id)].weight) for p in placements)
        total_placed_volume = sum(p.packed_l*p.packed_w*p.packed_h for p in placements)
        metrics = self._plan_metrics(placements,packages_map,vt,total_placed_weight,total_placed_volume,
                                     int((time.time()-start_time)*1000))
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
        Kiểm lại một cách xếp do bộ giải khác (bộ dựng lmai, chuỗi tìm kiếm) dựng, bằng đúng các luật và cách tính
        chỉ số của solve_in_process: từng chỗ đặt qua ConstraintEngine.check_all theo thứ tự xếp
        (mỗi kiện so với các kiện đặt trước nó), rồi UnloadFeasibilityValidator trên cả phương án. Không sửa chỗ
        đặt nào.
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
        _, package_stop = self._stop_groups(problem)

        placements: list[PlacementData] = []
        seen: set[str] = set()
        context = {
            "vehicle": vt,
            "existing_placements": placements,
            "packages_map": packages_map,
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
            # Review 3: trọng tâm / tải trục chỉ là số tham khảo, không chặn phương án.
            unload = UnloadFeasibilityValidator.validate(
                placements=placements, packages_map=packages_map, vehicle=vt, deadline=deadline
            )
            if not unload.passed:
                return None, unload.violation_code or _lifo_code()

        if deadline is not None and time.monotonic() >= deadline:
            return None, "OPTIMIZATION_TIME_LIMIT_REACHED"
        unplaced = [
            UnplacedData(package_id=p.id, reason="CONSTRAINT_VIOLATED", violated_constraints=["NO_FEASIBLE_SPACE"])
            for p in problem.packages
            if str(p.id) not in seen
        ]
        total_weight = sum(float(packages_map[str(p.package_id)].weight) for p in placements)
        total_volume = sum(p.packed_l * p.packed_w * p.packed_h for p in placements)
        metrics = self._plan_metrics(
            placements, packages_map, vt, total_weight, total_volume,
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
        comp_ms: int,
    ) -> MetricsData:
        """Chỉ số của một cách xếp: thể tích, tải trọng; trọng tâm và tải trục làm số tham khảo (chỉ khi xe khai trục).
        Review 3 không còn vùng điểm giao: `rehandling_count` luôn 0 (trường giữ cho hợp đồng với Java tới giai đoạn 6)."""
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


        if front_axle_load is None:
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
            rehandling_count=0,
        )
        return metrics

    @staticmethod
    def _stop_groups(problem: ProblemRequest):
        """(nhóm kiện cho bộ dựng EP, điểm giao của từng kiện). Không vùng theo điểm giao."""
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
        # (khoá WHOLE_BAY_ID, cùng khung _whole_bay của bộ dựng); không có vùng theo điểm giao nào.
        merged = [pkg for pkgs in stops_dict.values() for pkg in pkgs]
        merged.sort(key=lambda p: int(p.stop_index or 0), reverse=True)
        stops_dict = {WHOLE_BAY_ID: merged}
        return stops_dict, package_stop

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

