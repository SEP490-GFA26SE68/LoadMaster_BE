"""Bounded invocation-local exact proofs; no native/streaming -> full-valid upgrade.

Keys contain complete canonical JSON bytes (not rounded signatures or hash-only
identities). Only finished successful computations enter the cache. Global state
contains ContextVars, never candidate data shared between invocations.
"""
from __future__ import annotations

import copy
import json
import sys
import threading
import time
import math
from types import MappingProxyType
from uuid import UUID
from pydantic import BaseModel
from collections import OrderedDict, Counter
from contextlib import contextmanager
from contextvars import ContextVar
from functools import wraps, lru_cache
from inspect import signature
from app.ml.lmai.deadline import BudgetExpired, check, current as budget_end

_bypass = ContextVar('candidate_reuse_bypass', default=False)
_active = ContextVar('candidate_reuse', default=None)
_computing_end = ContextVar('candidate_computing_end', default=None)
_canonical_snapshot = ContextVar('canonical_candidate_snapshot', default=None)
MAX_RECORDS = 1024
MAX_BYTES = 8 * 1024 * 1024


def exact(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=True,
                      allow_nan=False).encode('utf-8')


def constraints():
    from app.service.optimize.constraint_engine import ConstraintEngine as CE
    from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator as UV
    from app.ml.lmai import validate
    return (CE.physics_v2(), CE.review3(), CE.EPSILON, CE.DEFAULT_SUPPORT_RATIO,
            UV.EPSILON, UV.MAX_SEARCH_STATES, validate.EPS)



class _OwnedNode:
    """Private deeply read-only selection input; fast slot reads, no __dict__.

    No mutable source reference. Public producer DTOs remain unchanged. Nested
    containers are tuples/read-only mappings; cached outputs stay deep-copied.
    """
    __slots__ = ()

    def __setattr__(self, name, value):
        raise TypeError('Owned selection snapshot is read-only')

    def __delattr__(self, name):
        raise TypeError('Owned selection snapshot is read-only')

    def __deepcopy__(self, memo):
        return self

    def model_dump(self, *, mode='python'):
        return _thaw(self, mode)



@lru_cache(maxsize=8)
def _owned_type(model):
    # Class metadata only: this cache never retains request/candidate/job data.
    from app.dto.optimization.engine import problem_request as dto
    allowed = (dto.ProblemRequest, dto.VehicleData, dto.PackageData, dto.StopData,
               dto.PinnedData, dto.PlanProfileRequest, dto.DataWarningData, dto.ObstacleData)
    if model not in allowed:
        raise TypeError('Unsupported snapshot model')
    attrs = {'__slots__': (*model.model_fields, '_proof'), '_model': model,
             '__module__': __name__}
    attrs.update({name: value for name, value in vars(model).items() if isinstance(value, property)})
    return type('_Owned' + model.__name__, (_OwnedNode,), attrs)


def _freeze(value):
    if value is None or type(value) in (str, int, bool, UUID):
        return value
    if type(value) is float and math.isfinite(value):
        return value
    if type(value) in (list, tuple):
        return tuple(_freeze(v) for v in value)
    if type(value) is dict:
        if not all(type(k) is str for k in value):
            raise TypeError('Unsupported snapshot mapping key')
        return MappingProxyType({k: _freeze(v) for k, v in value.items()})
    if isinstance(value, BaseModel) and not value.model_extra:
        node = object.__new__(_owned_type(type(value)))
        for k in type(value).model_fields:
            object.__setattr__(node, k, _freeze(getattr(value, k)))
        object.__setattr__(node, '_proof', None)
        return node
    raise TypeError('Unsupported/nonfinite snapshot value')


def _thaw(value, mode):
    if isinstance(value, _OwnedNode):
        return {k: _thaw(getattr(value, k), mode) for k in value._model.model_fields}
    if isinstance(value, MappingProxyType):
        return {k: _thaw(v, mode) for k, v in value.items()}
    if isinstance(value, tuple):
        return [_thaw(v, mode) for v in value]
    if mode == 'json' and isinstance(value, UUID):
        return str(value)
    return value


def _owned_size(value):
    # Conservative bound (shared scalar references counted repeatedly). Includes
    # mapping backing storage and slots; class metadata has no invocation data.
    size = sys.getsizeof(value)
    if isinstance(value, _OwnedNode):
        return size + sum(_owned_size(getattr(value, k)) for k in value._model.model_fields)
    if isinstance(value, MappingProxyType):
        return size + sys.getsizeof(dict(value)) + sum(_owned_size(k) + _owned_size(v) for k,v in value.items())
    if isinstance(value, tuple):
        return size + sum(_owned_size(v) for v in value)
    return size


def owned_problem(problem, deadline=None):
    """Capture at the selection boundary; ALL later selection reads use this copy.

    Three exact serializations per boundary prove source/copy equality while
    capturing; further lookups use the immutable request bytes, plus LIVE settings
    and exact placement guards. Unsupported input keeps the old guarded path.
    No mutation restrictions are imposed on producers or public DTOs.
    """
    if problem is None or isinstance(problem, _OwnedNode):
        return problem
    check(deadline)
    try:
        before = exact(problem.model_dump(mode='json'))
        if len(before) > MAX_BYTES // 4:
            check(deadline)
            return problem
        snapshot = _freeze(problem)
        proof = exact(snapshot.model_dump(mode='json'))
        after = exact(problem.model_dump(mode='json'))
    except (TypeError, ValueError, OverflowError, AttributeError):
        check(deadline)
        return problem
    check(deadline)
    if before != after:
        raise BudgetExpired('REQUEST_CHANGED_DURING_SNAPSHOT')
    if proof != before:
        # E.g. a live DTO permits int assignment to a declared float field while
        # Pydantic serializes it as float. Never treat representation mismatch as
        # source mutation or silently coerce data: keep the original guarded path.
        return problem
    # At most 2 MiB owned input, separate from the unchanged 8 MiB proof LRU.
    # Oversized requests retain the original exact pre/post guarded implementation.
    if _owned_size(snapshot) + sys.getsizeof(proof) > MAX_BYTES // 4:
        check(deadline)
        return problem
    check(deadline)
    object.__setattr__(snapshot, '_proof', proof)
    return snapshot


def selection_deadline(problem, deadline):
    """Start the existing implicit standalone budget BEFORE snapshot cost, and
    inherit an orchestration/nested budget without ever extending it.
    """
    end = budget_end(deadline)
    ctx = current()
    if ctx is not None and ctx.deadline is not None:
        end = ctx.deadline if end is None else min(end, ctx.deadline)
    if end is None and problem is not None:
        end = time.monotonic() + max(float(problem.time_limit_sec or 60), 1)
    if ctx is not None and end is not None:
        ctx.deadline = end
    return end


def _low_reuse_legacy(layouts, problem, deadline):
    from app.service.optimize import plan_score
    if plan_score.enabled():
        return False
    lengths = [len(r.placements or ()) for r in layouts]
    if not lengths or max(lengths) <= 1 or len(set(lengths)) == len(lengths):
        return True
    if problem is not None and not any((p.priority or 0) > 0 or (p.fragility_level or 0) > 0
                                       for p in problem.packages):
        return True
    # IDs only predict low reuse and BYPASS storage; they never constitute proof
    # of validity, geometry equality, objective equality or service coverage.
    seen = set()
    for layout in layouts:
        check(deadline)
        ids = {str(p.package_id) for p in layout.placements or ()}
        if seen.intersection(ids):
            return False
        seen.update(ids)
    return True


@contextmanager
def selection_inputs(layouts, problem, deadline):
    """Avoid snapshot/proof cost in low-reuse Legacy pools. Selection, scoring,
    hard validation and original deadlines remain unchanged. Other pools own
    request data; live placements/settings/config retain exact pre/post guards.
    """
    token = _bypass.set(_bypass.get() or _low_reuse_legacy(layouts, problem, deadline))
    try:
        yield problem if _bypass.get() else owned_problem(problem, deadline)
    finally:
        _bypass.reset(token)


def problem_key(problem, placements, extra=None):
    # Split identical immutable problem bytes from per-layout bytes. Equality still
    # compares COMPLETE content, never an object ID or hash-only digest.
    return ((problem._proof, exact(constraints())) if isinstance(problem, _OwnedNode) else
            exact((problem.model_dump(mode='json'), constraints())),
            exact(([p.model_dump(mode='json') for p in placements], extra)))


def retained_size(value):
    size = sys.getsizeof(value)
    if hasattr(value, "__dict__"):
        size += retained_size(vars(value))
    elif isinstance(value, dict):
        size += sum(retained_size(k) + retained_size(v) for k, v in value.items())
    elif isinstance(value, (tuple, list)):
        size += sum(retained_size(v) for v in value)
    return size


class CandidateContext:
    def __init__(self, deadline=None):
        self.deadline = deadline
        self.owner = threading.get_ident()
        self.records = OrderedDict()
        self.shared = {}  # exact immutable byte strings, refcounted by retained keys
        self.hits, self.misses = Counter(), Counter()
        self.bytes = self.peak_bytes = self.evictions = self.peak_records = 0

    @staticmethod
    def _parts(payload):
        if isinstance(payload, bytes):
            yield payload
        elif isinstance(payload, tuple):
            for part in payload:
                yield from CandidateContext._parts(part)

    @staticmethod
    def _containers(payload):
        if isinstance(payload, bytes):
            return 0
        if isinstance(payload, tuple):
            return sys.getsizeof(payload) + sum(CandidateContext._containers(p) for p in payload)
        return retained_size(payload)

    def _new_bytes(self, payload):
        return sum(sys.getsizeof(p) + 192 for p in set(self._parts(payload)) if p not in self.shared)

    def _acquire(self, payload):
        if isinstance(payload, bytes):
            if payload not in self.shared:
                self.shared[payload] = [payload, 0]
                self.bytes += sys.getsizeof(payload) + 192
            item = self.shared[payload]
            item[1] += 1
            return item[0]
        if isinstance(payload, tuple):
            return tuple(self._acquire(p) for p in payload)
        return payload

    def _release(self, payload):
        for part in self._parts(payload):
            item = self.shared[part]
            item[1] -= 1
            if item[1] == 0:
                self.bytes -= sys.getsizeof(part) + 192
                del self.shared[part]

    def memo(self, kind, make_key, fn, deadline=None, success=lambda v: v is not None):
        if _bypass.get():
            end = budget_end(deadline)
            if self.deadline is not None:
                end = self.deadline if end is None else min(end, self.deadline)
            outer = _computing_end.get()
            if outer is not None:
                end = outer if end is None else min(end, outer)
            check(end)
            token = _computing_end.set(end)
            try:
                value = fn()
                check(end)
                return value
            finally:
                _computing_end.reset(token)
        if self.owner != threading.get_ident():
            # Explicitly supplied contexts cannot export proofs across threads/jobs.
            return CandidateContext(self.deadline).memo(kind, make_key, fn, deadline, success)
        end = budget_end(deadline)
        if self.deadline is not None:
            end = self.deadline if end is None else min(end, self.deadline)
        outer = _computing_end.get()
        if outer is not None:
            end = outer if end is None else min(end, outer)
        check(end)
        try:
            payload = make_key()
        except (TypeError, ValueError, OverflowError, AttributeError):
            payload = None  # unsupported/nonfinite input: run the real checker
        check(end)
        key = (kind, payload)
        if payload is not None and key in self.records:
            self.hits[kind] += 1
            value, size = self.records[key]
            # Keep the interned stored key: pop/reinsert with an equal FRESH query
            # key would retain duplicate problem bytes outside the shared budget.
            self.records.move_to_end(key)
            check(end)
            return copy.deepcopy(value)
        self.misses[kind] += 1
        token = _computing_end.set(end)
        try:
            value = fn()
            check(end)
            if payload is None or not success(value):
                return value
            # A changed input mid-computation is uncertainty, never a reusable proof.
            try:
                unchanged = make_key() == payload
            except (TypeError, ValueError, OverflowError, AttributeError):
                unchanged = False
            if not unchanged:
                raise BudgetExpired('CANDIDATE_CHANGED_DURING_COMPUTATION')
            check(end)
            saved = copy.deepcopy(value)
            size = self._containers(payload) + retained_size(saved) + 512
            # Bound the retained exact proofs including shared-byte bookkeeping.
            all_bytes = sum(sys.getsizeof(p) + 192 for p in set(self._parts(payload)))
            if size + all_bytes > MAX_BYTES:
                return value
            while self.records and (len(self.records) >= MAX_RECORDS or
                                    self.bytes + size + self._new_bytes(payload) > MAX_BYTES):
                removed_key, (_, removed) = self.records.popitem(last=False)
                self._release(removed_key[1])
                self.bytes -= removed
                self.evictions += 1
            payload = self._acquire(payload)
            self.records[(kind, payload)] = (saved, size)
            self.bytes += size
            self.peak_bytes = max(self.peak_bytes, self.bytes)
            self.peak_records = max(self.peak_records, len(self.records))
            return value
        finally:
            _computing_end.reset(token)

    def stats(self):
        return dict(hits=dict(self.hits), misses=dict(self.misses), records=len(self.records),
                    retained_bytes=self.bytes, peak_bytes=self.peak_bytes, evictions=self.evictions,
                    shared_byte_strings=len(self.shared), peak_records=self.peak_records)


def current():
    value = _active.get()
    return value if value is not None and value.owner == threading.get_ident() else None


@contextmanager
def use_context(ctx):
    token = _active.set(ctx)
    try:
        yield ctx
    finally:
        _active.reset(token)


def invocation(fn=None, *, fresh=False):
    def decorate(function):
        sig = signature(function)
        @wraps(function)
        def wrapped(*args, **kwargs):
            ctx = None if fresh else current()
            if ctx is not None:
                return function(*args, **kwargs)
            end = sig.bind_partial(*args, **kwargs).arguments.get('deadline')
            owned = CandidateContext(end)
            with use_context(owned):
                try:
                    return function(*args, **kwargs)
                finally:
                    # Release candidate payloads at invocation exit, even if Python
                    # selector closures await cyclic GC. Keep counters only.
                    owned.records.clear()
                    owned.shared.clear()
                    owned.bytes = 0
        return wrapped
    return decorate(fn) if fn is not None else decorate


def cached_metric(kind):
    def decorate(fn):
        @wraps(fn)
        def wrapped(problem, placements, deadline=None):
            ctx = current()
            if ctx is None:
                return fn(problem, placements, deadline=deadline)
            return ctx.memo(kind, lambda: problem_key(problem, placements),
                            lambda: fn(problem, placements, deadline=deadline), deadline)
        return wrapped
    return decorate


def cached_components(fn):
    @wraps(fn)
    def wrapped(problem, placements, rehandling=None):
        ctx = current()
        if ctx is None:
            return fn(problem, placements, rehandling)
        from app.service.optimize import plan_score
        return ctx.memo('components', lambda: problem_key(problem, placements,
                        (rehandling, plan_score._config(), plan_score.EPS)),
                        lambda: fn(problem, placements, rehandling))
    return wrapped


def service_valid(problem, placements, deadline, ctx=None):
    from app.service.optimize.load_balance_search import validate_plan
    from app.service.optimize.optimization_client import must_load_missing
    from app.service.optimize.constraint_engine import ConstraintEngine
    ctx = ctx or current() or CandidateContext(deadline)
    def validate():
        packages = {str(p.id): p for p in problem.packages}
        try:
            # A graph with <=1 cargo vertex has no reusable expensive topology.
            # Still execute the real checker; only skip speculative graph proof.
            snapshot = None if _bypass.get() or len(placements) <= 1 else problem_key(problem, placements)
        except (TypeError, ValueError, OverflowError, AttributeError):
            snapshot = None  # no provenance: real validation, no graph shortcut
        token = _canonical_snapshot.set(snapshot)
        try:
            invalid = validate_plan(placements, problem.vehicle, packages, deadline)
        finally:
            _canonical_snapshot.reset(token)
        if not invalid and ConstraintEngine.v2_rules() and must_load_missing(problem, placements):
            invalid = ['MUST_LOAD_UNPLACED']
        return not invalid
    with use_context(ctx):
        return ctx.memo('service/full-balance-unload-H13', lambda: problem_key(problem, placements),
                        validate, deadline, success=lambda v: v is True)


def fragility_check(cls, placement, existing, packages):
    """Only the graph checker SUCCESS is order-independent, NOT whole validation.

    Its float operations are pairwise contact tests, followed by graph reachability
    to fragile nodes. There is no sum/load distribution whose order could change
    rounding. Permuting vertices preserves a successful proof. Invalid results are
    not cached, preserving original first-failure details and ordering.
    """
    ctx = current()
    snapshot = _canonical_snapshot.get()
    if ctx is None or snapshot is None:
        # Streaming producer coverage is not canonical full-plan coverage. Its
        # growing prefixes are normally distinct, so do not build speculative keys.
        return cls._check_fragility_uncached(placement, existing, packages)
    def key():
        # Full request/placement/physics snapshot is held by the surrounding
        # canonical validation, whose pre/post equality is mandatory before publish.
        # Recheck the actual graph inputs too: this checker reads only these pairwise
        # coordinates and fragile flags. No summation/order-sensitive load ledger.
        records = sorted((str(p.package_id), p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h)
                         for p in [*existing, placement])
        return snapshot, exact((records, sorted((str(k), v.fragile) for k, v in packages.items()),
                                constraints(), 'graph-reachability-success'))
    result = ctx.memo('fragility_graph', key,
                      lambda: cls._check_fragility_uncached(placement, existing, packages),
                      success=lambda v: v.passed)
    return result
