# Chép từ LoadMaster_AI/lmai/deadline.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Per-invocation cooperative monotonic budget; no worker killing or RNG.

A check can stop only between units of work (e.g. one NumPy kernel). Timeout
never proves physical invalidity. A caller must discard an unfinished candidate.
The scoped value preserves old two-argument builder hooks and is isolated by
ContextVar for concurrent jobs; process workers receive relative budgets.
"""
from contextlib import contextmanager
from contextvars import ContextVar
import time

class BudgetExpired(TimeoutError):
    """Computation stopped without a completed result, not a constraint failure."""

_active = ContextVar('lmai_deadline', default=None)

def current(deadline=None):
    outer = _active.get()
    return outer if deadline is None else deadline if outer is None else min(deadline, outer)

def check(deadline=None):
    end = current(deadline)
    if end is not None and time.monotonic() >= end:
        raise BudgetExpired('OPTIMIZATION_TIME_LIMIT_REACHED')

def scan(items, deadline=None):
    check(deadline)
    for item in items:
        check(deadline)
        yield item
    check(deadline)

@contextmanager
def budget(deadline):
    end = current(deadline)
    token = _active.set(end)
    try:
        check(end)
        yield end
        check(end)
    finally:
        _active.reset(token)
