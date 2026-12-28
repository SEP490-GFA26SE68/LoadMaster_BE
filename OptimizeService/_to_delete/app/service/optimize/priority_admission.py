"""Conservative, final-pool priority admission. No producer/scoring/RNG changes.

Ordinal improvement may change admitted IDs, only at EXACT conserved cargo and
non-S6 objective components. A joint assignment preserves existing J diversity;
a compensating diversity slot is not itself a priority promotion.
"""
from __future__ import annotations

import math
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.candidate_reuse import CandidateContext, current, service_valid
from app.ml.lmai.deadline import check, scan


def severity(problem, placements):
    """(H5,H4,H3,H2,H1); NULL remains NULL in input, contributes no preference."""
    pk = {str(p.id): p for p in problem.packages}
    ids = [str(p.package_id) for p in placements]
    if not ids or len(ids) != len(set(ids)) or any(i not in pk for i in ids):
        return None
    levels = [pk[i].priority for i in ids]
    if any(p is not None and (type(p) is not int or not 0 <= p <= 5) for p in levels):
        return None
    return tuple(levels.count(k) for k in range(5, 0, -1))


def non_s6_key(score):
    """Exact existing normalized components with nonzero profile weights.

    Never reconstruct J by subtracting/adding its floating S6 contribution.
    Zero-weight components are not promoted into new objectives.
    """
    from app.service.optimize.plan_score import COMPONENTS

    values = [(code, score.values[code], score.computed.get(code, True))
              for code, weight in zip(COMPONENTS, score.profile.weights)
              if code != "S6" and weight != 0]
    if not all(math.isfinite(float(v)) for v in [score.u_vol, score.u_n, *[v for _, v, _ in values]]):
        return None
    return score.u_vol, score.u_n, tuple(values)


class PriorityAdmission:
    """Per-call equivalence/validation caches sharing the existing selector deadline."""
    def __init__(self, layouts, problem, deadline):
        self.layouts, self.problem, self.deadline = layouts, problem, deadline
        self.reuse = current() or CandidateContext(deadline)
        self.pk = {str(p.id): p for p in problem.packages} if problem is not None else {}
        # Review 3 (PACKING_REVIEW3) bỏ luật độ ưu tiên: không áp dụng.
        configured = (problem is not None and not ConstraintEngine.review3()
                      and any((p.priority or 0) > 0 for p in problem.packages))
        self.histograms = [severity(problem, r.placements) for r in scan(layouts, deadline)] if configured else [None] * len(layouts)
        self.active = bool(configured and len({h for h in self.histograms if h is not None}) > 1)
        self.cargo_cache, self.valid_cache = {}, {}

    def cargo(self, index):
        check(self.deadline)
        if index not in self.cargo_cache:
            result = self.layouts[index]
            pls = result.placements
            value = None
            if self.histograms[index] is not None:
                volume = math.fsum(float(p.packed_l) * float(p.packed_w) * float(p.packed_h) for p in pls)
                mass = math.fsum(float(self.pk[str(p.package_id)].weight) for p in pls)
                values = volume, mass, float(result.metrics.volume_utilization), float(result.metrics.weight_utilization)
                if all(math.isfinite(v) and v >= 0 for v in values) and volume > 0:
                    value = (len(pls), *values)
            check(self.deadline)
            self.cargo_cache[index] = value
        return self.cargo_cache[index]

    def valid(self, index):
        return service_valid(self.problem, self.layouts[index].placements, self.deadline, self.reuse)

    def equivalent(self, index, base, objective_key):
        check(self.deadline)
        cargo = self.cargo(base)
        baseline = objective_key(base)
        return (cargo is not None and baseline is not None and self.cargo(index) == cargo
                and objective_key(index) == baseline)

    def pick(self, indexes, base, objective_key):
        if not self.active or self.histograms[base] is None:
            return base
        better = [i for i in scan(indexes, self.deadline) if self.histograms[i] is not None
                  and self.histograms[i] > self.histograms[base]
                  and self.equivalent(i, base, objective_key)]
        if not better or not self.valid(base):
            return base
        # Stable source order within the best ordinal tier; hard validation before promotion.
        for i in scan(sorted(better, key=lambda i: (tuple(-v for v in self.histograms[i]), i)), self.deadline):
            if self.valid(i):
                return i
        return base

    def diverse(self, chosen, objective_keys, layout_keys):
        """Lexicographic joint refinement, preserving duplicate/distinct layout groups.

        The baseline is always a feasible assignment. A higher-priority A can
        displace B's layout only if B has an equivalent hard-valid complement.
        No non-S6/count/volume/payload trade is allowed for any affected label.
        Equal ordinal vectors return the original assignment, not a global min.
        """
        if not self.active:
            return chosen
        groups = []
        for label, index in chosen.items():
            group = next((g for g in groups if layout_keys[g[0]] == layout_keys[index]), None)
            if group is None:
                group = [index, []]; groups.append(group)
            group[1].append(label)
        buckets = []
        can_improve = False
        for base, labels in groups:
            candidates = [i for i in scan(range(len(self.layouts)), self.deadline) if self.histograms[i] is not None
                          and all(self.equivalent(i, base, objective_keys[l]) for l in labels)]
            can_improve |= any(self.histograms[i] > self.histograms[base] for i in candidates)
            buckets.append(candidates)
        if not can_improve:
            return chosen
        options = []
        for (base, _), bucket in zip(groups, buckets):
            if not self.valid(base):
                options.append([base])
                continue
            valid = [i for i in scan(bucket, self.deadline) if i == base or self.valid(i)]
            # Original incumbent wins equal ordinal ties; otherwise stable pool order.
            options.append(sorted(valid, key=lambda i: (tuple(-v for v in self.histograms[i]), i != base, i)))

        def assign(g, taken):
            check(self.deadline)
            if g == len(groups):
                return []
            for i in scan(options[g], self.deadline):
                if layout_keys[i] in taken:
                    continue
                rest = assign(g + 1, taken | {layout_keys[i]})
                if rest is not None:
                    return [i] + rest
            return None

        selected = assign(0, set())
        check(self.deadline)
        assert selected is not None  # original assignment remains feasible
        original_priority = tuple(self.histograms[base] for base, _ in groups)
        final_priority = tuple(self.histograms[i] for i in selected)
        if final_priority <= original_priority:
            return chosen
        return {label: selected[g] for g, (_, labels) in enumerate(groups) for label in labels}
