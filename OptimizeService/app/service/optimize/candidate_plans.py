"""
Ba phương án ứng viên của một job tối ưu xếp hàng.

Bộ giải nội bộ xếp thử vài cách (LayoutStrategy) trên cùng bài toán; mỗi mục tiêu
chọn cách tốt nhất theo chỉ số của chính nó:

  A  MAX_VOLUME      thể tích xếp được lớn nhất, hoà thì nhiều kiện hơn.
  B  AXLE_BALANCE    trong các cách xếp được nhiều kiện nhất: lệch mức dùng giữa
                     hai nhóm trục ít nhất.
  C  MIN_REHANDLING  trong các cách xếp được nhiều kiện nhất: ít kiện nằm ngoài
                     vùng điểm giao của nó nhất (rehandling_count).

Không mục tiêu nào đổi kiện lấy chỉ số; không sửa số cho khác đi: hai mục tiêu
chọn trùng một cách xếp thì hai phương án giống hệt nhau.
"""
from __future__ import annotations

from typing import Optional
from app.service.optimize.candidate_reuse import invocation, owned_problem, selection_inputs, selection_deadline
from app.ml.lmai.deadline import BudgetExpired, check, scan

from app.config.settings import settings
from app.constant.optimization.objective import OptimizationObjective
from app.dto.optimization.engine.engine_response import (
    CandidatePlanData,
    EngineOptimizationResponse,
)


class LayoutStrategy:
    """Cách xếp của bộ giải. Chỉ đổi thứ tự xét kiện và cách chấm điểm chỗ đặt."""
    # Mặc định có từ trước: kiện to trước, chỗ đặt kéo trọng tâm về giữa thùng.
    CENTER_FIRST = "CENTER_FIRST"
    # DBLF: chỗ thấp nhất, sâu nhất, sát vách trái.
    DEEP_FIRST = "DEEP_FIRST"
    # Kiện nặng trước, chấm điểm như CENTER_FIRST.
    HEAVY_FIRST = "HEAVY_FIRST"
    # Kéo trọng tâm về điểm chia đều mức dùng của hai nhóm trục (cần đủ dữ liệu trục).
    AXLE_TARGET = "AXLE_TARGET"


CANDIDATE_OBJECTIVES: tuple[tuple[str, str], ...] = (
    ("A", OptimizationObjective.MAX_VOLUME.value),
    ("B", OptimizationObjective.AXLE_BALANCE.value),
    ("C", OptimizationObjective.MIN_REHANDLING.value),
)


def _axle_capacity(vehicle) -> Optional[tuple[float, float, float, float]]:
    """(giới hạn trước, giới hạn sau, tải rỗng trước, tải rỗng sau) khi xe khai đủ, không thì None."""
    values = (
        getattr(vehicle, "front_axle_limit_kg", None),
        getattr(vehicle, "rear_axle_limit_kg", None),
        getattr(vehicle, "empty_front_axle_load_kg", None),
        getattr(vehicle, "empty_rear_axle_load_kg", None),
    )
    if any(v is None for v in values):
        return None
    front_limit, rear_limit, empty_front, empty_rear = (float(v) for v in values)
    if front_limit <= 0 or rear_limit <= 0:
        return None
    return front_limit, rear_limit, empty_front, empty_rear


def axle_balance_target_x(vehicle, cargo_weight_kg: float) -> Optional[float]:
    """
    Vị trí X (cm) của trọng tâm hàng để hai nhóm trục cùng mức dùng (tải / giới hạn),
    theo mô hình đòn bẩy của HC-12. None khi xe thiếu dữ liệu trục hoặc không có hàng.
    """
    capacity = _axle_capacity(vehicle)
    front_x = getattr(vehicle, "front_axle_x", None)
    rear_x = getattr(vehicle, "rear_axle_x", None)
    if capacity is None or front_x is None or rear_x is None or cargo_weight_kg <= 0:
        return None
    wheelbase = float(rear_x) - float(front_x)
    if wheelbase <= 0:
        return None
    front_limit, rear_limit, empty_front, empty_rear = capacity
    weight = float(cargo_weight_kg)
    # rear_limit * (empty_front + W(1 - r)) = front_limit * (empty_rear + W r)
    rear_share = (rear_limit * (empty_front + weight) - front_limit * empty_rear) / (
        weight * (front_limit + rear_limit)
    )
    rear_share = min(max(rear_share, 0.0), 1.0)
    target = float(front_x) + rear_share * wheelbase
    return min(max(target, 0.0), float(vehicle.inner_l))


def layout_strategies_for(vehicle) -> list[str]:
    """Các cách xếp sẽ thử, theo thứ tự. AXLE_TARGET chỉ khi xe khai đủ dữ liệu trục."""
    strategies = [
        LayoutStrategy.CENTER_FIRST,
        LayoutStrategy.DEEP_FIRST,
        LayoutStrategy.HEAVY_FIRST,
    ]
    if (
        _axle_capacity(vehicle) is not None
        and getattr(vehicle, "front_axle_x", None) is not None
        and getattr(vehicle, "rear_axle_x", None) is not None
    ):
        strategies.append(LayoutStrategy.AXLE_TARGET)
    return strategies


def axle_imbalance(result: EngineOptimizationResponse, vehicle) -> Optional[float]:
    """
    Lệch mức dùng giữa hai nhóm trục: |tải trước / giới hạn trước − tải sau / giới hạn sau|.
    Xe chưa khai giới hạn trục: lệch tương đối |trước − sau| / (trước + sau).
    None khi phương án không có số tải trục (không có kiện nào).
    """
    metrics = result.metrics
    if metrics is None or metrics.front_axle_load is None or metrics.rear_axle_load is None:
        return None
    front = float(metrics.front_axle_load)
    rear = float(metrics.rear_axle_load)
    capacity = _axle_capacity(vehicle)
    if capacity is not None:
        front_limit, rear_limit, _, _ = capacity
        return abs(front / front_limit - rear / rear_limit)
    total = front + rear
    return abs(front - rear) / total if total > 0 else None


def _packed(result: EngineOptimizationResponse) -> int:
    return len(result.placements or [])


def _volume(result: EngineOptimizationResponse) -> float:
    return float(result.metrics.volume_utilization or 0.0) if result.metrics else 0.0


def _best(indexes: list[int], key, deadline=None) -> int:
    """Chỉ số có khoá nhỏ nhất; hoà thì cách xếp đứng trước (min ổn định)."""
    return min(scan(indexes, deadline), key=lambda i: (key(i), i))


def _must_load_ids(problem, result: EngineOptimizationResponse) -> set[str]:
    """Mã các kiện bắt buộc (must_load) mà cách xếp này đã đặt — phương án thay thế không được bỏ kiện nào trong số đó."""
    from app.service.optimize.constraint_engine import ConstraintEngine
    if ConstraintEngine.review3():   # Review 3 (PACKING_REVIEW3) bỏ luật kiện bắt buộc
        return set()
    must = {str(p.id) for p in getattr(problem, "packages", None) or [] if getattr(p, "must_load", False)}
    return must & {str(p.package_id) for p in result.placements or []}


def _layout_key(result: EngineOptimizationResponse) -> tuple:
    """Hai cách xếp là một khi mọi kiện nằm đúng cùng chỗ, cùng hướng (thuật toán sinh ra nó không tính)."""
    return tuple(sorted((str(p.package_id), p.x, p.y, p.z, p.rotation_type) for p in result.placements or []))


def _pick_candidates_by_j(layouts: list[EngineOptimizationResponse], problem, deadline=None) -> list[CandidatePlanData]:
    """
    Cờ PLAN_SCORE_J (spec 6.3): A / B / C = cách xếp có J cao nhất theo hồ sơ mẫu A / B / C (phương án rỗng — vi
    phạm ràng buộc cứng — đứng sau mọi phương án có kiện; `pack_count_first`: so số kiện trước; hoà thì cách đứng
    trước).

    Ba nhãn là ba cách xếp khác nhau khi job có đủ cách xếp (04/12/2026): cách tốt nhất của một hồ sơ đã thuộc nhãn
    đứng trước thì nhãn này lấy cách tốt nhất kế tiếp theo chính hồ sơ đó, trong các cách chưa thuộc nhãn nào, có kiện
    và không ít kiện hơn cách tốt nhất; không còn cách đủ kiện nào thì được lấy cách thiếu tối đa
    PLAN_ALTERNATIVE_MAX_FEWER kiện mà không bỏ kiện bắt buộc nào cách tốt nhất đã xếp (07/12/2026; màn tự so số kiện
    để nói "ít hơn n kiện"). Điểm của nó vẫn là J của chính nó; `best_label` + `best_j` ghi nhãn đang giữ cách tốt
    nhất và J của cách đó theo hồ sơ này, để màn nói thật là phương án kia vẫn hơn. Không còn cách nào như vậy thì
    nhãn dùng lại cách tốt nhất và ghi `duplicate_of` = nhãn trước, không sửa số cho khác đi.
    """
    from app.service.optimize import plan_score

    known = plan_score.profiles()
    indexes = list(range(len(layouts)))
    keys = [_layout_key(layout) for layout in scan(layouts, deadline)]
    count_first = plan_score.pack_count_first()
    from app.service.optimize.fragility_preference import TieBreaker
    tie_breaker = TieBreaker(layouts, problem, deadline=deadline)
    ranks, bests, all_scores = {}, {}, {}
    chosen: dict[str, int] = {}
    scores: dict[str, plan_score.PlanScore] = {}
    winners: dict[str, tuple[str, float]] = {}
    for label in plan_score.CANDIDATE_PROFILES:
        profile = known[label]
        per = {i: _score_with_budget(problem, layouts[i], profile, deadline) for i in scan(indexes, deadline)}

        def rank(i: int, per=per):
            return (not layouts[i].placements, -len(layouts[i].placements) if count_first else 0, -per[i].j)

        ranks[label] = rank
        all_scores[label] = per

        best = _best(indexes, rank, deadline)
        bests[label] = best
        pick = best
        holder = next((prev for prev, j in chosen.items() if keys[j] == keys[best]), None)
        if holder is not None:
            taken = {keys[j] for j in chosen.values()}

            free = [
                i for i in scan(indexes, deadline)
                if layouts[i].placements and keys[i] not in taken
            ]

            full = len(layouts[best].placements)

            others = [
                i for i in scan(free, deadline)
                if len(layouts[i].placements) >= full
            ]

            if not others:
                check(deadline)
                must = _must_load_ids(problem, layouts[best])

                others = [
                    i for i in scan(free, deadline)
                    if full - len(layouts[i].placements)
                    <= settings.PLAN_ALTERNATIVE_MAX_FEWER
                    and must <= {
                        str(p.package_id)
                        for p in scan(layouts[i].placements, deadline)
                    }
                ]

            if others:
                pick = _best(others, rank, deadline)
                winners[label] = (holder, per[best].j)
        chosen[label] = pick
        scores[label] = per[pick]
    from app.service.optimize.priority_admission import PriorityAdmission, non_s6_key
    admitted = chosen
    try:
        admission = PriorityAdmission(layouts, problem, tie_breaker.deadline)
        objective_keys = {label: (lambda i, label=label: non_s6_key(all_scores[label][i]))
                          for label in plan_score.CANDIDATE_PROFILES}
        admitted = admission.diverse(chosen, objective_keys, keys)
    except BudgetExpired:
        pass  # assignment is published only after the complete joint refinement
    admission_changed = admitted != chosen
    try:
        chosen = tie_breaker.diverse(admitted, ranks, bests, keys)
    except BudgetExpired:
        chosen = admitted
    scores = {label: all_scores[label][i] for label, i in chosen.items()}
    out: list[CandidatePlanData] = []
    for label, objective in CANDIDATE_OBJECTIVES:
        index = chosen[label]
        duplicate = next((prev.label for prev in out if keys[chosen[prev.label]] == keys[index]), None)
        data = plan_score.to_data(scores[label])
        if not admission_changed:
            if label in winners:
                data.best_label, data.best_j = winners[label]
        else:
            # Raw J stays truthful even when conservative admission deliberately chooses lower J.
            # Point only at a displayed owner of the raw objective best, using THIS profile's J.
            best = bests[label]
            holder = next((other for other, i in chosen.items() if ranks[label](i) == ranks[label](best)), None)
            if holder is not None and keys[chosen[holder]] != keys[index]:
                data.best_label, data.best_j = holder, all_scores[label][chosen[holder]].j
            elif holder is None:
                data.best_j = all_scores[label][best].j
        result = layouts[index].model_copy(update={"plan_score": data})
        out.append(CandidatePlanData(label=label, objective=objective, result=result, profile=label,
                                     duplicate_of=duplicate))
    from app.service.optimize.priority_placement import refine_placement_candidates
    return refine_placement_candidates(layouts, problem, out, tie_breaker.deadline,
                                       validation=tie_breaker, ranks=ranks, scores=all_scores, best=bests)


def _pick_candidates(
    layouts: list[EngineOptimizationResponse],
    vehicle,
    problem=None,
    deadline=None,
    incumbent=None,
) -> list[CandidatePlanData]:
    """Chọn phương án A, B, C từ các cách xếp đã thử. Luôn trả đúng ba, theo thứ tự A, B, C."""
    if not layouts:
        raise ValueError("Cần ít nhất một cách xếp để chọn phương án")
    from app.service.optimize import plan_score

    if problem is not None and plan_score.enabled():
        return pick_candidates_by_j(layouts, problem, deadline=deadline, incumbent=incumbent)

    from app.service.optimize.fragility_preference import TieBreaker
    tie_breaker = TieBreaker(layouts, problem, deadline=deadline)
    indexes = list(range(len(layouts)))
    volume_key = lambda i: (-_volume(layouts[i]), -_packed(layouts[i]))
    best_volume = _best(indexes, volume_key, deadline)

    most_packed = max(_packed(r) for r in scan(layouts, deadline))
    full = [i for i in scan(indexes, deadline) if _packed(layouts[i]) == most_packed]

    def imbalance_key(i: int):
        value = axle_imbalance(layouts[i], vehicle)
        # Không có số tải trục thì xếp sau mọi cách có số.
        return (value is None, value or 0.0, -_volume(layouts[i]))

    best_axle = _best(full, imbalance_key, deadline)
    best_rehandling = _best(
        full,
        lambda i: (int(layouts[i].metrics.rehandling_count or 0), -_volume(layouts[i])), deadline,
    )

    rehandling_key = lambda i: (int(layouts[i].metrics.rehandling_count or 0), -_volume(layouts[i]))
    from app.service.optimize.priority_admission import PriorityAdmission
    admitted = {"A": best_volume, "B": best_axle, "C": best_rehandling}
    try:
        admission = PriorityAdmission(layouts, problem, tie_breaker.deadline)
        admitted = {"A": admission.pick(indexes, best_volume, volume_key),
                    "B": admission.pick(full, best_axle, imbalance_key),
                    "C": admission.pick(full, best_rehandling, rehandling_key)}
    except BudgetExpired:
        pass
    chosen = admitted
    try:
        chosen = {"A": tie_breaker.pick(indexes, admitted["A"], volume_key),
                  "B": tie_breaker.pick(full, admitted["B"], imbalance_key),
                  "C": tie_breaker.pick(full, admitted["C"], rehandling_key)}
    except BudgetExpired:
        pass
    completed = [
        CandidatePlanData(label=label, objective=objective, result=layouts[chosen[label]])
        for label, objective in CANDIDATE_OBJECTIVES
    ]
    from app.service.optimize.priority_placement import refine_placement_candidates
    return refine_placement_candidates(layouts, problem, completed, tie_breaker.deadline,
                                       validation=tie_breaker)


def _score_with_budget(problem, layout, profile, deadline):
    from app.service.optimize import plan_score
    check(deadline)
    score = plan_score.score(problem, layout.placements, profile)
    check(deadline)
    return score


def _incumbent(layouts, problem):
    """Cheap complete timeout fallback from the already validated producer pool.

    Scores/reasons remain optional: never fabricate J or spend another full budget
    annotating a timeout fallback. This is not a validation API for arbitrary pools.
    """
    if not layouts:
        raise ValueError("Cần ít nhất một cách xếp để chọn phương án")
    from app.service.optimize import plan_score
    layout = next((r for r in layouts if r.placements), layouts[0])
    j = problem is not None and plan_score.enabled()
    return [CandidatePlanData(label=label, objective=objective, result=layout,
                              profile=label if j else None,
                              duplicate_of="A" if j and label != "A" else None)
            for label, objective in CANDIDATE_OBJECTIVES]


@invocation
def pick_candidates_by_j(layouts, problem, deadline=None, incumbent=None):
    deadline = selection_deadline(problem, deadline)
    fallback = incumbent if incumbent is not None else _incumbent(layouts, problem)
    try:
        check(deadline)
        with selection_inputs(layouts, problem, deadline) as owned:
            return _pick_candidates_by_j(layouts, owned, deadline=deadline)
    except BudgetExpired:
        return fallback


@invocation
def pick_candidates(layouts, vehicle, problem=None, deadline=None, incumbent=None):
    """Standalone calls keep their budget; orchestration passes its original end.

    Return either a complete refined A/B/C result or a complete incumbent. A
    timed-out scoring/matching stage never publishes partially updated metadata.

    Review 3 (cờ PACKING_REVIEW3): không A/B/C theo thể tích / trục / dỡ-xếp lại / J — mọi lần gọi đi qua
    `review3_plans.candidates` (tối đa ba phương án theo `r3_plan.select_plans`).
    """
    from app.service.optimize import review3_plans
    if review3_plans.active() and problem is not None and layouts:
        return review3_plans.candidates(problem, layouts)
    deadline = selection_deadline(problem, deadline)
    fallback = incumbent if incumbent is not None else _incumbent(layouts, problem)
    try:
        check(deadline)
        with selection_inputs(layouts, problem, deadline) as owned:
            owned_vehicle = vehicle
            if problem is not None and owned is not problem:
                owned_vehicle = owned.vehicle if vehicle is problem.vehicle else owned_problem(vehicle, deadline)
            return _pick_candidates(layouts, owned_vehicle, owned, deadline=deadline, incumbent=fallback)
    except BudgetExpired:
        return fallback


def job_status_of(candidates: list[CandidatePlanData]) -> str:
    """NO_SOLUTION khi cả ba không xếp được kiện nào; COMPLETED khi có phương án xếp hết; còn lại PARTIAL."""
    from app.constant.optimization.job_status import OptimizationJobStatus

    if all(_packed(c.result) == 0 for c in candidates):
        return OptimizationJobStatus.NO_SOLUTION.value
    if any(_packed(c.result) > 0 and not c.result.unplaced for c in candidates):
        return OptimizationJobStatus.COMPLETED.value
    return OptimizationJobStatus.PARTIAL.value


def _refine_priority_candidates(layouts, problem, original, deadline):
    """Internal expanded-pool admission anchored on COMPLETE original A/B/C.

    Never re-run raw selection on the expanded pool: every label's cargo and
    objectives are compared to its original assignment, including diversity
    complements. Standalone selectors retain their existing behavior.
    """
    from app.service.optimize import plan_score
    from app.service.optimize.priority_admission import PriorityAdmission, non_s6_key
    from app.service.optimize.fragility_preference import TieBreaker

    try:
        check(deadline)
        if [c.label for c in original] != ['A', 'B', 'C']:
            return original
        keys = [_layout_key(r) for r in scan(layouts, deadline)]
        chosen = {c.label: keys.index(_layout_key(c.result)) for c in scan(original, deadline)}
        admission = PriorityAdmission(layouts, problem, deadline)
        if not admission.active:
            return original
        j_enabled = plan_score.enabled()
        scores, bests, ranks = {}, {}, {}
        if j_enabled:
            count_first = plan_score.pack_count_first()
            profiles = plan_score.profiles()
            for label in chosen:
                per = {i: _score_with_budget(problem, r, profiles[label], deadline)
                       for i, r in enumerate(scan(layouts, deadline))}
                scores[label] = per
                ranks[label] = lambda i, per=per: (not layouts[i].placements,
                    -_packed(layouts[i]) if count_first else 0, -per[i].j)
                bests[label] = _best(list(range(len(layouts))), ranks[label], deadline)
            objectives = {label: (lambda i, label=label: non_s6_key(scores[label][i])) for label in chosen}
        else:
            def imbalance(i):
                value = axle_imbalance(layouts[i], problem.vehicle)
                return value is None, value or 0.0, -_volume(layouts[i])
            ranks = {'A': lambda i: (-_volume(layouts[i]), -_packed(layouts[i])),
                     'B': lambda i: (-_packed(layouts[i]), *imbalance(i)),
                     'C': lambda i: (-_packed(layouts[i]), int(layouts[i].metrics.rehandling_count or 0), -_volume(layouts[i]))}
            objectives = ranks
            bests = chosen
        admitted = admission.diverse(chosen, objectives, keys)
        if admitted == chosen:
            return original
        tie = TieBreaker(layouts, problem, deadline=deadline)
        final = tie.diverse(admitted, ranks, bests, keys)
        # Same-set/full-key fragility refinement must still conserve ORIGINAL keys.
        if not all(admission.equivalent(final[l], chosen[l], objectives[l]) for l in chosen):
            return original
        result = []
        for c in scan(original, deadline):
            label, index = c.label, final[c.label]
            layout = layouts[index]
            duplicate = next((p.label for p in result if keys[final[p.label]] == keys[index]), None)
            if j_enabled:
                data = plan_score.to_data(scores[label][index])
                best = bests[label]
                holder = next((l for l, i in final.items() if ranks[label](i) == ranks[label](best)), None)
                if holder is not None and keys[final[holder]] != keys[index]:
                    data.best_label, data.best_j = holder, scores[label][final[holder]].j
                elif holder is None:
                    data.best_j = scores[label][best].j
                layout = layout.model_copy(update={'plan_score': data})
            result.append(c.model_copy(update={'result': layout, 'duplicate_of': duplicate if j_enabled else c.duplicate_of}))
        check(deadline)
        return result
    except BudgetExpired:
        return original


@invocation
def refine_priority_candidates(layouts, problem, original, deadline):
    deadline = selection_deadline(problem, deadline)
    try:
        with selection_inputs(layouts, problem, deadline) as owned:
            completed = _refine_priority_candidates(layouts, owned, original, deadline)
            from app.service.optimize.priority_placement import refine_placement_candidates
            return refine_placement_candidates(layouts, owned, completed, deadline)
    except BudgetExpired:
        return original
