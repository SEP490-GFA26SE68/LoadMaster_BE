"""
Review 3 giai đoạn 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 9): một hàm so sánh phương án, các phương án so sánh, chỉ số.
Từ giai đoạn 7 đây là đường chạy duy nhất (cờ PACKING_REVIEW3 bắt buộc bật).

Mọi phép so hai phương án của backend dưới cờ đi qua `app.ml.lmai.r3_plan` (bản chép của LoadMaster_AI) — không viết
lại phép so ở đây:
  - `compare_key` / `argbest` / `R3Key` (hợp lệ → số kiện → chiều dài thùng đã dùng → kiện giao trước gần cửa);
  - `select_plans`: tối đa ba phương án Gọn nhất · Gom theo điểm giao · Vững nhất, đủ kiện, không trùng cách
    xếp (tiêu chí bị trùng lấy cách kế tiếp của nó, `alternative`);
  - `plan_metrics`, `group_packages`, `unfit_reasons`: chỉ số và phân loại khi không xếp đủ.
Cách xếp của backend (`EngineOptimizationResponse`, đã qua luật của service) được đổi sang `PlanView` bằng `view_of` trên
bài dạng lmai (`Problem.from_request`).

Tìm kiếm (`run_chain`): MỘT chuỗi mỗi job, như `r3_plan.solve` — gói PRO một chuỗi `sa.anneal`, ULTIMATE một chuỗi
`LumoUltimate.search` không kho; điểm xuất phát là các cách M9 bộ dựng lmai đã dựng (Heuristic-4, EP-DBLF; SA thêm
PRESET_J). Bước dựng M9 vẫn là `lmai_builder.build_layouts` của backend (dựng theo giờ còn lại và kiểm từng cách bằng luật
của service) chứ không phải `r3_plan.build_m9` (dựng đủ sáu lượt, không theo hạn của job). Mọi phương án gặp trên đường
vào một `r3_plan.PlanPool` (cùng với các cách M9); các phương án bộ giữ còn giữ được kiểm lại bằng luật của service rồi
mới vào danh sách cách xếp.

Giai đoạn 4 (mục 10): `improved_layouts` — dồn nén, xếp nốt các bản dựng M9 (bước 4.4); `chain_seconds` — hai mốc ngân
sách R3_PRO_SEARCH_SEC / R3_ULTIMATE_SEARCH_SEC; phương án tốt nhất của chuỗi qua bước 4.4 sau khi chuỗi dừng (bước 4.5).
"""
from __future__ import annotations

import logging
import threading
import time
from typing import Optional, Sequence

from app.config.settings import settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm
from app.dto.optimization.engine.engine_response import (
    CandidatePlanData,
    EngineOptimizationResponse,
    R3LoosePackageData,
    R3PackageTypeMetricsData,
    R3PlanMetricsData,
    R3ReferenceData,
    R3RestraintData,
    R3StopMetricsData,
    R3UnfitData,
    R3UnfitReasonData,
)
from app.ml.lmai import r3_plan
from app.service.optimize.search_progress import SearchProgress

logger = logging.getLogger(__name__)

LABELS = ("A", "B", "C")          # nhãn vị trí: phương án thứ nhất A… (tên thật ở plan_name)
CANNOT_FIT = "CANNOT_FIT"          # chắc chắn không vừa
NOT_FOUND_IN_TIME = "NOT_FOUND_IN_TIME"   # chưa tìm ra trong thời gian cho phép

MIN_CHAIN_SEC = 0.5               # chuỗi ngắn hơn thì không chạy
CHECK_MARGIN = 1.5                # phần giữ cho mỗi lần kiểm = CHECK_MARGIN × lần kiểm lâu nhất của M9
CHAIN_CHECKS = 3                  # số phương án được chọn, luôn kiểm trước; các bản khác trong bộ giữ (≤ 8) chỉ kiểm khi còn giờ


# ------------------------------------------------------------------------------------------------ bài và PlanView
_lock = threading.Lock()
_lm_cache: dict[int, tuple] = {}
_LM_CACHE_MAX = 8


def lm_problem(problem):
    """Bài dạng lmai (review3 = True) của một ProblemRequest; dựng một lần cho mỗi đối tượng bài."""
    with _lock:
        hit = _lm_cache.get(id(problem))
        if hit is not None and hit[0] is problem:
            return hit[1]
    from app.ml.lmai.problem import Problem

    # physics_v2=True: như lượt đo Review 3 của lmai (do_r3.py --luat r3); dưới review3 nó chỉ còn chọn mã LIFO_BLOCKED.
    lm = Problem.from_request(problem.model_dump(mode="json"), physics_v2=True, review3=True)
    with _lock:
        if len(_lm_cache) >= _LM_CACHE_MAX:
            _lm_cache.clear()
        _lm_cache[id(problem)] = (problem, lm)
    return lm


def lm_placements(placements) -> list:
    from app.ml.lmai.problem import Placement

    return [Placement(str(p.package_id), float(p.x), float(p.y), float(p.z), float(p.packed_l), float(p.packed_w),
                      float(p.packed_h), int(p.rotation_type or 0), int(p.step_sequence or 1))
            for p in placements]


def view(problem, layout: EngineOptimizationResponse, lm=None) -> r3_plan.PlanView:
    """PlanView của một cách xếp đã qua luật của service (hợp lệ; phương án rỗng xếp sau mọi phương án có kiện)."""
    lm = lm if lm is not None else lm_problem(problem)
    return r3_plan.view_of(lm, lm_placements(layout.placements or []), True, data=layout)


def search_key(problem, placements):
    """Khoá tìm kiếm (lớn hơn = tốt hơn) của một phương án đã qua luật của service: `R3Key`, rỗng thì NO_KEY."""
    return r3_plan.search_key(lm_problem(problem), lm_placements(placements or []), True)


def best_index(problem, layouts: Sequence[EngineOptimizationResponse], indexes: Optional[Sequence[int]] = None) -> int:
    """Chỉ số (trong `layouts`) của cách xếp tốt nhất theo `r3_plan.compare_key`; hoà thì cách đứng trước."""
    idx = list(range(len(layouts))) if indexes is None else list(indexes)
    if not idx:
        return -1
    lm = lm_problem(problem)
    return idx[r3_plan.argbest([view(problem, layouts[i], lm) for i in idx])]


# ------------------------------------------------------------------------------------------------ chọn phương án
def select(problem, layouts: Sequence[EngineOptimizationResponse], single: bool = False) -> list:
    """`r3_plan.Chosen` của job: gói không tìm kiếm (`single`) → đúng một (tốt nhất theo khoá so sánh); còn lại
    `select_plans` (tối đa ba, đủ kiện, không trùng cách xếp: tiêu chí bị trùng lấy cách kế tiếp của nó; không có phương
    án đủ kiện → một phương án, chưa đủ)."""
    if not layouts:
        raise ValueError("Cần ít nhất một cách xếp để chọn phương án")
    lm = lm_problem(problem)
    views = [view(problem, layout, lm) for layout in layouts]
    if single:
        best = views[r3_plan.argbest(views)]
        return [r3_plan.Chosen(r3_plan.GON_NHAT, best, best.complete)]
    return r3_plan.select_plans(views)


def unique_layouts(problem, layouts: Sequence[EngineOptimizationResponse]) -> list[EngineOptimizationResponse]:
    """Các cách xếp được chọn (mỗi cách một lần) — cho GA / SA cũ của nhánh EP dự phòng thay `pick_candidates`."""
    if not layouts:
        return []
    return [c.plan.data for c in select(problem, layouts)]


def candidates(problem, layouts: Sequence[EngineOptimizationResponse], single: bool = False) -> list[CandidatePlanData]:
    """1–3 phương án trả ra, theo thứ tự Gọn nhất, Gom theo điểm giao, Vững nhất; kèm tên, chỉ số, phân loại khi
    thiếu kiện. `objective` = tên phương án (cột objective của load_plans là chuỗi tự do: lưu được không cần migration)."""
    lm = lm_problem(problem)
    out = []
    for k, chosen in enumerate(select(problem, layouts, single)):
        result = finish(problem, chosen.plan.data, chosen.name, chosen.complete, lm)
        out.append(CandidatePlanData(label=LABELS[k], objective=chosen.name, result=result,
                                     plan_name=chosen.name, complete=chosen.complete,
                                     alternative=chosen.alternative or None))
    return out


def finish(problem, layout: EngineOptimizationResponse, name: str, complete: bool, lm=None) -> EngineOptimizationResponse:
    """Phương án trả ra: lý do đặt, chỉ số mục 9, phân loại khi thiếu kiện."""
    from app.service.optimize.placement_facts import annotate_placements

    lm = lm if lm is not None else lm_problem(problem)
    placements = annotate_placements(problem, list(layout.placements or []))
    unfit = None if complete else unfit_of(problem, layout, lm)
    return layout.model_copy(update={
        "placements": placements,
        "plan_name": name,
        "plan_metrics": metrics_of(problem, layout, lm),
        "unfit": unfit,
    })


def _finite(value) -> Optional[float]:
    if value is None:
        return None
    value = float(value)
    return value if value == value and abs(value) != float("inf") else None


def metrics_of(problem, layout: EngineOptimizationResponse, lm=None) -> R3PlanMetricsData:
    """Chỉ số của một phương án (`r3_plan.plan_metrics` + `group_packages` theo loại kiện). cm, kg."""
    lm = lm if lm is not None else lm_problem(problem)
    m = r3_plan.plan_metrics(lm, lm_placements(layout.placements or []))
    type_of = {str(p.id): (None if getattr(p, "package_type_id", None) is None else str(p.package_type_id))
               for p in problem.packages}
    groups = r3_plan.group_packages(m, lambda pid: type_of.get(str(pid)))
    package_types = [
        R3PackageTypeMetricsData(
            package_type_id=key, package_count=g["count"], on_floor_count=g["on_floor"], upper_count=g["upper"],
            max_top_load_kg=float(g["max_top_load_kg"]), top_load_limit_kg=_finite(g["top_load_limit_kg"]),
            max_load_ratio=_finite(g["max_load_ratio"]), min_support_ratio=float(g["min_support_ratio"]))
        for key, g in sorted(groups.items(), key=lambda kv: (kv[0] is None, str(kv[0])))
    ]
    stop_ids = {int(s.sequence): s.id for s in problem.stops}
    stops = [
        R3StopMetricsData(stop_index=int(s["stop"]), stop_id=stop_ids.get(int(s["stop"])),
                          package_count=int(s["count"]), volume_cm3=float(s["volume_cm3"]),
                          weight_kg=float(s["weight_kg"]), x_start_cm=float(s["x_start_cm"]),
                          x_end_cm=float(s["x_end_cm"]), farthest_from_door_cm=float(s["farthest_from_door_cm"]),
                          unload_order=s["unload_order"])
        for s in m["stops"]
    ]
    restraint = R3RestraintData(
        loose_count=int(m["loose_count"]), tip_count=int(m["tip_count"]), slide_count=int(m["slide_count"]),
        packages=[R3LoosePackageData(package_id=str(p["package_id"]), tips_when=p["tips_when"],
                                     slides_when=p["slides_when"])
                  for p in m["packages"] if p["tips_when"] or p["slides_when"]],
        **m["restraint"])
    return R3PlanMetricsData(
        used_length_cm=float(m["used_length_cm"]), used_length_ratio=float(m["used_length_ratio"]),
        volume_fill=float(m["volume_fill"]), weight_fill=_finite(m["weight_fill"]),
        packed_count=int(m["packed_count"]), total_count=int(m["total_count"]),
        stop_overlap_cm=float(m["stop_overlap_cm"]), weight_height_kgcm=float(m["weight_height_kgcm"]),
        min_support_ratio=float(m["min_support_ratio"]), stops=stops, package_types=package_types,
        restraint=restraint,
        reference=R3ReferenceData(**{k: _finite(v) for k, v in m["reference"].items()}),
    )


def unfit_of(problem, layout: EngineOptimizationResponse, lm=None) -> R3UnfitData:
    """Phân loại phương án thiếu kiện: chắc chắn không vừa (mã của `r3_plan.unfit_reasons`) hay chưa tìm ra trong thời
    gian cho phép (danh sách kiện chưa xếp, theo thứ tự của bài)."""
    lm = lm if lm is not None else lm_problem(problem)
    reasons = r3_plan.unfit_reasons(lm)
    placed = {str(p.package_id) for p in layout.placements or []}
    unplaced = [str(p.id) for p in problem.packages if str(p.id) not in placed]
    return R3UnfitData(kind=CANNOT_FIT if reasons else NOT_FOUND_IN_TIME,
                       reasons=[R3UnfitReasonData(code=r["code"], package_ids=[str(i) for i in r["package_ids"]])
                                for r in reasons],
                       unplaced_package_ids=unplaced)


# ------------------------------------------------------------------------------------------------ dồn nén, xếp nốt
def improved_layouts(client, problem, built, deadline: float) -> list[EngineOptimizationResponse]:
    """Bước 4.4 (mục 10): dồn nén rồi xếp nốt các bản dựng M9 hợp lệ (`r3_plan.improve_result`, theo công tắc
    `LMAI_DON_NEN` / `LMAI_XEP_NOT`), bản tốt nhất theo khoá so sánh làm trước, như `r3_plan.solve`. Trần thời gian của
    cả bước: `r3_compact.job_sec()` và `deadline`. Bản nào đổi thì qua luật của service (`evaluate_fixed_layout`) rồi
    thành một cách xếp của job (mã EP_DBLF — vẫn là bộ dựng); bản dựng gốc giữ nguyên làm điểm xuất phát của chuỗi."""
    from app.ml.lmai import r3_compact
    from app.service.optimize.lmai_builder import _to_placements, signature

    out: list[EngineOptimizationResponse] = []
    if built is None or built.lm_problem is None or not built.lm_results or not any(r3_compact.switches()):
        return out
    end = min(deadline, time.monotonic() + r3_compact.job_sec())
    results = list(built.lm_results.items())
    rank = sorted(range(len(results)), key=lambda i: (r3_plan.compare_key(r3_plan.view_of_result(results[i][1])), i))
    for i in rank:
        if time.monotonic() >= end:
            break
        name, res = results[i]
        t0 = time.monotonic()
        better, stats = r3_plan.improve_result(res, deadline=end)
        if better is res:
            continue
        sig = signature(better)
        if sig in built.signatures:
            continue
        built.signatures.add(sig)
        if time.monotonic() >= deadline:
            break
        layout, reason = client.evaluate_fixed_layout(
            problem, _to_placements(better), PlanAlgorithm.EP_DBLF.value,
            started_at=time.time() - (time.monotonic() - t0), deadline=deadline)
        if layout is None:
            logger.warning("Review 3 dồn nén / xếp nốt %s: bỏ vì luật của service từ chối (%s)", name, reason)
            continue
        logger.info("Review 3 dồn nén / xếp nốt %s: %d → %d kiện (%s)", name, len(res.placements),
                    len(layout.placements), stats.get("chon"))
        out.append(layout)
    return out


# ------------------------------------------------------------------------------------------------ một chuỗi tìm kiếm
def chain_seconds(algo: str, n_packages: int) -> float:
    """Trần thời gian của chuỗi (bước 4.5): hai mốc chủ dự án đã chốt — SA của gói PRO `R3_PRO_SEARCH_SEC`, Lumo Ultimate
    của gói ULTIMATE `R3_ULTIMATE_SEARCH_SEC`. Không theo cỡ chuyến (`n_packages` giữ cho nơi gọi): mốc được đo với cùng
    một thời gian cho mọi bài."""
    if algo == "sa":
        return float(settings.R3_PRO_SEARCH_SEC)
    return float(settings.R3_ULTIMATE_SEARCH_SEC)


def patience_seconds(algo: str) -> float:
    """Trần của chuỗi khi còn kiện chưa xếp và lõi mới đang chạy (`review3_core.search`); không bao giờ dưới phần giờ thường."""
    own = settings.R3_PRO_PATIENCE_SEC if algo == "sa" else settings.R3_ULTIMATE_PATIENCE_SEC
    return max(float(own), chain_seconds(algo, 0))


def chain_improve_sec() -> float:
    """Phần chừa sau chuỗi cho bước dồn nén / xếp nốt phương án của chuỗi (`LMAI_TIM_DON`); tắt, hoặc cả hai công tắc
    của bước 4.4 tắt, thì 0."""
    from app.ml.lmai import r3_compact

    return float(r3_plan.TIM_DON_SEC) if r3_plan.chain_improve_on() and any(r3_compact.switches()) else 0.0


def _starts(m9: dict, algo: str, lm=None) -> list:
    """Điểm xuất phát như `r3_plan.solve`: bốn Heuristic-4 (có thì lấy; lời giải theo đúng bộ trọng số đã dựng chúng —
    `teacher.presets(bài)`, bước 4.2), PRESET_DBLF + phương án EP-DBLF; SA thêm PRESET_J."""
    from app.ml.lmai.sa import PRESET_DBLF, PRESET_J, Sol
    from app.ml.lmai.teacher import presets

    ws = presets(lm)
    starts = [(Sol.of(ws[k]), m9[f"H4-{k}"]) for k in range(len(ws)) if f"H4-{k}" in m9]
    if "EP-DBLF" in m9:
        starts.append((Sol.of(PRESET_DBLF, buf=1, rot=21), m9["EP-DBLF"]))
    if algo == "sa" and starts:
        starts.append((Sol.of(PRESET_J), None))
    return starts


def run_chain(problem, client, built, deadline: float, algo: str, max_evals: Optional[int] = None,
              new_core: bool = False, on_search=None):
    """Một chuỗi tìm kiếm Review 3 (`algo` "sa" | "lumo-u") trên bộ dựng lmai, như `r3_plan.solve`.

    `built`: LmaiBuild của M9. `deadline`: mốc của các bước tối ưu thêm (`optimization_client.lmai_target` trừ lề).
    Chuỗi dừng ở min(bây giờ + `chain_seconds`, `deadline` − phần giữ cho bước kiểm − `chain_improve_sec`) hoặc sau
    `max_evals` lượt (test: tất định); sau đó phương án tốt nhất của chuỗi qua bước dồn nén / xếp nốt.
    Trả MetaResult: các phương án bộ giữ còn giữ (chưa từng kiểm ở M9) đã qua luật của service, mang mã SA / LUMO_ULTIMATE
    khi chuỗi `algo` tìm ra, SA_V2 / LUMO_ULTIMATE_V2 khi lõi mới tìm ra.
    `on_search`: nhận số đang chạy của chuỗi mỗi giây một lần (`search_progress`); không đổi kết quả."""
    from app.service.optimize import review3_core
    from app.service.optimize.lmai_builder import _to_placements, signature
    from app.service.optimize.metaheuristic import MetaResult
    from app.service.optimize.run_seed import chain_seed

    out = MetaResult()
    if built is None or built.lm_problem is None:
        return out
    lm = built.lm_problem
    starts = _starts(built.lm_results, algo, lm)
    if not starts:   # bài lớn: chưa kịp dựng cách nào của M9 thì cũng không đủ giờ để tìm kiếm
        logger.info("Review 3 %s skipped: no M9 start", algo)
        return out
    P = PlanAlgorithm
    old_code, core_code = ((P.SA.value, P.SA_V2.value) if algo == "sa"
                           else (P.LUMO_ULTIMATE.value, P.LUMO_ULTIMATE_V2.value))
    reserve = CHAIN_CHECKS * CHECK_MARGIN * max(built.check_sec, 0.5)
    improve_sec = chain_improve_sec()
    now = time.monotonic()
    chain_end = min(deadline - reserve - improve_sec, now + chain_seconds(algo, len(lm.packages)))
    patient_end = min(deadline - reserve - improve_sec, now + patience_seconds(algo))
    if max_evals is None and chain_end - now < MIN_CHAIN_SEC:
        logger.info("Review 3 %s skipped: %.1fs left", algo, chain_end - now)
        return out
    budget_sec = chain_end - now
    if max_evals is not None:   # chỉ cho test: dừng theo số lượt, không theo giờ
        chain_end = now + 1e9
    pool = r3_plan.PlanPool()
    for res in built.lm_results.values():
        r3_plan.pool_add_result(pool, res)
    ready = pool.best()
    if new_core and (ready is None or not ready.complete):
        budget_sec = patient_end - now      # còn thiếu kiện: thanh tiến độ tính theo trần, lõi dừng sớm khi đã đủ
    seed = chain_seed(lm.seed, 0)
    progress = SearchProgress(on_search, budget_sec) if on_search is not None else None
    tick = progress.tick if progress is not None else None
    t0 = time.monotonic()
    # `new_core` (cờ PACKING_LOI_MOI): lõi xếp mới tìm thay chuỗi `algo` trong cùng phần giờ; không chạy được thì trả None.
    # Còn kiện chưa xếp thì lõi được chạy tiếp tới `patient_end`. ULTIMATE: làm đúng các lượt của PRO trước; `handed` thì
    # chuỗi cũ dùng phần giờ còn lại.
    first, first_patient = (None, None) if algo == "sa" else (chain_seconds("sa", len(lm.packages)), patience_seconds("sa"))
    seeds = [chain_seed(lm.seed, i) for i in range(review3_core.LEGS * max(1, settings.PACKING_LOI_MOI_SO_LUOT))]
    before = pool.kept()
    found = (review3_core.search(lm, built, pool, chain_end, seeds, max_evals, first, MIN_CHAIN_SEC, patient_end, first_patient)
             if new_core else None)
    if new_core and found is None and max_evals is None:
        # Chuỗi `algo` chạy thay, nhận lại đủ phần giờ của mình, vẫn không quá hạn của job.
        chain_end = min(deadline - reserve - improve_sec, time.monotonic() + chain_seconds(algo, len(lm.packages)))
    # Mã của phương án nói cách xếp đến từ đâu: lõi mới có mã riêng, cả khi sau đó chuỗi cũ chạy nốt phần giờ còn lại.
    from_core = [p for p in pool.kept() if all(p is not b for b in before)] if new_core else []
    core_only = found is not None and not found[1].handed
    if core_only:
        best, st = found
        out.evaluations[core_code] = st.evaluations
    elif algo == "sa":
        from app.ml.lmai.sa import anneal

        best, _, st = anneal(lm, None, chain_end, starts=starts, seed=seed, max_evals=max_evals, plan_pool=pool,
                             tick=tick)
    else:
        from app.ml.lmai.lumo_ultimate import LumoUltimate

        best, st = LumoUltimate([], []).search(lm, None, chain_end, starts, seed=seed, max_evals=max_evals,
                                               plan_pool=pool, tick=tick)
    if not core_only:
        if found is not None:
            out.evaluations[core_code] = found[1].evaluations
        out.evaluations[old_code] = st.evaluations
    if progress is not None:
        progress.finish(best, st.evaluations)
    if best is not None and improve_sec > 0:
        # Bước 4.5: phương án tốt nhất của chuỗi qua bước 4.4 sau khi chuỗi dừng, như `r3_plan.solve`; bản đổi vào bộ
        # giữ rồi qua luật của service ở vòng kiểm bên dưới.
        better, _ = r3_plan.improve_result(best, deadline=min(deadline, time.monotonic() + improve_sec))
        if better is not best:
            r3_plan.pool_add_result(pool, better)
    search_sec = time.monotonic() - t0
    out.tried += [code for code, evals in out.evaluations.items() if evals]
    seen = set(built.signatures)
    chosen = [c.plan for c in pool.select()]
    todo = chosen + [p for p in pool.kept() if all(p is not c for c in chosen)]
    for plan in todo:
        res = plan.data
        if res is None or not res.placements or not plan.valid:
            continue
        sig = signature(res)
        if sig in seen:          # cách M9 (đã kiểm, có trong danh sách cách xếp hoặc đã bị từ chối)
            continue
        seen.add(sig)
        if time.monotonic() >= deadline:
            logger.warning("Review 3 %s: hết giờ trước khi kiểm", algo)
            break
        code = core_code if core_only or any(plan is p for p in from_core) else old_code
        layout, reason = client.evaluate_fixed_layout(problem, _to_placements(res), code,
                                                      started_at=time.time() - search_sec, deadline=deadline)
        if layout is None:
            logger.warning("Review 3 %s: bỏ cách xếp vì luật của service từ chối (%s)", algo, reason)
            continue
        out.layouts.append(layout)
    logger.info("Review 3 %s: một chuỗi %d lượt, %.1fs; bộ giữ %d/%d (đủ kiện %d); %d cách xếp mới qua kiểm",
                algo, sum(out.evaluations.values()), search_sec, len(pool.kept()), pool.added, pool.complete_added,
                len(out.layouts))
    return out


def advanced_layouts(client, problem, allowed: list[str], start: float, deadline: float, tried: list[str],
                     lmai=None, ep_runs=None) -> list[EngineOptimizationResponse]:
    """Cách xếp của gói PRO / ULTIMATE dưới Review 3: ULTIMATE một chuỗi Lumo Ultimate (lỗi / không chạy được thì một
    chuỗi SA), PRO một chuỗi SA — trên bộ dựng lmai. Nhánh EP dự phòng (bộ dựng lmai không dùng được: kiện ghim, thiếu
    numpy, …) giữ GA / SA cũ giải mã bằng bộ dựng EP, so bằng `R3Key`. Lumo-R1 / R1.1 không chạy."""
    from app.service.optimize import job_progress
    from app.service.optimize.optimization_client import SA_END_MARGIN_SEC, lmai_target

    P = PlanAlgorithm
    target = lmai_target(start, deadline) - SA_END_MARGIN_SEC
    if lmai is not None:
        if P.LUMO_ULTIMATE.value in allowed:
            from app.service.optimize import lmai_ultimate

            job_progress.stage(job_progress.IMPROVING, P.LUMO_ULTIMATE.value)
            try:
                meta = lmai_ultimate.run_review3_chain(problem, client, lmai, target, on_search=job_progress.search)
                if meta.tried:
                    tried.extend(meta.tried)
                    for layout in meta.layouts:
                        job_progress.layout_done(layout)
                    return meta.layouts
            except Exception as exc:  # Lumo Ultimate hỏng không được làm hỏng job
                logger.warning("Review 3 Lumo Ultimate failed, falling back to SA: %s", exc)
        if P.SA.value in allowed and settings.OPTIMIZATION_LMAI_SA_ENABLED:
            from app.service.optimize import lmai_sa

            job_progress.stage(job_progress.IMPROVING, P.SA.value)
            try:
                meta = lmai_sa.run_review3_chain(problem, client, lmai, target, on_search=job_progress.search)
                tried.extend(meta.tried)
                for layout in meta.layouts:
                    job_progress.layout_done(layout)
                return meta.layouts
            except Exception as exc:  # SA hỏng không được làm hỏng job
                logger.warning("Review 3 SA failed: %s", exc)
        return []
    if (P.SA.value in allowed or P.GA.value in allowed) and time.monotonic() < deadline:
        from app.service.optimize.metaheuristic import run_ga_sa

        ep_runs = ep_runs or []
        decode_sec = max(((r.metrics.computation_ms or 0) / 1000.0 for _, r in ep_runs), default=0.0)
        budget = min(max(float(settings.METAHEURISTIC_TIME_BUDGET_SEC),
                         int(settings.METAHEURISTIC_MIN_DECODES) * decode_sec),
                     max(0.0, deadline - time.monotonic() - 0.2))
        if budget > 0:
            meta = run_ga_sa(client, problem, ep_runs, budget_sec=budget,
                             max_evaluations=int(settings.METAHEURISTIC_MAX_EVALUATIONS),
                             run_sa=P.SA.value in allowed, run_ga=P.GA.value in allowed)
            tried.extend(meta.tried)
            return meta.layouts
    return []
