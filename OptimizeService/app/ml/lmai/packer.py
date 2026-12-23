# Chép từ LoadMaster_AI/lmai/packer.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Vòng xếp hàng dùng chung cho AI và thuật toán mốc.

Đường cũ (`Problem.review3 = False`): xếp từng vùng, vùng sâu nhất (điểm giao cuối) trước. Trong vùng, kiện xếp theo thể
tích giảm dần như OptimizeService; AI được chọn trong K kiện kế tiếp (hàng chờ), mọi hướng xoay và mọi điểm đặt hợp lệ.
Không đặt được trong vùng thì thử cả thùng (vẫn giữ luật dỡ HC-09) — tính là một lần "dỡ-xếp lại" như bản gốc.

Review 3 (`Problem.review3`, KE-HOACH-CODE-LAI-REVIEW3 mục 8): không vùng. Vẫn xếp theo từng nhóm điểm giao (cấp 1: điểm
giao giảm dần, xếp hết nhóm này mới sang nhóm kế — tìm kiếm không xáo cấp này) nhưng mỗi nhóm có phạm vi X là cả thùng
`[0, inner_l]` (`Zone` giả, không gọi `compute_zones`), Y là cả bề rộng thùng; không thử "ngoài vùng", không đếm dỡ-xếp
lại. Trong một nhóm, thứ tự mặc định là khoá ba cấp "nen" (`base_layer_ranks`): kiện làm nền trước, trong lớp kiện to
trước, kiện cùng cỡ liền nhau. Tên thứ tự "vol" (mặc định của mọi lời giải cũ) dưới Review 3 là "nen"; thể tích giảm dần
thuần là "thetich".
"""
from __future__ import annotations

import os
from collections import deque
from dataclasses import dataclass
from typing import Callable, Dict, List, Optional, Tuple

import numpy as np

from .deadline import check, current, scan
from .problem import Problem
from .state import EPS, Candidate, LoadState, OUTSIDE_DOOR_FRAME  # noqa: F401 — test_pair_cache vá tên này
from .zones import Zone, compute_zones

REVIEW3_DEFAULT_ORDER = "nen"

# Bộ dựng biết H13 (sau M5, 26/11/2026): luật mới + bài có kiện must_load → hai lượt: lượt 0 đặt kiện must_load của MỌI
# vùng (vùng sâu trước) khi thùng còn trống, lượt 1 xếp phần còn lại như cũ — để hàng tràn từ vùng sâu không chiếm chỗ của
# kiện bắt buộc ở vùng sát cửa. Bài không có must_load: y hệt trước. LMAI_H13_HAI_LUOT=0 để tắt (đo so sánh).
H13_TWO_PASS = os.environ.get("LMAI_H13_HAI_LUOT", "1") == "1"


def unique_rows(a: np.ndarray) -> np.ndarray:
    """= np.unique(a, axis=0) cho mảng N×3 số thực: các hàng khác nhau, sắp theo cột 0 → 1 → 2 (28/11/2026, nhanh hơn
    vài lần vì không đổi sang kiểu có trường). Hàng trùng là trùng từng bit nên giữ hàng nào cũng như nhau. Mảng có -0.0
    hay NaN thì dùng thẳng np.unique: ở đó "bằng nhau" không còn là trùng bit và hàng được giữ tuỳ thuật toán sắp."""
    if len(a) < 2 or np.isnan(a).any() or ((a == 0) & np.signbit(a)).any():
        return np.unique(a, axis=0)
    s = a[np.lexsort((a[:, 2], a[:, 1], a[:, 0]))]
    keep = np.empty(len(s), dtype=bool)
    keep[0] = True
    keep[1:] = (s[1:] != s[:-1]).any(axis=1)
    return s[keep]


# Thứ tự xét kiện trong một vùng (Lumo-U): khoá càng lớn càng xét trước; hoà thì theo thể tích rồi khối lượng. "vol" là
# thứ tự cũ của OptimizeService.
ORDERS: Dict[str, Callable] = {
    "vol": lambda p: p.volume,
    "volasc": lambda p: -p.volume,
    "face": lambda p: max(p.l * p.w, p.l * p.h, p.w * p.h),
    "long": lambda p: max(p.l, p.w, p.h),
    "height": lambda p: p.h,
    "weight": lambda p: p.weight,
    "dens": lambda p: p.weight / max(1e-9, p.volume),
    "sigma": lambda p: -1.0 if p.sigma is None else min(float(p.sigma), 1e6),
    "prio": lambda p: float(p.priority or 0),
    # Review 3 (chỉ khi `Problem.review3`; đường cũ bỏ hai khoá này khỏi lựa chọn của tìm kiếm — `orders_for`)
    "nen": None,                       # khoá ba cấp: tính theo cả nhóm điểm giao (`base_layer_ranks`), không theo một kiện
    "thetich": lambda p: p.volume,     # thể tích giảm dần thuần (dưới Review 3 "vol" là "nen")
}
LEGACY_ORDERS = ("vol", "volasc", "face", "long", "height", "weight", "dens", "sigma", "prio")


def orders_for(problem: Problem, orders) -> tuple:
    """Các thứ tự tìm kiếm được xáo (cấp 2–3) cho bài này. Đường cũ: bỏ khoá chỉ có ở Review 3 → đúng lựa chọn như trước.
    Review 3: "vol" là chính thứ tự mặc định "nen" → bỏ "vol" để không thử hai lần một thứ tự."""
    orders = tuple(orders)
    if not orders:
        return orders
    if getattr(problem, "review3", False):
        return tuple(o for o in orders if o != "vol")
    return tuple(o for o in orders if o in LEGACY_ORDERS)


def resolve_order(problem: Problem, order: str) -> str:
    """Tên thứ tự thật của bài: dưới Review 3, "vol" (mặc định) là khoá ba cấp — hoặc, chỉ để ĐO đối chứng (LMAI_NEN=
    thetich), thể tích giảm dần thuần như đường cũ."""
    if order == "vol" and getattr(problem, "review3", False):
        return "thetich" if NEN_VARIANT == "thetich" else REVIEW3_DEFAULT_ORDER
    return order


def bearing_kg(p) -> float:
    """Tải (kg) kiện nhận được trên mặt trên dưới luật kg của Review 3, đúng như `LoadState` đang hiểu: không xếp chồng
    được (`stackable` False) → 0; `r3_stack_limit` (tải chồng của loại kiện; dễ vỡ → 0); `max_top_load_kg`. Số nào
    không khai thì không giới hạn (inf). Lấy giá trị nhỏ hơn."""
    if p.stackable is False:
        return 0.0
    cap = p.r3_stack_limit
    if p.max_top_load_kg is not None:
        cap = min(cap, max(0.0, float(p.max_top_load_kg)))
    return float(cap)


def size_key(p) -> Tuple[float, float, float]:
    """Cỡ của kiện (ba cạnh sắp giảm dần, làm tròn 0,1 cm): hai kiện cùng cỡ thì cùng khoá."""
    return tuple(sorted((round(p.l, 1), round(p.w, 1), round(p.h, 1)), reverse=True))


def _footprint(p) -> float:
    """Đáy rộng nhất mà kiện đặt được (theo các hướng xoay cho phép)."""
    best = 0.0
    for r in p.rotations() or [0]:
        l, w, _ = p.dims(r)
        best = max(best, l * w)
    return best


# Biến thể khoá lớp nền (thí nghiệm giai đoạn 2, đo trên rb-r3-dev — xem PROGRESS.md). Mặc định là biến thể đã chọn.
NEN_VARIANT = os.environ.get("LMAI_NEN", "mem")


def base_layer_ranks(problem: Problem, idx, onoise: float = 0.0, oseed: int = 0) -> Dict[int, tuple]:
    """Khoá sắp (sắp giảm dần) của các kiện `idx` — một nhóm điểm giao — theo cấp 2 và cấp 3 của Review 3.

    Kiện cùng cỡ gộp thành một khối (cấp 3: đi liền nhau). Mỗi khối có bậc lớp (cấp 2, lớn hơn = nền); trong một bậc,
    khối to trước (thể tích một kiện), hoà thì khối xuất hiện trước; trong khối, kiện nặng trước. `onoise` > 0 nhân thể
    tích của từng khối với e^{onoise·N(0,1)} (đổi thứ tự khối trong bậc, khối vẫn liền)."""
    pk = problem.packages
    groups: Dict[Tuple[float, float, float], List[int]] = {}
    for i in idx:
        groups.setdefault(size_key(pk[i]), []).append(i)
    keys = list(groups)
    gvol = {g: pk[groups[g][0]].volume for g in keys}
    if onoise > 0:
        e = np.exp(onoise * np.random.default_rng(oseed).standard_normal(len(keys)))
        gvol = {g: gvol[g] * float(f) for g, f in zip(keys, e)}
    tier, mult = _tiers(problem, groups)
    gvol = {g: gvol[g] * mult.get(g, 1.0) for g in keys}
    out: Dict[int, tuple] = {}
    for gi, g in enumerate(keys):
        for i in groups[g]:
            out[i] = (tier[g], gvol[g], -gi, pk[i].weight)
    return out


def _tiers(problem: Problem, groups: Dict[tuple, List[int]]):
    """(bậc lớp, hệ số nhân thể tích) của từng khối cùng cỡ. Bậc lớn hơn = nằm dưới (xếp trước)."""
    t = _tier_only(problem, groups)
    if isinstance(t, tuple):
        return t
    return t, {}


def _tier_only(problem: Problem, groups: Dict[tuple, List[int]]):
    pk = problem.packages
    v = NEN_VARIANT
    out: Dict[tuple, float] = {}
    if v in ("chiu", "chiu_nang", "diem2", "diem3", "mem", "mem2"):
        cap = {g: min(bearing_kg(pk[i]) for i in m) for g, m in groups.items()}
        kg = {g: float(np.mean([pk[i].weight for i in m])) for g, m in groups.items()}
        area = {g: _footprint(pk[m[0]]) for g, m in groups.items()}
        if v == "chiu":            # hai bậc: chịu được tải đè / không
            return {g: 1.0 if cap[g] > 0 else 0.0 for g in groups}
        if v == "chiu_nang":       # chịu tải trước; trong nhóm chịu tải: nặng hơn trung vị khối lượng trước
            med = float(np.median(list(kg.values())))
            return {g: (2.0 if kg[g] >= med else 1.0) if cap[g] > 0 else 0.0 for g in groups}
        # diem2 / diem3: điểm nền = trung bình hạng phần trăm (khối lượng, tải đè nhận được, đáy) trong nhóm
        gs = list(groups)

        def pct(d):
            vals = np.array([d[g] for g in gs], float)
            r = vals.argsort().argsort().astype(float)
            # không khai tải đè (inf) là trường hợp hay gặp: các khối đó cùng hạng (trung bình), không theo thứ tự nhập
            open_ = np.isinf(vals)
            if open_.any():
                r[open_] = r[open_].mean()
            return {g: (r[k] / max(1, len(gs) - 1)) for k, g in enumerate(gs)}
        pk_, pc, pa = pct(kg), pct(cap), pct(area)
        score = {g: (pk_[g] + pc[g] + pa[g]) / 3.0 for g in gs}
        if v in ("mem", "mem2"):   # một bậc; điểm nền đẩy khối lên trước: thể tích × (1 + α·điểm), không chịu tải → 0
            alpha = 0.5 if v == "mem" else 1.0
            return ({g: 0.0 for g in gs}, {g: 1.0 + alpha * (score[g] if cap[g] > 0 else 0.0) for g in gs})
        n = 2 if v == "diem2" else 3
        for g in gs:
            t = min(n - 1, int(score[g] * n)) if cap[g] > 0 else -1
            out[g] = float(t + 1)
        return out
    if v == "phang":               # không chia bậc: chỉ cấp 3 (to trước, cùng cỡ liền)
        return {g: 0.0 for g in groups}
    raise ValueError(f"LMAI_NEN lạ: {v!r}")


def review3_queue(problem: Problem, cfg: "PackConfig" = None) -> List[List[int]]:
    """Hàng chờ của Review 3 theo từng nhóm điểm giao (cấp 1: điểm giao giảm dần), trong nhóm theo thứ tự của `cfg`."""
    pk = Packer.__new__(Packer)
    pk.problem, pk.cfg = problem, cfg or PackConfig()
    pk.pinned = set()
    pk._rank = pk._ranks(pk.cfg)
    out = []
    for s in sorted({p.stop_index for p in problem.packages}, reverse=True):
        idx = [i for i, p in enumerate(problem.packages) if p.stop_index == s]
        out.append(pk._sort_idx(idx))
    return out


@dataclass
class PackConfig:
    buffer_k: int = 5          # số kiện trong hàng chờ AI được chọn
    per_rot: int = 6           # tối đa ứng viên giữ lại cho mỗi (kiện, hướng)
    max_candidates: int = 128  # tối đa ứng viên đưa vào mô hình
    order: str = "vol"         # thứ tự xét kiện trong vùng (ORDERS) — Lumo-U; mặc định như cũ
    onoise: float = 0.0        # nhiễu của thứ tự: khoá × e^{onoise·N(0,1)} (khoá âm: chia), theo hạt giống oseed
    oseed: int = 0
    strict_shift: bool = False   # Review 3: luật cặp cùng điểm giao chặt (state.LoadState.strict_shift)


class Packer:
    def __init__(self, problem: Problem, cfg: PackConfig = PackConfig(), deadline=None):
        self.deadline = current(deadline)
        check(self.deadline)
        self.problem = problem
        self.cfg = cfg
        self.review3 = bool(problem.review3)
        if self.review3:   # không vùng: mỗi nhóm điểm giao một "vùng" phủ cả thùng, sâu nhất (giao sau cùng) trước
            seqs = sorted(set(problem.stop_sequences()) | {p.stop_index for p in problem.packages}, reverse=True)
            self.zones: List[Zone] = [Zone(s, 0.0, round(problem.vehicle.inner_l, 4), 0.0) for s in seqs]
        else:
            self.zones = compute_zones(problem)
        self.zone_of_stop: Dict[int, Zone] = {z.stop_index: z for z in self.zones}
        # kiện ghim (U7): đã nằm trong thùng từ đầu; thấp trước để kiện đỡ luôn đứng trước kiện nó đỡ
        pinned = sorted(problem.pinned, key=lambda p: (p.z, p.x, p.y))
        self.state = LoadState.from_placements(problem, pinned, deadline=self.deadline) if pinned else LoadState(problem, deadline=self.deadline)
        self.pinned = {int(i) for i in self.state.pkg_of[: self.state.n]}
        self.state.strict_shift = bool(cfg.strict_shift and self.review3)
        v = problem.vehicle
        # vùng Y được đặt: khung cửa, hoặc cả bề rộng thùng (Review 3; hay thí nghiệm P18 — state.OUTSIDE_DOOR_FRAME)
        self.dy0, self.dy1 = (0.0, v.inner_w) if self.state.full_width else (v.door_y_min, v.door_y_max)
        self.zone_i = 0
        self._rank = self._ranks(cfg)
        # lượt 0 = chỉ kiện must_load (khi bật bộ dựng biết H13), lượt 1 = phần còn lại / mọi kiện
        self.phase = 0 if (H13_TWO_PASS and problem.v2_rules and any(
            p.must_load for i, p in enumerate(problem.packages) if i not in self.pinned)) else 1
        self.two_pass = self.phase == 0 or bool(pinned)   # → result.finish đánh lại step_sequence theo thứ tự bốc (load_order)
        self.queue: deque = deque()
        self.buffer: List[int] = []
        self.unplaced: List[int] = []
        self.rehandling = 0 if self.review3 else sum(1 for p in pinned if not self._inside_zone(p))
        self.candidates: List[Candidate] = []
        self.cand_oz: List[bool] = []  # ứng viên nằm ngoài vùng (Review 3: luôn False)
        if self.review3:   # điểm khởi đầu: góc sâu
            self.state.eps.add((0.0, round(self.dy0, 4), 0.0))
        else:
            for z in self.zones:  # điểm khởi đầu mỗi vùng: góc sâu, giữa vùng
                self.state.eps.add((round(z.x0, 4), round(self.dy0, 4), 0.0))
                self.state.eps.add((round((z.x0 + z.x1) / 2, 4), round(self.dy0, 4), 0.0))
        self._load_zone()
        self.refresh()

    def _inside_zone(self, p) -> bool:
        st = next(q.stop_index for q in self.problem.packages if q.id == p.package_id)
        z = self.zone_of_stop[st]
        return z.x0 - EPS <= p.x and p.x + p.packed_l <= z.x1 + EPS

    # ---------------------------------------------------------------- hàng chờ
    def _ranks(self, cfg: PackConfig):
        """Khoá sắp theo kiện (sắp giảm dần). None = thể tích rồi khối lượng (thứ tự cũ, đường cũ không nhiễu).
        Review 3, thứ tự "nen": dict kiện → khoá, tính theo từng nhóm điểm giao (`base_layer_ranks`)."""
        order = resolve_order(self.problem, cfg.order)
        if order == "vol" and cfg.onoise <= 0:
            return None
        pk = self.problem.packages
        if order == REVIEW3_DEFAULT_ORDER:
            out: Dict[int, tuple] = {}
            for s in sorted({p.stop_index for p in pk}):
                idx = [i for i, p in enumerate(pk) if p.stop_index == s]
                out.update(base_layer_ranks(self.problem, idx, cfg.onoise, cfg.oseed + 7919 * int(s)))
            return out
        f = ORDERS[order]
        keys = np.array([float(f(p)) for p in pk])
        if cfg.onoise > 0:
            e = np.exp(cfg.onoise * np.random.default_rng(cfg.oseed).standard_normal(len(pk)))
            keys = np.where(keys >= 0, keys * e, keys / e)
        return [(float(k), p.volume, p.weight) for k, p in zip(keys, pk)]

    def _load_zone(self) -> None:
        if self.phase == 0 and self.zone_i >= len(self.zones):   # hết lượt kiện bắt buộc → lượt phần còn lại
            self.phase, self.zone_i = 1, 0
        while self.zone_i < len(self.zones):
            s = self.zones[self.zone_i].stop_index
            idx = [i for i, p in enumerate(self.problem.packages) if p.stop_index == s and i not in self.pinned]
            if self.phase == 0:
                idx = [i for i in idx if self.problem.packages[i].must_load]
            elif self.problem.v2_rules and H13_TWO_PASS:
                idx = [i for i in idx if not self.problem.packages[i].must_load]
            idx = self._sort_idx(idx)
            if idx:
                self.queue = deque(idx)
                return
            self.zone_i += 1
            if self.phase == 0 and self.zone_i >= len(self.zones):
                self.phase, self.zone_i = 1, 0
        self.queue = deque()

    def _sort_idx(self, idx: List[int]) -> List[int]:
        """Sắp kiện trong một nhóm điểm giao theo thứ tự của cấu hình (cấp 2–3)."""
        idx = list(idx)
        if self._rank is None:
            idx.sort(key=lambda i: (self.problem.packages[i].volume, self.problem.packages[i].weight), reverse=True)
        else:
            idx.sort(key=lambda i: self._rank[i], reverse=True)
        if self.problem.v2_rules:
            # H13 (như backend solve_in_process): kiện must_load xét trước, giữ thứ tự còn lại
            idx.sort(key=lambda i: not self.problem.packages[i].must_load)
        return idx

    def _fill_buffer(self) -> None:
        while len(self.buffer) < self.cfg.buffer_k and self.queue:
            self.buffer.append(self.queue.popleft())

    @property
    def zone(self) -> Optional[Zone]:
        return self.zones[self.zone_i] if self.zone_i < len(self.zones) else None

    @property
    def done(self) -> bool:
        return self.zone is None

    # ---------------------------------------------------------------- ứng viên
    def _points(self, xlo: float, xhi: float) -> np.ndarray:
        pts = [p for p in self.state.eps if xlo - EPS <= p[0] < xhi - EPS]
        return np.array(pts, dtype=np.float64).reshape(-1, 3)

    def _cands_for(self, slot: int, pkg_idx: int, xlo: float, xhi: float, base: np.ndarray) -> List[Candidate]:
        pkg = self.problem.packages[pkg_idx]
        out: List[Candidate] = []
        # điểm sát vách trái (→ thêm biến thể sát vách phải) / sát đầu vùng phía sâu (→ thêm biến thể sát đầu vùng phía
        # cửa). Vector hoá (28/11/2026); unique_rows (= np.unique axis 0) sắp lại nên thứ tự thêm không ảnh hưởng — cùng
        # các điểm, cùng thứ tự như vòng cũ.
        on_y = np.abs(base[:, 1] - self.dy0) <= EPS if base.size else None
        # Review 3: phạm vi là cả thùng → không thêm biến thể "sát đầu vùng phía cửa" (sẽ là sát cửa sau)
        on_x = (np.abs(base[:, 0] - xlo) <= EPS if not self.review3 else np.zeros(len(base), bool)) if base.size else None
        has_extra = base.size and (on_y.any() or on_x.any())
        for rot in scan(pkg.rotations(), self.deadline):
            l, w, h = pkg.dims(rot)
            if has_extra:
                ey = base[on_y]
                ey[:, 1] = self.dy1 - w
                ex = base[on_x]
                ex[:, 0] = xhi - l
                pts = unique_rows(np.vstack([base, ey, ex]))
            else:
                pts = base
            if len(self.state.obs) and pts.size:
                pts = self._obstacle_hints(pts, l, w, h)
            cs = self.state.feasible_positions(pkg, rot, xlo, xhi, pts, limit=self.cfg.per_rot)
            cs.sort(key=lambda c: (c.z, c.x, c.y))
            for c in cs[: self.cfg.per_rot]:
                c.slot, c.pkg_idx = slot, pkg_idx
                out.append(c)
        return out

    def _obstacle_hints(self, pts: np.ndarray, l: float, w: float, h: float) -> np.ndarray:
        """Bài có vật cản: với điểm mà kiện l×w×h đặt vào sẽ chồng lên vật cản hay bị vật cản chắn đường ra (cùng dải Y, Z,
        vật cản chưa nằm hẳn phía sau), thêm bốn điểm đẩy kiện sát vật cản — trước / sau theo X, hai bên theo Y — như gợi ý
        điểm của LoadBalanceSearch. Chỉ là gợi ý: `feasible_positions` vẫn kiểm mọi luật. Bài không vật cản không qua đây."""
        ob = self.state.obs
        X, Y, Z = pts[:, 0:1], pts[:, 1:2], pts[:, 2:3]
        ox, oy, oz, ol, ow, oh = (ob[:, k][None, :] for k in range(6))
        near = ((np.minimum(Y + w, oy + ow) - np.maximum(Y, oy) > EPS)
                & (np.minimum(Z + h, oz + oh) - np.maximum(Z, oz) > EPS) & (X < ox + ol - EPS))
        r, k = np.nonzero(near)
        if r.size == 0:
            return pts
        base, o = pts[r], ob[k]
        out = [pts]
        for col, val in ((0, o[:, 0] - l), (0, o[:, 0] + o[:, 3]), (1, o[:, 1] - w), (1, o[:, 1] + o[:, 4])):
            a = base.copy()
            a[:, col] = np.round(val, 4)
            out.append(a)
        return unique_rows(np.vstack(out))

    def refresh(self) -> None:
        """Tính danh sách ứng viên cho trạng thái hiện tại; bỏ kiện không đặt được, sang vùng kế khi hết kiện."""
        while not self.done:
            check(self.deadline)
            self._fill_buffer()
            if not self.buffer:
                self.zone_i += 1
                self._load_zone()
                continue
            z = self.zone
            base = self._points(z.x0, z.x1)
            cands: List[Candidate] = []
            oz: List[bool] = []
            stuck = []
            for slot, pi in scan(enumerate(self.buffer), self.deadline):
                cs = self._cands_for(slot, pi, z.x0, z.x1, base)
                if not cs and self.review3:   # phạm vi đã là cả thùng
                    stuck.append(pi)
                    continue
                if not cs:
                    # thử cả thùng (ngoài vùng) — bản gốc cũng làm vậy và tính là dỡ-xếp lại
                    allpts = self._points(0.0, self.problem.vehicle.inner_l)
                    cs = self._cands_for(slot, pi, 0.0, self.problem.vehicle.inner_l, allpts)
                    if cs:
                        oz.extend([True] * len(cs))
                        cands.extend(cs)
                    else:
                        stuck.append(pi)
                    continue
                oz.extend([False] * len(cs))
                cands.extend(cs)
            if stuck:
                for pi in stuck:
                    self.buffer.remove(pi)
                    self.unplaced.append(pi)
                if not cands:
                    continue
                # chỉ số slot đã đổi sau khi bỏ kiện — tính lại cho chắc
                continue
            if cands:
                order = sorted(range(len(cands)), key=lambda i: (oz[i], cands[i].z, cands[i].x, cands[i].y))
                order = order[: self.cfg.max_candidates]
                self.candidates = [cands[i] for i in order]
                self.cand_oz = [oz[i] for i in order]
                return
        self.candidates, self.cand_oz = [], []

    # ---------------------------------------------------------------- đặt
    def apply(self, k: int) -> Tuple[Candidate, bool]:
        check(self.deadline)
        c = self.candidates[k]
        out_zone = self.cand_oz[k]
        self.state.place(c.pkg_idx, c)
        self.buffer.remove(c.pkg_idx)
        if out_zone:
            self.rehandling += 1
        self.refresh()
        check(self.deadline)
        return c, out_zone
