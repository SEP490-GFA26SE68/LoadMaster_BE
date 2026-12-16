"""Graded door-distance preference AFTER exact same-set/full-key/fragility ties.

This is not an objective, admission rule, generation strategy or unloading-time
estimate. A timeout returns the complete incoming assignment without mutation.
"""
from __future__ import annotations

import math
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.candidate_reuse import cached_metric, use_context
from dataclasses import dataclass
from app.ml.lmai.deadline import BudgetExpired, check, scan
from app.service.optimize.fragility_preference import TieBreaker, package_ids


@cached_metric("D")
def distance_metric(problem, placements, deadline=None):
    """D = fsum((priority/5) * (L - (x + packed_l))/L) / packed count.

    Both existing service and native S6 use the INLINE distance expression above;
    there is no shared distance function to call without modifying S6. Use its
    rotated packed_l and +X door convention exactly; do not clamp invalid geometry.
    Full hard validity is established separately by the per-call validation cache.
    """
    check(deadline)
    if not placements:
        return None
    try:
        length, width, height = (float(problem.vehicle.inner_l), float(problem.vehicle.inner_w),
                                 float(problem.vehicle.inner_h))
        if not all(math.isfinite(v) and v > 0 for v in (length, width, height)):
            return None
        packages = {str(p.id): p for p in problem.packages}
        seen, distances = set(), []
        for p in scan(placements, deadline):
            key = str(p.package_id)
            if key in seen or key not in packages:
                return None
            seen.add(key)
            priority = packages[key].priority
            if priority is not None and (type(priority) is not int or not 0 <= priority <= 5):
                return None
            x, y, z, l, w, h = map(float, (p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h))
            if not all(math.isfinite(v) for v in (x, y, z, l, w, h)):
                return None
            if min(x, y, z) < 0 or min(l, w, h) <= 0:
                return None
            if x + l > length or y + w > width or z + h > height:
                return None
            distances.append(((priority or 0) / 5) * ((length - (x + l)) / length))
        value = math.fsum(distances) / len(placements)
        check(deadline)
        return value if math.isfinite(value) else None
    except (TypeError, ValueError, OverflowError):
        return None


@dataclass
class PlacementTrace:
    eligible_buckets: int = 0
    eligible_layouts: int = 0
    changed_labels: int = 0
    timed_out: bool = False


class PlacementTieBreaker(TieBreaker):
    """Reuse exact joint topology matching and validated E cache from fragility.

    Only the per-group options differ: equal E, then ascending D. Incumbent wins
    equal D; source order breaks ties among actual improvements. No comparator.
    """
    def __init__(self, layouts, problem, deadline, validation=None, trace=None):
        super().__init__(layouts, problem, deadline=deadline)
        # Review 3 (PACKING_REVIEW3) bỏ luật độ ưu tiên: không áp dụng.
        self.active = not ConstraintEngine.review3() and any((p.priority or 0) > 0 for p in problem.packages)
        if (validation is not None and validation.layouts is layouts
                and validation.problem is problem and validation.deadline == deadline):
            self.cache = validation.cache  # diagnostic mirror, not a validity proof
            self.reuse = validation.reuse
        self.distances, self.cargos = {}, {}
        self.trace = trace if trace is not None else PlacementTrace()

    def distance(self, index):
        with use_context(self.reuse):
            value = distance_metric(self.problem, self.layouts[index].placements, self.deadline)
        check(self.deadline)
        self.distances[index] = value  # mirror only; exact content-keyed cache owns reuse
        return value

    def cargo(self, index):
        check(self.deadline)
        if index not in self.cargos:
            pls, metrics = self.layouts[index].placements, self.layouts[index].metrics
            pk = {str(p.id): p for p in self.problem.packages}
            volume = math.fsum(float(p.packed_l) * float(p.packed_w) * float(p.packed_h) for p in pls)
            mass = math.fsum(float(pk[str(p.package_id)].weight) for p in pls)
            value = (len(pls), volume, mass, float(metrics.volume_utilization), float(metrics.weight_utilization))
            check(self.deadline)
            self.cargos[index] = value if all(math.isfinite(v) and v >= 0 for v in value) else None
        return self.cargos[index]

    def bucket(self, indexes, base, ranks):
        if not self.active:
            return [base]
        ids = package_ids(self.layouts[base])
        eligible = [i for i in scan(indexes, self.deadline)
                    if ids is not None and package_ids(self.layouts[i]) == ids
                    and all(rank(i) == rank(base) for rank in ranks)]
        if len(eligible) < 2 or self.distance(base) is None:
            return [base]
        # Validate only after a geometric improvement is possible. No E == 0 shortcut:
        # non-fragile layouts still need full hard validation and the real E ledger.
        alternatives = [i for i in scan(eligible, self.deadline) if self.distance(i) is not None]
        if not any(self.distance(i) != self.distance(base) for i in alternatives):
            return [base]
        if self.metric(base) is None or self.cargo(base) is None:
            return [base]
        tied = [i for i in scan(eligible, self.deadline)
                if self.distance(i) is not None and self.metric(i) == self.metric(base)
                and self.cargo(i) == self.cargo(base)]
        self.trace.eligible_buckets += 1
        self.trace.eligible_layouts += len(tied)
        return sorted(tied, key=lambda i: (self.distance(i), i != base, i))


def refine_placement_candidates(layouts, problem, completed, deadline, validation=None,
                                ranks=None, scores=None, best=None, trace=None):
    """Atomic final optional stage; timeout fallback is POST admission/fragility.

    Caller supplies its existing absolute deadline, never a renewed budget. Rank
    and score maps may be reused only for the identical pool and this invocation.
    """
    trace = trace if trace is not None else PlacementTrace()
    try:
        check(deadline)
        if (problem is None or len(layouts) < 2 or ConstraintEngine.review3()
                or not any((p.priority or 0) > 0 for p in problem.packages)):
            return completed
        from app.service.optimize import candidate_plans as cp, plan_score
        keys = [cp._layout_key(r) for r in scan(layouts, deadline)]
        chosen = {c.label: keys.index(cp._layout_key(c.result)) for c in scan(completed, deadline)}
        j = plan_score.enabled()
        if j and any(c.result.plan_score is None for c in completed):
            return completed  # a timeout fallback has no fabricated profile metadata
        if ranks is None:
            if j:
                profiles = plan_score.profiles()
                scores = {c.label: {i: cp._score_with_budget(problem, r, profiles[c.label], deadline)
                                   for i, r in enumerate(scan(layouts, deadline))} for c in scan(completed, deadline)}
                count_first = plan_score.pack_count_first()
                ranks = {c.label: (lambda i, label=c.label: (not layouts[i].placements,
                         -cp._packed(layouts[i]) if count_first else 0, -scores[label][i].j)) for c in completed}
            else:
                def imbalance(i):
                    value = cp.axle_imbalance(layouts[i], problem.vehicle)
                    return value is None, value or 0.0, -cp._volume(layouts[i])
                ranks = {'A': lambda i: (-cp._volume(layouts[i]), -cp._packed(layouts[i])),
                         'B': lambda i: (-cp._packed(layouts[i]), *imbalance(i)),
                         'C': lambda i: (-cp._packed(layouts[i]), int(layouts[i].metrics.rehandling_count or 0), -cp._volume(layouts[i]))}
        if best is None:
            best = {c.label: chosen[c.result.plan_score.best_label]
                    if j and c.result.plan_score.best_label else chosen[c.label] for c in completed}
        # Preserve the FULL key of the actual displayed best_label owner as well.
        # The original raw-best index may name a different, equally-ranked layout.
        best = dict(best)
        if j:
            for c in completed:
                if c.result.plan_score.best_label:
                    best[c.label] = chosen[c.result.plan_score.best_label]
        refinement = PlacementTieBreaker(layouts, problem, deadline, validation=validation, trace=trace)
        final = refinement.diverse(chosen, ranks, best, keys)
        if final == chosen:
            return completed
        out = []
        for c in scan(completed, deadline):
            index, layout = final[c.label], layouts[final[c.label]]
            duplicate = next((p.label for p in out if keys[final[p.label]] == keys[index]), None)
            if j:
                data = plan_score.to_data(scores[c.label][index])
                data.best_label, data.best_j = c.result.plan_score.best_label, c.result.plan_score.best_j
                layout = layout.model_copy(update={'plan_score': data})
            out.append(c.model_copy(update={'result': layout, 'duplicate_of': duplicate if j else c.duplicate_of}))
        check(deadline)
        trace.changed_labels = sum(final[l] != chosen[l] for l in chosen)
        return out
    except BudgetExpired:
        trace.timed_out = True
        return completed
