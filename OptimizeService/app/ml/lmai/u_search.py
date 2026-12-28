# Chép từ LoadMaster_AI/lmai/u_search.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Tìm kiếm của Lumo-U (01/12/2026, KE-HOACH-LUMO-U): SA của `sa.py` với bộ giải mã nhanh và không gian lời giải rộng hơn.

1. Bộ giải mã nhanh (`build` / `Draft`): chọn đúng các nước như `sa.decode` (cùng cột đặc trưng float32, cùng phép cộng)
   nhưng chỉ tính cột mà lời giải dùng, không dựng quan sát cho mô hình, không kiểm cuối hai lần.
2. Dừng sớm CHẮC CHẮN: `pack_count_first` khiến thiếu một kiện là kém 1000 điểm khoá trong khi J chỉ chênh vài trăm, nên
   lượt đã bỏ nhiều kiện hơn phương án hiện tại không thể được nhận → dừng giữa chừng. Kiện must_load không xếp được cũng
   vậy (phương án không hợp lệ). Kiểm cuối (dỡ hàng…) chỉ chạy khi lượt có thể được nhận.
3. Không gian lời giải rộng hơn (`Sol2`): thêm thứ tự xét kiện trong vùng (`PackConfig.order`, `onoise`, `oseed`).

Không dùng 3 (order="vol", onoise=0) và cùng số lần giải mã thì cho đúng phương án của `sa.anneal` (tests/test_u_search.py).

Review 3 (`Problem.review3`): khoá là `r3_plan.R3Key` (như `sa.py`), `profile` bị bỏ qua, không cột J. Dừng sớm chắc
chắn vẫn đúng: thiếu một kiện là +1000 năng lượng. Phương án đã kiểm cuối vào `r3_plan.PlanPool` (`st.plans`); lượt đủ kiện
bị từ chối mà chưa kiểm cuối thì chỉ kiểm khi nó có thể thay một phương án đang giữ (`PlanPool.wants`) — không đụng rng.
"""
from __future__ import annotations

import math
import time
from dataclasses import dataclass, field, replace
from typing import Callable, Dict, List, Optional, Sequence, Tuple

import numpy as np

from . import profiles as PF
from .env import DJ_CLIP, F_CONTACT, R3_TERMS, _JPotential, place_terms, stop_cargo
from .packer import ORDERS, PackConfig, Packer, orders_for  # noqa: F401
from .plan_score import score
from .problem import Placement, Problem
from .result import PlanResult, finish
from .sa import (ADDABLE, BUFS, F_DJ, F_PEN, F_Y, NO_KEY, PRESET_DBLF, PRESET_J, ROTS, T0, T_END, SAStats, Sol)
from .teacher import F_CX, F_CY, F_OZ, F_SUP, F_TOP, F_VOL, F_WALL, F_XZ0, F_Z, PRESETS, presets

COUNT_GAP = 1000.0
F_PI = 100        # cột chính sách học (u_model.Policy); chỉ có khi truyền policy


@dataclass(frozen=True)
class Sol2:
    """Lời giải của U: như `sa.Sol` + thứ tự xét kiện. `order` trong `packer.ORDERS`; onoise = nhiễu nhân vào khoá sắp."""
    w: Tuple[Tuple[int, float], ...]
    noise: float = 0.0
    seed: int = 0
    buf: int = 5
    rot: int = 6
    order: str = "vol"
    onoise: float = 0.0
    oseed: int = 0

    @staticmethod
    def of(w: Dict[int, float], noise: float = 0.0, seed: int = 0, buf: int = 5, rot: int = 6, order: str = "vol",
           onoise: float = 0.0, oseed: int = 0) -> "Sol2":
        return Sol2(tuple(sorted((int(k), float(v)) for k, v in w.items())), float(noise), int(seed), int(buf), int(rot),
                    str(order), float(onoise), int(oseed))

    @staticmethod
    def from_sol(s) -> "Sol2":
        return s if isinstance(s, Sol2) else Sol2(s.w, s.noise, s.seed, s.buf, s.rot)

    def weights(self) -> Dict[int, float]:
        return dict(self.w)

    def to_json(self) -> list:
        return [[list(x) for x in self.w], self.noise, self.seed, self.buf, self.rot, self.order, self.onoise, self.oseed]

    @staticmethod
    def from_json(d) -> "Sol2":
        return Sol2.of({int(k): float(v) for k, v in d[0]}, *d[1:])


class Draft:
    """Một lượt giải mã xong (hoặc dừng sớm: `aborted`). `key` lạc quan (giả sử hợp lệ) tính ngay, `result()` kiểm đủ."""

    __slots__ = ("problem", "packer", "pls", "aborted", "_res", "_score", "seconds", "steps")

    def __init__(self, problem: Problem, packer: Packer, aborted: bool, seconds: float, steps: int):
        self.problem, self.packer, self.aborted, self.seconds, self.steps = problem, packer, aborted, seconds, steps
        self._res: Optional[PlanResult] = None
        self._score: Dict[str, float] = {}
        pls = packer.state.placements() if not aborted else []
        if pls and packer.two_pass:
            from .load_order import loading_order
            pls = loading_order(pls, {p.id: p.stop_index for p in problem.packages} if problem.review3 else None)
        self.pls = pls

    def j(self, profile) -> float:
        k = id(profile)
        if k not in self._score:
            self._score[k] = score(self.problem, self.pls, profile).j
        return self._score[k]

    def optimistic_key(self, profile) -> float:
        if self.aborted or not self.pls:
            return NO_KEY
        if self.problem.review3:
            from .r3_plan import search_key
            return search_key(self.problem, self.pls, True)
        if profile is None:
            frac = sum(p.packed_l * p.packed_w * p.packed_h for p in self.pls) / max(1e-9, self.problem.cargo_volume)
            return 1000.0 + 100.0 * frac + 0.1 * frac
        return self.j(profile) + (COUNT_GAP * len(self.pls) if PF.pack_count_first() else 0.0)

    def result(self) -> Optional[PlanResult]:
        if self.aborted:
            return None
        if self._res is None:
            self._res = finish(self.problem, self.packer, "SA", self.seconds)
        return self._res

    def key(self, profile) -> float:
        res = self.result()
        if res is None or not res.verdict.valid or not res.placements:
            return NO_KEY
        return self.optimistic_key(profile)


class Scorer:
    """Cột đặc trưng của ứng viên, đúng số của `PackingEnv.observe` (float32), chỉ cho các cột được hỏi."""

    def __init__(self, problem: Problem, packer: Packer, profile, need_dj: bool):
        v = problem.vehicle
        self.p, self.pk, self.st = problem, packer, packer.state
        self.L, self.W, self.H = v.inner_l, v.inner_w, v.inner_h
        self.ratio = max(1e-6, v.max_cog_offset_ratio)
        self.v_cont = max(1e-9, float(v.inner_l * v.inner_w * v.inner_h))
        self.n_total = max(1, len(problem.packages))
        self.zone_cargo: Dict[int, float] = stop_cargo(problem)   # Review 3: thể tích cả chuyến (như env)
        self.weights = np.array([q.weight for q in problem.packages], float)
        self.wscale = max(1.0, max((q.weight for q in problem.packages), default=1.0))   # như PackingEnv.reset
        self.pot = _JPotential(problem) if need_dj else None
        self.prof = PF.with_w_n(profile, 3.0) if need_dj else None   # env: profile_train; w_n không vào dj / pen
        self._X = None
        self.policy = self.feats = None      # u_model.Policy / CandFeatures, do u_lns.build đặt

    def begin(self) -> int:
        """Gọi ở đầu mỗi bước; trả số ứng viên."""
        cands = self.pk.candidates
        self._X = np.array([(c.x, c.y, c.z, c.l, c.w, c.h, c.support_ratio, c.pkg_idx) for c in cands], float)
        self._dj = None
        self._terms = None
        return len(cands)

    def col(self, k: int) -> np.ndarray:
        X, st = self._X, self.st
        if k == F_Z:
            f = X[:, 2] / self.H
        elif k == F_Y:
            f = X[:, 1] / self.W
        elif k == F_XZ0:
            z = self.pk.zone
            f = (X[:, 0] - z.x0) / max(1.0, z.x1 - z.x0)
        elif k == F_TOP:
            f = (X[:, 2] + X[:, 5]) / self.H
        elif k == F_SUP:
            f = X[:, 6]
        elif k == F_VOL:
            f = X[:, 3] * X[:, 4] * X[:, 5] / self.zone_cargo.get(self.pk.zone.stop_index, 1.0)
        elif k in (F_CX, F_CY):
            m = self.weights[X[:, 7].astype(int)]
            w2 = st.total_weight + m
            if k == F_CX:
                f = ((st.mx + m * (X[:, 0] + X[:, 3] / 2)) / w2 - self.L / 2) / self.L / self.ratio
            else:
                f = ((st.my + m * (X[:, 1] + X[:, 4] / 2)) / w2 - self.W / 2) / self.W / self.ratio
            f = np.clip(f, -3, 3)
        elif k == F_OZ:
            f = np.array(self.pk.cand_oz[: len(X)], float)
        elif k == F_WALL:
            f = ((np.abs(X[:, 1] - self.pk.dy0) < 1e-3) | (np.abs(X[:, 1] + X[:, 4] - self.pk.dy1) < 1e-3)).astype(float)
        elif k in (F_DJ, F_PEN):
            if self._dj is None:
                cands = self.pk.candidates
                n = float(self.n_total)
                w = self.prof.weights
                dphi = self.pot.cand_deltas(cands, self.p.packages, w)
                pen = -w[0] * np.array(self.pk.cand_oz[: len(cands)], float) + n * dphi
                dj = self.prof.w_vol * (X[:, 3] * X[:, 4] * X[:, 5]) / self.v_cont * n + pen
                self._dj = (np.clip(dj, -DJ_CLIP, DJ_CLIP), np.clip(pen, -DJ_CLIP, DJ_CLIP))
            f = self._dj[0] if k == F_DJ else self._dj[1]
        elif k in R3_TERMS:   # Review 3 bước 4.3: cùng phép tính với PackingEnv.place_terms
            if self._terms is None:
                self._terms = place_terms(self.st, self.pk.candidates, self.wscale)
            f = self._terms[:, k - F_CONTACT]
        elif k == F_PI:
            if self.policy is None:
                return np.zeros(len(X), np.float32)
            f = self.policy.column(self, self.feats)
        else:
            raise KeyError(k)
        return f.astype(np.float32)

    def linear(self, w: Sequence[Tuple[int, float]]) -> np.ndarray:
        s = np.zeros(len(self._X))
        for k, v in w:
            f = self.col(k)
            s += v * (np.abs(f) if k in (F_CX, F_CY) else f)
        return s

    def placed(self, c) -> None:
        if self.pot is not None:
            self.pot.add(c, self.p.packages[c.pkg_idx])


def build(problem: Problem, sol, profile, min_count: int = 0, must_abort: bool = False,
          hook: Optional[Callable] = None, max_candidates: int = 128) -> Draft:
    """Giải mã `sol` thành một phương án. min_count > 0: dừng sớm khi không còn xếp được từng ấy kiện; must_abort: dừng
    sớm khi một kiện must_load không xếp được (chỉ dùng khi đã có phương án hợp lệ). hook(packer, scorer, scores) →
    scores mới (cho chính sách học), None = không đổi."""
    t0 = time.perf_counter()
    sol = Sol2.from_sol(sol)
    pk = Packer(problem, PackConfig(buffer_k=sol.buf, per_rot=sol.rot, max_candidates=max_candidates, order=sol.order,
                                    onoise=sol.onoise, oseed=sol.oseed))
    w = sol.w
    need_dj = profile is not None and any(k in (F_DJ, F_PEN) for k, _ in w)
    if profile is None:
        w = tuple((k, v) for k, v in w if k not in (F_DJ, F_PEN))
    sc = Scorer(problem, pk, profile, need_dj)
    if problem.pinned:
        from .u_lns import seed_pot
        seed_pot(sc.pot, problem)
    rng = np.random.default_rng(sol.seed) if sol.noise > 0 else None
    n_total = len(problem.packages)
    steps = seen = 0
    while pk.candidates and not pk.done:
        if len(pk.unplaced) > seen:
            if min_count and n_total - len(pk.unplaced) < min_count:
                return Draft(problem, pk, True, time.perf_counter() - t0, steps)
            if must_abort and not problem.review3 and any(problem.packages[i].must_load for i in pk.unplaced[seen:]):
                return Draft(problem, pk, True, time.perf_counter() - t0, steps)
            seen = len(pk.unplaced)
        n = sc.begin()
        s = sc.linear(w)
        if hook is not None:
            s = hook(pk, sc, s)
        if rng is not None:
            s = s + sol.noise * rng.standard_normal(n)
        c, _ = pk.apply(int(np.argmin(s)))
        sc.placed(c)
        steps += 1
    if min_count and n_total - len(pk.unplaced) < min_count:
        return Draft(problem, pk, True, time.perf_counter() - t0, steps)
    return Draft(problem, pk, False, time.perf_counter() - t0, steps)


def offer(pool, d: "Draft") -> None:
    """Review 3: đưa một lượt giải mã chưa kiểm cuối vào bộ giữ phương án nếu nó đủ kiện và có thể thay một phương án đang
    giữ — chỉ khi đó mới chạy kiểm cuối (`Draft.result`)."""
    if pool is None or d.aborted or len(d.pls) != len(d.problem.packages):
        return
    from .r3_plan import pool_add_result, view_of
    if pool.wants(view_of(d.problem, d.pls, True)):
        pool_add_result(pool, d.result())


def neighbour(sol: Sol2, rng: np.random.Generator, orders: Sequence[str] = (), addable: Dict = ADDABLE) -> Sol2:
    """Như `sa.neighbour`; `orders` khác rỗng: thêm bước đổi thứ tự xét kiện."""
    w = sol.weights()
    noise, seed, buf, rot = sol.noise, sol.seed, sol.buf, sol.rot
    order, onoise, oseed = sol.order, sol.onoise, sol.oseed
    active = [k for k in w if k != F_OZ]
    u = rng.random()
    if orders and rng.random() < 0.30:
        if rng.random() < 0.4:
            order = str(orders[int(rng.integers(len(orders)))])
        else:
            onoise = float(min(0.6, max(0.0, onoise + 0.15 * rng.standard_normal())))
            oseed = int(rng.integers(1 << 30))
    elif u < 0.1:
        if rng.random() < 0.5:
            buf = int(BUFS[int(rng.integers(len(BUFS)))])
        else:
            rot = int(ROTS[int(rng.integers(len(ROTS)))])
    elif u < 0.55 and active:
        k = active[int(rng.integers(len(active)))]
        w[k] *= math.exp(0.5 * rng.standard_normal())
    elif u < 0.85:
        absent = [k for k in addable if k not in w]
        if absent and (rng.random() < 0.6 or len(active) <= 1):
            k = absent[int(rng.integers(len(absent)))]
            sign, mag = addable[k]
            w[k] = sign * mag * math.exp(0.5 * rng.standard_normal())
        elif len(active) > 1:
            del w[active[int(rng.integers(len(active)))]]
    else:
        noise = float(min(0.2, max(0.0, noise + 0.04 * rng.standard_normal())))
        seed = int(rng.integers(1 << 30))
    w.setdefault(F_OZ, 10.0)
    return Sol2.of(w, noise, seed, buf, rot, order, onoise, oseed)


def default_starts(problem: Optional[Problem] = None) -> List[Sol2]:
    """4 bộ Heuristic-4 (`teacher.presets(problem)`) + PRESET_J + PRESET_DBLF."""
    return [Sol2.of(w) for w in list(presets(problem)) + [PRESET_J]] + [Sol2.of(PRESET_DBLF, buf=1, rot=21)]


@dataclass
class UStats(SAStats):
    aborted: int = 0
    unchecked: int = 0      # lượt bị từ chối mà không cần kiểm cuối


def anneal(problem: Problem, profile, deadline: float, starts: Sequence = (), seed: int = 0,
           max_evals: Optional[int] = None, t0: float = T0, t_end: float = T_END, orders: Sequence[str] = (),
           bound: bool = True, hook: Optional[Callable] = None, log: Optional[list] = None, plan_pool=None):
    """Như `sa.anneal`. `starts`: Sol / Sol2 hoặc (Sol, PlanResult | Draft | None). `bound`: dừng sớm chắc chắn + hoãn kiểm
    cuối. `log`: nếu có, ghi (Sol2, khoá) của mọi lượt đã biết khoá thật. Review 3: `profile` bị bỏ qua; `plan_pool`
    (None → tạo mới) giữ phương án, trả ở `st.plans`."""
    r3 = bool(problem.review3)
    prof = None if r3 else (PF.get(profile) if isinstance(profile, str) else profile)
    from .sa import ADDABLE_R3
    addable = ADDABLE_R3 if r3 else ADDABLE
    orders = orders_for(problem, orders)   # Review 3: chỉ xáo cấp 2–3; đường cũ: đúng các thứ tự như trước
    rng = np.random.default_rng([int(problem.seed or 0), int(seed), 11])
    st = UStats()
    pool = None
    if r3:
        from .r3_plan import PlanPool, pool_add_result
        pool = st.plans = plan_pool if plan_pool is not None else PlanPool()
    t_start = time.monotonic()
    starts = list(starts) or default_starts(problem)

    def budget_left() -> bool:
        return time.monotonic() < deadline and (max_evals is None or st.evaluations < max_evals)

    cut = bound and (r3 or (prof is not None and PF.pack_count_first()))
    best = cur = None            # (sol, kết quả)
    best_key = cur_key = NO_KEY
    cur_n = 0
    for item in starts:
        sol, res = item if isinstance(item, tuple) else (item, None)
        sol = Sol2.from_sol(sol)
        if res is None:
            if st.evaluations and not budget_left():
                break
            ok = cut and best_key > NO_KEY
            d = build(problem, sol, prof, min_count=cur_n if ok else 0, must_abort=ok, hook=hook)
            st.evaluations += 1
            if d.aborted:
                st.aborted += 1
                continue
            if ok and d.optimistic_key(prof) <= best_key:
                st.unchecked += 1
                offer(pool, d)
                continue
            k, res = d.key(prof), d.result()
        else:
            k = _key_of(res, prof)
        if pool is not None:
            pool_add_result(pool, res)
        if log is not None:
            log.append((sol, k))
        if best is None or k > best_key:
            best, best_key, cur, cur_key = (sol, res), k, (sol, res), k
            cur_n = len(res.placements) if k > NO_KEY else 0
    st.start_key = best_key
    if best is None:
        return None, None, st
    st.trace.append((st.evaluations, best_key))
    span = max(1e-6, deadline - time.monotonic())
    t_first = time.monotonic()
    seen = {best[0]}
    stale = 0
    while budget_left() and stale < 200:
        frac = min(1.0, (time.monotonic() - t_first) / span)
        temp = t0 * (t_end / t0) ** frac
        cand = neighbour(cur[0], rng, orders, addable)
        if cand in seen:
            stale += 1
            continue
        stale = 0
        seen.add(cand)
        ok = cut and cur_key > NO_KEY
        d = build(problem, cand, prof, min_count=cur_n if ok else 0, must_abort=ok, hook=hook)
        st.evaluations += 1
        if d.aborted:            # chắc chắn kém phương án hiện tại hàng trăm điểm khoá: exp(…) = 0
            st.aborted += 1
            rng.random()
            continue
        opt = d.optimistic_key(prof)
        drew = False
        if ok and opt < cur_key:
            drew = True
            if rng.random() >= math.exp(max(-700.0, (opt - cur_key) / temp)):
                st.unchecked += 1
                offer(pool, d)
                continue
        k = d.key(prof)
        if pool is not None:
            pool_add_result(pool, d.result())
        if log is not None:
            log.append((cand, k))
        if k >= cur_key or (drew and k > NO_KEY) or (not drew and rng.random() < math.exp(max(-700.0, (k - cur_key) / temp))):
            cur, cur_key = (cand, d.result()), k
            cur_n = len(d.pls) if k > NO_KEY else 0
            st.accepted += 1
        if k > best_key + 1e-9:
            best, best_key = (cand, d.result()), k
            st.improved += 1
            st.trace.append((st.evaluations, best_key))
    st.best_key = best_key
    st.seconds = time.monotonic() - t_start
    best[1].algorithm = "SA"
    return best[1], best[0], st


def _key_of(res: PlanResult, prof) -> float:
    from .sa import key_of
    return key_of(res, prof)
