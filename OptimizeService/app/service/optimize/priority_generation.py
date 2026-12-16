"""One deterministic BASIC inline pass, AFTER the unchanged producer prefix.

Admission uses observed longest EP build/service check and observed complete
selection, plus the existing M8 reserve. Estimates are admission heuristics,
not hard real-time bounds; cooperative safe points discard unfinished work.
"""
from __future__ import annotations
from dataclasses import dataclass, asdict
import logging
import time
from app.ml.lmai.deadline import BudgetExpired, budget, check, scan

log = logging.getLogger(__name__)

@dataclass
class PassTrace:
    reason: str = 'NOT_ELIGIBLE'
    attempted: bool = False
    generated: bool = False
    validated: bool = False
    deduplicated: bool = False
    promoted: bool = False
    build_sec: float = 0.0
    validation_sec: float = 0.0
    selection_sec: float = 0.0
    estimate_sec: float = 0.0
    reserve_sec: float = 0.0


def refine_inline(problem, client, built, layouts, original, deadline, reserve, selection_sec,
                  allowed, trace=None):
    trace = trace if trace is not None else PassTrace()
    try:
        return _refine(problem, client, built, layouts, original, deadline, reserve, selection_sec, allowed, trace)
    except BudgetExpired:
        trace.reason = 'TIME_LIMIT'
        return original
    finally:
        log.info('priority inline %s', asdict(trace))


def _refine(problem, client, built, layouts, original, deadline, reserve, selection_sec, allowed, trace):
    from app.service.optimize import parallel_pool
    from app.service.optimize.algorithm_tier_service import AlgorithmTierService
    from app.service.optimize.lmai_builder import numpy_available, _to_placements
    from app.service.optimize.candidate_plans import _layout_key, refine_priority_candidates

    def skip(reason):
        trace.reason = reason
        return original
    from app.service.optimize.constraint_engine import ConstraintEngine
    if ConstraintEngine.review3():   # Review 3 (PACKING_REVIEW3) bỏ luật độ ưu tiên
        return skip('REVIEW3')
    if AlgorithmTierService.family_of(problem.algorithm_name) != 'BASIC' or len(allowed) != 1:
        return skip('TIER')
    if parallel_pool.enabled():
        return skip('WORKER')
    if problem.pinned:
        return skip('PINNED')
    if built is None or built.skipped or built.lm_problem is None or not built.layouts:
        return skip('NO_M9_INCUMBENT')
    if not numpy_available():
        return skip('NUMPY')
    if [c.label for c in original]!=['A', 'B', 'C'] or any(not c.result.placements for c in original):
        return skip('NO_COMPLETE_INCUMBENT')
    levels = {p.priority or 0 for p in problem.packages}
    if len(levels) < 2:
        return skip('EQUAL_PRIORITY')
    if any(len(c.result.placements)==len(problem.packages) for c in original):
        return skip('FULL_CAPACITY')
    # No estimate => do not admit. Original deadline is never renewed.
    build_est = getattr(built,'ep_build_sec', 0.0)
    check_est = built.check_sec
    trace.reserve_sec = max(reserve, selection_sec)
    trace.estimate_sec = build_est + check_est + trace.reserve_sec
    if min(build_est, check_est, selection_sec, reserve) <= 0:
        return skip('NO_ESTIMATE')
    if time.monotonic() + trace.estimate_sec >= deadline:
        return skip('BUDGET')
    end = deadline - trace.reserve_sec
    trace.attempted = True
    from app.ml.lmai.packer import Packer, PackConfig
    from app.ml.lmai.heuristics import _dblf
    from app.ml.lmai.result import finish
    with budget(end):
        t = time.perf_counter()
        try:
            packer = Packer(built.lm_problem, PackConfig(
                order='prio', buffer_k=1, per_rot=200, max_candidates=100000), deadline=end)
            while not packer.done and packer.candidates:
                packer.apply(_dblf(packer))
            native = finish(built.lm_problem, packer, 'EP-priority',
                            time.perf_counter() - t, deadline=end)
        finally:
            trace.build_sec = time.perf_counter() - t
        trace.generated = True
        if not native.verdict.valid or not native.placements:
            return skip('NATIVE_INVALID')
        check(end)
        t = time.perf_counter()
        try:
            candidate, reason = client.evaluate_fixed_layout(
                problem, _to_placements(native), 'EP_DBLF', deadline=end)
        finally:
            trace.validation_sec = time.perf_counter() - t
        check(end)
        if candidate is None:
            return skip('SERVICE_REJECTED:'+str(reason))
        trace.validated = True
        key = _layout_key(candidate)
        # Dedup includes rotation, preserving the existing final-selector identity.
        if any(_layout_key(r) == key for r in scan(layouts, end)):
            trace.deduplicated = True
            return skip('DUPLICATE')
    t = time.perf_counter()
    final = refine_priority_candidates([*layouts, candidate], problem, original, deadline)
    trace.selection_sec = time.perf_counter() - t
    trace.promoted = any(_layout_key(c.result) != _layout_key(b.result) for c, b in zip(final, original))
    trace.reason = 'PROMOTED' if trace.promoted else ('TIME_LIMIT' if time.monotonic() >= deadline else 'NO_ELIGIBLE_IMPROVEMENT')
    return final
