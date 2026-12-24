"""
Bộ dựng chung từ LoadMaster_AI (`app/ml/lmai`, M9 — KE-HOACH-TOI-UU, quyết định D1 26/11/2026).

Cờ OPTIMIZATION_LMAI_BUILDER_ENABLED (mặc định bật từ 27/11/2026). Bật thì bước EP của job (mọi gói) dựng phương án bằng
`state` / `packer` của lmai thay cho bộ dựng EP của service:

  EP-DBLF        lmai.heuristics.ep_dblf   (sâu → thấp → trái)
  EP-trọng-tâm   lmai.heuristics.ep_center (kéo trọng tâm về giữa)
  Heuristic-4    lmai.teacher.PRESETS      (4 bộ trọng số chấm chỗ đặt, không nhiễu — mỗi bộ một cách xếp)

Mọi cách xếp vẫn mang mã EP_DBLF (đều là bộ dựng Extreme Points, chỉ khác cách chấm chỗ đặt — như bốn chiến lược
của bộ dựng cũ), nên không thêm mã thuật toán mới cho FE. Kiểm cuối vẫn bằng luật của service
(`OptimizationClient.evaluate_fixed_layout`: ConstraintEngine từng chỗ đặt, HC-11 / HC-12, UnloadFeasibilityValidator,
H13); cách xếp nào bị từ chối thì bỏ.

Chia giờ (bài lớn: kiểm dỡ hàng một phương án 200+ kiện có thể tốn hàng chục giây): dựng một cách → kiểm ngay → cách
tiếp theo. Không mở lượt dựng mới khi thời gian còn lại ít hơn thời gian ước của lượt đó (lượt lâu nhất cùng họ EP /
Heuristic-4; lượt Heuristic-4 đầu tiên ước bằng H4_OVER_EP × lượt EP lâu nhất). Khi chưa có cách xếp nào qua
kiểm mà còn cách khác chờ, một lần kiểm chỉ được dùng FIRST_CHECK_SHARE thời gian còn lại (để còn cách rẻ hơn thử).

Cờ OPTIMIZATION_PARALLEL_WORKERS > 0 (`_plans_parallel`): trong lúc dựng lượt đầu và kiểm từng cách, các lượt sau xin
được chỗ trong nhóm tiến trình (parallel_pool) thì dựng trước ở tiến trình phụ; thứ tự sinh và kiểm giữ như `_plans`.

Không dùng được (bài có kiện ghim — lmai không giữ ghim; thiếu numpy; không cách xếp nào qua kiểm) → trả rỗng và
bước EP chạy bộ dựng cũ như khi tắt cờ.
"""
from __future__ import annotations

from app.ml.lmai.deadline import BudgetExpired, budget, check

import logging
import time
from dataclasses import dataclass, field
from typing import Optional

from app.constant.optimization.plan_algorithm import PlanAlgorithm
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse, PlacementData
from app.dto.optimization.engine.problem_request import ProblemRequest
from app.service.optimize import job_progress, parallel_pool

logger = logging.getLogger(__name__)

# (nhãn trong log, chiến lược của bộ dựng cũ dùng làm hạt giống cho GA / SA)
BUILDS = (
    ("EP-DBLF", "DEEP_FIRST"),
    ("EP-trong-tam", "CENTER_FIRST"),
    ("H4-0", "DEEP_FIRST"),
    ("H4-1", "CENTER_FIRST"),
    ("H4-2", "HEAVY_FIRST"),
    ("H4-3", "DEEP_FIRST"),
)


FIRST_CHECK_SHARE = 0.6


@dataclass
class LmaiBuild:
    layouts: list[EngineOptimizationResponse] = field(default_factory=list)
    # (chiến lược, cách xếp) cho run_ga_sa — cùng dạng `ep_runs` của bộ dựng cũ
    ep_runs: list[tuple[str, EngineOptimizationResponse]] = field(default_factory=list)
    skipped: Optional[str] = None
    rejected: dict[str, str] = field(default_factory=dict)
    # cho SA của M10 (lmai_sa.py): bài dạng lmai, phương án lmai hợp lệ theo nhãn, lần kiểm lâu nhất, chữ ký đã kiểm
    lm_problem: object = None
    lm_results: dict = field(default_factory=dict)
    check_sec: float = 0.0
    ep_build_sec: float = 0.0  # longest measured inline EP construction including native finish
    signatures: set = field(default_factory=set)


def signature(result) -> tuple:
    """Chữ ký chỗ đặt của một PlanResult lmai (hai cách chấm ra cùng phương án thì chỉ kiểm một lần)."""
    return tuple(sorted((p.package_id, round(p.x, 2), round(p.y, 2), round(p.z, 2)) for p in result.placements))


def numpy_available() -> bool:
    try:
        import numpy  # noqa: F401
    except ImportError:
        return False
    return True


def _to_placements(result) -> list[PlacementData]:
    return [
        PlacementData(
            package_id=p.package_id,
            x=float(p.x), y=float(p.y), z=float(p.z),
            packed_l=float(p.packed_l), packed_w=float(p.packed_w), packed_h=float(p.packed_h),
            rotation_type=int(p.rotation_type),
            step_sequence=int(p.step_sequence),
        )
        for p in sorted(result.placements, key=lambda item: item.step_sequence)
    ]


def _build(lm_problem, name: str):
    """Một lượt dựng tại chỗ — cùng hàm tiến trình phụ chạy khi song song (app/ml/lmai_worker.build)."""
    from app.ml.lmai_worker import build

    return build(lm_problem, name)


# Heuristic-4 xét nhiều ứng viên hơn EP (buffer 5 kiện × 6 hướng): đo rat_lon 2–4 lần lâu hơn một lượt EP.
H4_OVER_EP = 4.0


def _family(name: str) -> str:
    return "H4" if name.startswith("H4") else "EP"


def _plans(lm_problem, deadline: float):
    """Sinh lần lượt (nhãn, chiến lược, PlanResult, giây dựng). Lượt đầu chạy khi còn budget; sau đó không mở lượt mới khi phần
    còn lại tới `deadline` ít hơn thời gian ước của lượt đó: lượt lâu nhất đã thấy cùng họ (EP / H4); họ H4 chưa
    chạy lần nào thì ước = H4_OVER_EP × lượt EP lâu nhất."""
    longest = {"EP": 0.0, "H4": 0.0}
    for i, (name, strategy) in enumerate(BUILDS):
        fam = _family(name)
        est = longest[fam] or (H4_OVER_EP * longest["EP"] if fam == "H4" else max(longest.values()))
        if i and time.monotonic() + est >= deadline:
            return
        t0 = time.perf_counter()
        with budget(deadline):
            res = _build(lm_problem, name)
        sec = time.perf_counter() - t0
        longest[fam] = max(longest[fam], sec)
        yield name, strategy, res, sec


def _plans_parallel(lm_problem, deadline: float, stats: dict):
    """Như `_plans` (cùng thứ tự sinh, cùng luật ước giờ cho lượt dựng tại chỗ) khi cờ OPTIMIZATION_PARALLEL_WORKERS > 0.

    Lượt đầu luôn dựng tại chỗ như `_plans`. Trước mỗi lượt, các lượt sau còn chỗ trong nhóm (parallel_pool) và còn kịp
    theo thời gian ước thì gửi trước sang tiến trình phụ — chúng dựng trong lúc luồng này dựng lượt đầu và build_layouts
    kiểm từng cách. Tới lượt một lượt đã gửi: chờ kết quả tới `deadline` (chưa xong thì dừng, như `_plans` không mở lượt
    không kịp xong); lỗi ở tiến trình phụ thì dựng lại tại chỗ. Lượt không xin được chỗ dựng tại chỗ khi tới lượt.
    `stats["pool"]`: số lượt sinh ra từ tiến trình phụ (để ghi log)."""
    from app.ml import lmai_worker

    longest = {"EP": 0.0, "H4": 0.0}
    sent = {}

    def estimate(i: int) -> float:
        fam = _family(BUILDS[i][0])
        return longest[fam] or (H4_OVER_EP * longest["EP"] if fam == "H4" else max(longest.values()))

    def send_ahead(i: int) -> None:
        for j in range(i + 1, len(BUILDS)):
            if j in sent:
                continue
            if time.monotonic() + estimate(j) >= deadline:
                return
            fut = parallel_pool.submit(lmai_worker.build_timed, lm_problem, BUILDS[j][0],
                                       max(0.0, deadline - time.monotonic()), time.time())
            if fut is None:
                return
            sent[j] = fut

    for i, (name, strategy) in enumerate(BUILDS):
        send_ahead(i)
        done = False
        if i in sent:
            got, failed = parallel_pool.gather({i: sent[i]}, deadline, "M9 " + name)
            if i in got:
                (res, sec), done = got[i], True
                stats["pool"] = stats.get("pool", 0) + 1
            elif not failed:
                return
        if not done:
            if i and time.monotonic() + estimate(i) >= deadline:
                return
            t0 = time.monotonic()
            with budget(deadline):
                res = _build(lm_problem, name)
            sec = time.monotonic() - t0
        longest[_family(name)] = max(longest[_family(name)], sec)
        yield name, strategy, res, sec


def build_layouts(problem: ProblemRequest, client, deadline: float, on_layout=None) -> LmaiBuild:
    """Dựng + kiểm các cách xếp lmai cho bước EP. `deadline`: lúc phải dừng; `on_layout`: nhận từng cách vừa qua kiểm."""
    out = LmaiBuild()
    if time.monotonic() >= deadline:
        out.rejected["BUDGET"] = "TIME_LIMIT"
        return out
    if problem.pinned:
        out.skipped = "PINNED"
        return out
    if not numpy_available():
        out.skipped = "NUMPY_MISSING"
        return out
    from app.ml.lmai.problem import Problem

    # physics_v2=True: như lượt đo Review 3 của lmai (do_r3.py --luat r3); dưới review3 nó chỉ còn chọn mã LIFO_BLOCKED.
    lm_problem = Problem.from_request(problem.model_dump(mode="json"), physics_v2=True, review3=True)
    out.lm_problem = lm_problem
    if time.monotonic() >= deadline:
        out.rejected["BUDGET"] = "TIME_LIMIT"
        return out

    seen: set[tuple] = out.signatures
    built = 0
    t_start = time.monotonic()
    check_total = 0.0
    stats: dict = {}
    plans = _plans_parallel(lm_problem, deadline, stats) if parallel_pool.enabled() else _plans(lm_problem, deadline)
    try:
        for name, strategy, res, sec in plans:
            built += 1
            if _family(name) == "EP":
                out.ep_build_sec = max(out.ep_build_sec, sec)
            if not res.verdict.valid or not res.placements:
                out.rejected[name] = "LMAI_INVALID:" + ",".join(res.verdict.reasons()[:2])
                continue
            out.lm_results[name] = res
            sig = signature(res)
            if sig in seen:          # hai cách chấm cho cùng phương án: kiểm một lần
                continue
            now = time.monotonic()
            if now >= deadline:
                out.rejected[name] = "TIME_LIMIT"
                continue
            seen.add(sig)
            check_deadline = deadline
            if not out.layouts and built < len(BUILDS):
                check_deadline = now + FIRST_CHECK_SHARE * (deadline - now)
            t_check = time.perf_counter()
            layout, reason = client.evaluate_fixed_layout(
                problem, _to_placements(res), PlanAlgorithm.EP_DBLF.value, started_at=time.time() - sec,
                deadline=check_deadline,
            )
            out.check_sec = max(out.check_sec, time.perf_counter() - t_check)
            check_total += time.perf_counter() - t_check
            if time.monotonic() >= check_deadline:
                out.rejected[name] = "TIME_LIMIT"
                continue
            if layout is None:
                out.rejected[name] = reason or "REJECTED"
                logger.warning("lmai %s: bỏ cách xếp vì luật của service từ chối (%s)", name, reason)
                continue
            out.layouts.append(layout)
            out.ep_runs.append((strategy, layout))
            job_progress.notify(on_layout, layout)
            logger.info("lmai %s: %d/%d kiện, dựng %.2fs", name, len(layout.placements), len(problem.packages), sec)
    except BudgetExpired:
        out.rejected["BUDGET"] = "TIME_LIMIT"
    logger.info("lmai M9: %d cách xếp qua kiểm / %d lượt dựng (%d ở tiến trình phụ), %.1fs (kiểm %.1fs)",
                len(out.layouts), built, stats.get("pool", 0), time.monotonic() - t_start, check_total)
    return out
