# Chép từ LoadMaster_AI/lmai/u_lns.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Tìm kiếm dựng lại phần đuôi của Lumo-U (KE-HOACH-LUMO-U, cấu hình P3).

Lời giải = dãy đoạn [(bước bắt đầu, Sol2), …]: từ bước đó trở đi dựng theo Sol2 ấy. Láng giềng của một phương án:
- dựng lại cả bài với Sol2 đột biến (như SA cũ), hoặc
- giữ nguyên các nước tới một mốc (ảnh chụp bộ dựng) rồi dựng phần đuôi với Sol2 đột biến: rẻ hơn (trung bình nửa lượt) và
  sửa được chỗ xếp dở ở cuối mà không phá phần đầu đang tốt.
Dựng lại được chính xác từ dãy đoạn (`replay`): tất định theo bài + đoạn.
"""
from __future__ import annotations

import math
import time
from collections import deque
from dataclasses import dataclass
from typing import Callable, List, Optional, Sequence, Tuple

import numpy as np

from . import profiles as PF
from .env import _JPotential
from .packer import PackConfig, Packer
from .problem import Problem
from .sa import ADDABLE, F_DJ, F_PEN, NO_KEY, T0, T_END
from .state import Candidate, LoadState, _PairCache
from .u_search import F_PI, Draft, Scorer, Sol2, UStats, default_starts, neighbour

Segs = Tuple[Tuple[int, Sol2], ...]
ADD_PI = {**ADDABLE, F_PI: (1.0, 0.5)}      # khi có chính sách học: thêm cột F_PI vào bước thêm / bỏ đặc trưng


def clone_state(st: LoadState) -> LoadState:
    new = LoadState.__new__(LoadState)
    d = dict(st.__dict__)
    for k, v in d.items():
        if isinstance(v, np.ndarray):
            d[k] = v.copy()
    d["supporters"] = list(st.supporters)
    d["layer_supporters"] = list(st.layer_supporters)
    d["eps"] = set(st.eps)
    d["_pairs"] = _PairCache()
    new.__dict__.update(d)
    return new


def clone_packer(pk: Packer) -> Packer:
    new = Packer.__new__(Packer)
    new.__dict__.update(pk.__dict__)
    new.state = clone_state(pk.state)
    new.queue, new.buffer, new.unplaced = deque(pk.queue), list(pk.buffer), list(pk.unplaced)
    new.candidates, new.cand_oz = list(pk.candidates), list(pk.cand_oz)
    return new


def clone_pot(pot: Optional[_JPotential]) -> Optional[_JPotential]:
    if pot is None:
        return None
    new = _JPotential.__new__(_JPotential)
    new.__dict__.update(pot.__dict__)
    new.garr, new.parent = dict(pot.garr), list(pot.parent)
    new.gidx = {k: list(v) for k, v in pot.gidx.items()}
    new.values = dict(pot.values)
    return new


def seed_pot(pot: Optional[_JPotential], problem: Problem) -> None:
    """Kiện ghim tính vào thế năng J từ đầu."""
    if pot is not None and problem.pinned:
        by_id = {p.id: p for p in problem.packages}
        for p in sorted(problem.pinned, key=lambda q: (q.z, q.x, q.y)):
            pot.add(Candidate(-1, -1, p.rotation_type, p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h, 1.0), by_id[p.package_id])


def _cfg(sol: Sol2, max_candidates: int = 128) -> PackConfig:
    return PackConfig(buffer_k=sol.buf, per_rot=sol.rot, max_candidates=max_candidates, order=sol.order,
                      onoise=sol.onoise, oseed=sol.oseed)


def recfg(pk: Packer, sol: Sol2) -> None:
    """Đổi cấu hình bộ dựng giữa chừng: xếp lại phần hàng chờ còn lại của vùng theo thứ tự mới rồi tính lại ứng viên."""
    old, new = pk.cfg, _cfg(sol)
    if old == new:
        return
    pk.cfg = new
    if (old.order, old.onoise, old.oseed) != (new.order, new.onoise, new.oseed):
        pk._rank = None if new.order == "vol" and new.onoise <= 0 else pk._ranks(new)
        pkgs = pk.problem.packages
        idx = list(pk.buffer) + list(pk.queue)
        if pk._rank is None:
            idx.sort(key=lambda i: (pkgs[i].volume, pkgs[i].weight), reverse=True)
        else:
            idx.sort(key=lambda i: pk._rank[i], reverse=True)
        if pk.problem.physics_v2:
            idx.sort(key=lambda i: not pkgs[i].must_load)
        pk.buffer, pk.queue = [], deque(idx)
    elif new.buffer_k < len(pk.buffer):
        pk.queue.extendleft(reversed(pk.buffer[new.buffer_k:]))
        pk.buffer = pk.buffer[: new.buffer_k]
    pk.refresh()


@dataclass
class Ckpt:
    step: int
    packer: Packer
    pot: Optional[_JPotential]
    segs: Segs


class Plan:
    """Draft + dãy đoạn + các ảnh chụp dọc đường."""

    __slots__ = ("draft", "segs", "ckpts")

    def __init__(self, draft: Draft, segs: Segs, ckpts: List[Ckpt]):
        self.draft, self.segs, self.ckpts = draft, segs, ckpts


def marks_of(n_total: int, k: int) -> set:
    return {max(1, round(n_total * i / (k + 1))) for i in range(1, k + 1)} if k > 0 else set()


def build(problem: Problem, sol: Sol2, profile, start: Optional[Ckpt] = None, min_count: int = 0, must_abort: bool = False,
          n_ckpt: int = 10, marks: Optional[set] = None, tail: Segs = (), hook: Optional[Callable] = None,
          policy=None) -> Plan:
    """Như `u_search.build`, bắt đầu từ ảnh chụp `start` (None: từ đầu) và chụp lại ở ~n_ckpt mốc. `tail`: các đoạn sau
    nữa (bước, Sol2) để dựng lại đúng một lời giải nhiều đoạn."""
    t0 = time.perf_counter()
    marks = marks_of(len(problem.packages), n_ckpt) if marks is None else marks
    if start is None:
        pk, pot, step = Packer(problem, _cfg(sol)), _JPotential(problem) if profile is not None else None, 0
        segs: Segs = ((0, sol),)
        seed_pot(pot, problem)
    else:
        pk, pot, step = clone_packer(start.packer), clone_pot(start.pot), start.step
        segs = start.segs + ((step, sol),)
        recfg(pk, sol)
    sc = Scorer(problem, pk, profile, False)
    sc.pot, sc.prof = pot, (PF.with_w_n(profile, 3.0) if profile is not None else None)
    if policy is not None and profile is not None:
        from .u_model import CandFeatures
        sc.policy, sc.feats = policy, CandFeatures(problem, pk, profile)

    def use(s: Sol2):
        w = s.w if profile is not None else tuple((k, v) for k, v in s.w if k not in (F_DJ, F_PEN))
        return w, s.noise, (np.random.default_rng(s.seed) if s.noise > 0 else None)

    w, noise, rng = use(sol)
    todo = list(tail)
    n_total = len(problem.packages)
    ckpts: List[Ckpt] = []
    seen = 0
    while pk.candidates and not pk.done:
        if todo and todo[0][0] == step:
            s2 = todo.pop(0)[1]
            segs = segs + ((step, s2),)
            recfg(pk, s2)
            w, noise, rng = use(s2)
            if not pk.candidates or pk.done:
                break
        if len(pk.unplaced) > seen:
            if min_count and n_total - len(pk.unplaced) < min_count:
                return Plan(Draft(problem, pk, True, time.perf_counter() - t0, step), segs, [])
            if must_abort and any(problem.packages[i].must_load for i in pk.unplaced[seen:]):
                return Plan(Draft(problem, pk, True, time.perf_counter() - t0, step), segs, [])
            seen = len(pk.unplaced)
        if step in marks and (start is None or step > start.step):
            ckpts.append(Ckpt(step, clone_packer(pk), clone_pot(pot), segs))
        n = sc.begin()
        s = sc.linear(w)
        if hook is not None:
            s = hook(pk, sc, s)
        if rng is not None:
            s = s + noise * rng.standard_normal(n)
        c, _ = pk.apply(int(np.argmin(s)))
        if pot is not None:
            pot.add(c, problem.packages[c.pkg_idx])
        step += 1
    ab = bool(min_count and n_total - len(pk.unplaced) < min_count)
    return Plan(Draft(problem, pk, ab, time.perf_counter() - t0, step), segs, ckpts)


def replay(problem: Problem, segs: Segs, profile, policy=None, hook: Optional[Callable] = None) -> Draft:
    return build(problem, segs[0][1], profile, n_ckpt=0, tail=segs[1:], policy=policy, hook=hook).draft


@dataclass
class LStats(UStats):
    suffix: int = 0           # lượt dựng lại đuôi
    suffix_best: int = 0      # lần dựng lại đuôi cho phương án tốt nhất mới


def anneal(problem: Problem, profile, deadline: float, starts: Sequence = (), seed: int = 0, max_evals: Optional[int] = None,
           t0: float = T0, t_end: float = T_END, orders: Sequence[str] = (), p_suffix: float = 0.6, n_ckpt: int = 10,
           hook: Optional[Callable] = None, log: Optional[list] = None, on_best: Optional[Callable] = None,
           policy=None, pool: Sequence[Sol2] = (), p_pool: float = 0.0):
    """SA với hai loại láng giềng. Trả (PlanResult, Segs, LStats). `pool` (thứ tự ưu tiên giảm dần) + p_pool: thỉnh thoảng
    lấy lời giải của kho (hoặc láng giềng của nó) thay cho láng giềng của lời giải hiện tại — U-A."""
    prof = PF.get(profile) if isinstance(profile, str) else profile
    rng = np.random.default_rng([int(problem.seed or 0), int(seed), 12])
    st = LStats()
    t_start = time.monotonic()
    cut = prof is not None and PF.pack_count_first()
    addable = ADD_PI if policy is not None else ADDABLE

    def budget_left() -> bool:
        return time.monotonic() < deadline and (max_evals is None or st.evaluations < max_evals)

    best = cur = None            # Plan
    best_key = cur_key = NO_KEY
    cur_n = 0
    for item in list(starts) or default_starts():
        sol = Sol2.from_sol(item[0] if isinstance(item, tuple) else item)
        if st.evaluations and not budget_left():
            break
        ok = cut and best_key > NO_KEY
        pl = build(problem, sol, prof, min_count=cur_n if ok else 0, must_abort=ok, n_ckpt=n_ckpt, hook=hook, policy=policy)
        st.evaluations += 1
        d = pl.draft
        if d.aborted:
            st.aborted += 1
            continue
        if ok and d.optimistic_key(prof) <= best_key:
            st.unchecked += 1
            continue
        k = d.key(prof)
        if log is not None:
            log.append((pl.segs, k))
        if best is None or k > best_key:
            best, best_key, cur, cur_key = pl, k, pl, k
            cur_n = len(d.pls) if k > NO_KEY else 0
    st.start_key = best_key
    if best is None:
        return None, None, st
    st.trace.append((st.evaluations, best_key))
    t_first = time.monotonic()
    span = max(1e-6, deadline - t_first)
    marks = marks_of(len(problem.packages), n_ckpt)
    seen = {best.segs}
    stale = 0
    while budget_left() and stale < 200:
        frac = min(1.0, (time.monotonic() - t_first) / span)
        temp = t0 * (t_end / t0) ** frac
        ck = None
        if cur.ckpts and rng.random() < p_suffix:
            ck = cur.ckpts[int(rng.integers(len(cur.ckpts)))]
            base = ck.segs[-1][1]
        else:
            base = cur.segs[0][1]
        if pool and rng.random() < p_pool:
            base = pool[min(len(pool) - 1, int(rng.exponential(max(1.0, len(pool) / 4))))]
            sol = base if rng.random() < 0.6 else neighbour(base, rng, orders, addable)
        else:
            sol = neighbour(base, rng, orders, addable)
        segs = (ck.segs if ck is not None else ()) + ((ck.step if ck is not None else 0, sol),)
        if segs in seen:
            stale += 1
            continue
        stale = 0
        seen.add(segs)
        ok = cut and cur_key > NO_KEY
        pl = build(problem, sol, prof, start=ck, min_count=cur_n if ok else 0, must_abort=ok, marks=marks, hook=hook,
                   policy=policy)
        st.evaluations += 1
        st.suffix += ck is not None
        d = pl.draft
        if d.aborted:
            st.aborted += 1
            continue
        opt = d.optimistic_key(prof)
        if ok and opt < cur_key and rng.random() >= math.exp(max(-700.0, (opt - cur_key) / temp)):
            st.unchecked += 1
            continue
        k = d.key(prof)
        if log is not None:
            log.append((pl.segs, k))
        if ck is not None:
            pl.ckpts = [c for c in cur.ckpts if c.step <= ck.step] + pl.ckpts
        if k >= cur_key or (ok and k > NO_KEY) or (not ok and rng.random() < math.exp(max(-700.0, (k - cur_key) / temp))):
            cur, cur_key = pl, k
            cur_n = len(d.pls) if k > NO_KEY else 0
            st.accepted += 1
        if k > best_key + 1e-9:
            best, best_key = pl, k
            st.improved += 1
            st.suffix_best += ck is not None
            st.trace.append((st.evaluations, best_key))
            if on_best is not None:
                on_best(pl, k)
    st.best_key = best_key
    st.seconds = time.monotonic() - t_start
    res = best.draft.result()
    res.algorithm = "SA"
    return res, best.segs, st
