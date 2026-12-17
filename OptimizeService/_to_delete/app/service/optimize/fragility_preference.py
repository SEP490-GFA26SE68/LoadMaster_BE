"""Business preference ONLY within exact same-ID/full-objective ties.

No score, generation, admission or RNG changes. Reuse LMAI's existing load
transfer ledger (also used by its hard validator); do not duplicate physics.
"""
from __future__ import annotations

import math
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.candidate_reuse import CandidateContext, current, use_context, service_valid, cached_metric
from app.ml.lmai.deadline import check, scan
import time
from types import SimpleNamespace


def package_ids(layout):
    ids = [str(p.package_id) for p in layout.placements]
    return frozenset(ids) if ids and len(ids) == len(set(ids)) else None


@cached_metric("E")
def exposure(problem, placements, deadline=None):
    """Dimensionless received-load exposure; None means not eligible, never clamp.

    Does not establish hard validity: selectors separately run final validation.
    Zero-mass contact-valid ledgers are supported without weakening hard rules.
    """
    from app.ml.lmai.validate import _transfer

    check(deadline)
    if not placements:
        return None
    pk = {str(p.id): p for p in problem.packages}
    ids = [str(p.package_id) for p in placements]
    if len(ids) != len(set(ids)) or any(i not in pk for i in ids):
        return None
    for p in scan(placements, deadline):
        values = (p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h, pk[str(p.package_id)].weight)
        if not all(math.isfinite(float(v)) for v in values):
            return None
        if min(p.packed_l, p.packed_w, p.packed_h) <= 0 or min(p.x,p.y,p.z,pk[str(p.package_id)].weight) < 0:
            return None
        level = pk[str(p.package_id)].fragility_level
        if level is not None and (type(level) is not int or not 0 <= level <= 5):
            return None
    # Existing ledger uses l/w/h obstacle names; adapt data only, not transfer law.
    obstacles = [SimpleNamespace(x=o.x, y=o.y, z=o.z, l=o.length, w=o.width,
                                h=o.height, load_bearing=o.load_bearing)
                 for o in problem.vehicle.obstacles or []]
    pls = [p.model_copy(update={"package_id": str(p.package_id)}) for p in placements]
    received, _, error = _transfer(pls, pk, obstacles, deadline=deadline)
    if error or any(not math.isfinite(v) or v < 0 for v in received):
        return None
    mass = sum(pk[i].weight for i in ids)
    if not math.isfinite(mass):
        return None
    if mass == 0:
        return 0.0 if all(v == 0 for v in received) else None
    if len(ids) == 1:
        return 0.0 if received[0] == 0 else None
    denominator = (len(ids)-1)*mass
    value = sum(((pk[i].fragility_level or 0)/5)*received[k] for k,i in enumerate(ids))/denominator
    return value if math.isfinite(value) and 0 <= value <= 1 else None


class TieBreaker:
    """Per-selection bounded validation/ledger cache; no cross-job cache."""
    def __init__(self, layouts, problem, deadline=None):
        self.layouts, self.problem = layouts, problem
        # Review 3 (PACKING_REVIEW3) bỏ mức dễ vỡ 0–5: không áp dụng.
        self.active = (problem is not None and not ConstraintEngine.review3()
                       and any((p.fragility_level or 0) > 0 for p in problem.packages))
        self.cache = {}
        self.reuse = current() or CandidateContext(deadline)
        self.deadline = deadline if deadline is not None else (time.monotonic() + max(float(problem.time_limit_sec or 60),1) if problem else 0)

    def metric(self, index):
        check(self.deadline)
        pls = self.layouts[index].placements
        with use_context(self.reuse):
            value = exposure(self.problem, pls, deadline=self.deadline) if service_valid(
                self.problem, pls, self.deadline, self.reuse) else None
        check(self.deadline)
        self.cache[index] = value  # diagnostic mirror only; never trust mutable index identity
        return value

    def bucket(self, indexes, base, ranks):
        if not self.active:
            return [base]
        ids = package_ids(self.layouts[base])
        eligible = [i for i in scan(indexes, self.deadline) if ids is not None and package_ids(self.layouts[i]) == ids
                    and all(rank(i) == rank(base) for rank in ranks)]
        if len(eligible) < 2 or self.metric(base) is None:
            return [base]
        valid = [i for i in scan(eligible, self.deadline) if self.metric(i) is not None]
        return sorted(valid, key=lambda i: (self.metric(i), i))

    def pick(self, indexes, base, rank):
        return self.bucket(indexes, base, [rank])[0]

    def diverse(self, chosen, ranks, best, keys):
        """Refine existing distinct-layout groups, preserving duplicate/best topology.

        A tiny matching problem (at most A/B/C), not a non-transitive comparator.
        Reserve feasibility for later groups: choosing a better A must not consume
        B's only eligible distinct layout. Swaps are allowed only on exact ties
        for every affected label, including profiles whose best_label refers here.
        """
        if not self.active:
            return chosen
        groups = []
        for label, index in chosen.items():
            group = next((g for g in groups if keys[g[0]] == keys[index]), None)
            if group is None:
                group = [index, []]; groups.append(group)
            group[1].append(label)
        options = []
        for base, labels in groups:
            required = set(labels) | {label for label, i in best.items() if keys[i] == keys[base]}
            options.append(self.bucket(list(range(len(self.layouts))), base, [ranks[l] for l in required]))

        def assign(g, taken):
            check(self.deadline)
            if g == len(groups):
                return []
            for i in scan(options[g], self.deadline):
                if keys[i] in taken:
                    continue
                rest = assign(g+1, taken | {keys[i]})
                if rest is not None:
                    return [i] + rest
            return None

        selected = assign(0, set())
        check(self.deadline)
        assert selected is not None  # original assignment is always feasible
        return {label: selected[g] for g, (_, labels) in enumerate(groups) for label in labels}
