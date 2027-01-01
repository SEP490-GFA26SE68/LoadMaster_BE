# Chép từ LoadMaster_AI/lmai/r3_core_model.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Chuyển `Problem` sang mảng số nguyên cho hạt nhân `r3_core_kernel`, và chuyển kết quả ngược về `Placement`.

Lưới: số nhỏ nhất trong 10, 100, 1.000, 10.000 phần mỗi cm mà mọi kích thước rơi đúng mắt lưới (dữ liệu thật dùng 0,1 cm).
Không lưới nào vừa thì dùng 0,0001 cm: đúng độ chính xác mà trọng tài dùng để so kích thước; lòng thùng, cửa làm tròn
xuống, vật cản làm tròn ra ngoài nên cách xếp không bao giờ rộng hơn luật.
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import List, Optional, Tuple

import numpy as np

from . import r3_core_kernel as K
from .problem import Placement, Problem
from .state import EPS

GRIDS = (10, 100, 1000, 10000)
SLACK = EPS - 1e-9          # sai số kg của trọng tài, trừ một phần tỷ để cộng khác thứ tự vẫn không vượt
MAX_BOXES = 4096            # kiện cộng vật cản; bài lớn hơn bị từ chối trước khi cấp bộ nhớ
MAX_LENGTH = 1 << 29        # ô lưới; toạ độ trong hạt nhân là số 32 bit, chừa chỗ cho phép cộng và phép trừ
BEAM_WIDTH = 40             # beam không bao giờ rộng hơn
BEAM_BYTES = 256 << 20      # và kho trạng thái của nó không bao giờ quá 256 MB


@dataclass
class Encoded:
    """Bài đã mã hoá, kèm thứ cần để dịch ngược."""
    P: K.Prob
    scale: int
    rot_type: np.ndarray                       # [kiện, hướng rút gọn] -> rotation_type 0..5
    dims: List[List[Tuple[float, float, float]]]   # kích thước ghi vào `Placement`
    misfit: List[int]                          # kiện không lọt cửa hoặc không vừa thùng theo hướng nào
    dead: bool = False                         # xe sai dữ liệu: không cách xếp nào hợp lệ


def _on_grid(values, scale):
    return all(abs(v * scale - round(v * scale)) < 1e-6 for v in values)


def _lengths(problem: Problem):
    """Mọi độ dài phải nằm trên lưới."""
    v = problem.vehicle
    out = [v.inner_l, v.inner_w, v.inner_h, v.door_h, v.door_w, (v.inner_w - v.door_w) / 2]
    for p in problem.packages:
        out += [p.l, p.w, p.h]
    for o in v.obstacles:
        out += [o.x, o.y, o.z, o.l, o.w, o.h]
    return out


def bad_load_limit(pkg) -> bool:
    """Tải đè khai NaN hoặc âm. Cả `min` ở `stack_cap` lẫn phép so của trọng tài đều bỏ qua NaN, thành ra không giới hạn.
    Không khai (None) và vô cực dương mới là không giới hạn."""
    return not all(a is None or a >= 0.0 for a in (pkg.max_top_load_kg, pkg.max_stack_weight_kg))


def bad_stop(pkg) -> bool:
    return pkg.stop_index is None or not 1 <= pkg.stop_index < math.inf


def not_a_box(ob) -> bool:
    """Vật cản có số không hữu hạn hoặc cạnh âm. Trọng tài bỏ qua trục có NaN nên vẫn nhận kiện xếp cạnh nó."""
    return not (all(map(math.isfinite, (ob.x, ob.y, ob.z, ob.l, ob.w, ob.h))) and min(ob.l, ob.w, ob.h) >= 0.0)


def stack_cap(pkg) -> float:
    """Tải tối đa kiện này chịu ở mặt trên: số nhỏ hơn trong hai số khai, dễ vỡ là 0."""
    limit = pkg.r3_stack_limit
    if pkg.max_top_load_kg is not None:
        limit = min(limit, pkg.max_top_load_kg)
    return float(limit)


def encode(problem: Problem) -> Encoded:
    """Hạt nhân đã dịch không kiểm biên mảng, nên bài quá cỡ phải dừng ở đây bằng `ValueError`."""
    v = problem.vehicle
    boxes = len(problem.packages) + len(v.obstacles)
    if boxes > MAX_BOXES:
        raise ValueError(f"lõi xếp nhận nhiều nhất {MAX_BOXES} kiện và vật cản, bài có {boxes}")
    # `not (…)` để NaN cũng dừng ở đây: hạt nhân so sánh bằng số thực, và so sánh với NaN luôn sai nên luật sẽ bị bỏ qua.
    if not (0.0 < v.max_payload_kg < math.inf) or not all(0.0 <= p.weight < math.inf for p in problem.packages):
        raise ValueError("tải trọng hoặc khối lượng kiện không phải số, vô cực hoặc âm")
    if any(map(bad_load_limit, problem.packages)) or any(map(bad_stop, problem.packages)):
        raise ValueError("tải đè của kiện không phải số hoặc âm, hoặc điểm giao không phải số từ 1 trở lên")
    if any(map(not_a_box, v.obstacles)):
        raise ValueError("vật cản không phải một hộp: có số không hữu hạn hoặc cạnh âm")
    lengths = _lengths(problem)
    if not all(abs(a) <= MAX_LENGTH / GRIDS[0] for a in lengths):          # NaN cũng dừng ở đây
        raise ValueError("có kích thước hoặc toạ độ không phải số, hoặc quá lớn")
    scale = next((s for s in GRIDS if _on_grid(lengths, s)), GRIDS[-1])
    if max(map(abs, lengths), default=0) * scale > MAX_LENGTH:
        raise ValueError("kích thước quá lớn so với độ mịn của lưới")

    def down(a):
        return int(math.floor(a * scale + 1e-6))

    def up(a):
        return int(math.ceil(a * scale - 1e-6))

    n = len(problem.packages)
    L, W = down(v.inner_l), down(v.inner_w)
    zt = min(down(v.inner_h), down(v.door_h))
    dy0, dy1 = max(0, up((v.inner_w - v.door_w) / 2)), min(W, down((v.inner_w + v.door_w) / 2))
    nrot = np.zeros(n, np.int64)
    dims = np.zeros((n, 6, 3), np.int64)
    need = np.zeros((n, 6), np.float64)
    inv = np.zeros((n, 6), np.float64)
    rot_type = np.zeros((n, 6), np.int64)
    weight = np.zeros(n)
    cap = np.zeros(n)
    nostack = np.zeros(n, np.int64)
    vol = np.zeros(n)
    true_dims: List[List[Tuple[float, float, float]]] = []
    misfit: List[int] = []
    seen = {}
    sig = np.zeros(n, np.int64)
    ranks = {s: k for k, s in enumerate(sorted({p.stop_index for p in problem.packages}))}
    stop = np.array([ranks[p.stop_index] for p in problem.packages], np.int64).reshape(n)
    for i, p in enumerate(problem.packages):
        kept, got = [], {}
        ratio = p.support_ratio(problem.v2_rules)
        for t in p.rotations():
            real = p.dims(t)
            d = tuple(int(round(a * scale)) for a in real)
            if d in got or min(d) <= 0 or d[0] > L or d[1] > dy1 - dy0 or d[2] > zt:
                continue
            r = len(kept)
            got[d] = r
            exact = all(abs(a * scale - b) < 1e-6 for a, b in zip(real, d))
            kept.append(tuple(real) if exact else tuple(b / scale for b in d))
            base = d[0] * d[1]
            # Tựa quá nửa đáy thì tâm đáy chắc chắn nằm trong vùng tựa: mọi đường thẳng qua tâm chia đáy làm hai nửa bằng nhau,
            # nên vùng tựa lớn hơn một nửa không thể nằm hẳn về một phía. Nhờ vậy không cần tính bao lồi.
            need[i, r] = max(math.ceil((ratio - 1e-9) * base - 1e-9), base // 2 + 1)
            inv[i, r] = 1.0 / (base + 2 * d[2] * (d[0] + d[1]))
            dims[i, r] = d
            rot_type[i, r] = t
        nrot[i] = len(kept)
        true_dims.append(kept)
        if not kept:
            misfit.append(i)
        weight[i] = p.weight
        cap[i] = min(stack_cap(p), K.NO_LIMIT) + SLACK
        nostack[i] = int(p.stackable is False or p.r3_fragile)
        vol[i] = p.volume / (v.inner_w ** 3 * 0.1)
        key = (stop[i], weight[i], cap[i], nostack[i], tuple(map(tuple, dims[i, :nrot[i]])))
        sig[i] = seen.setdefault(key, len(seen))
    size = np.zeros((n, 6, 3), np.float64)
    for i, kept in enumerate(true_dims):
        if kept:
            size[i, :len(kept)] = kept
    obs = np.zeros((len(v.obstacles), 6), np.int64)
    obs_nc = np.zeros(len(v.obstacles), np.int64)
    for i, o in enumerate(v.obstacles):
        obs[i] = (down(o.x), up(o.x + o.l), down(o.y), up(o.y + o.w), down(o.z), up(o.z + o.h))
        obs_nc[i] = int(not o.load_bearing)
    solid = np.array([(o.x, o.x + o.l, o.y, o.y + o.w, o.z, o.z + o.h) for o in v.obstacles], np.float64).reshape(-1, 6)
    ya = (float(v.inner_w) - float(v.door_w)) / 2.0
    sh = 0
    while 6 * max(L * W, L * zt, W * zt) >> (2 * sh) >= 1 << 31:     # sáu: `sides` cộng mỗi mặt hông hai lần, mặt đầu một lần
        sh += 1
    fits = [dims[i, :nrot[i]] for i in range(n) if nrot[i]]
    dmin = np.concatenate(fits).min(0).astype(np.int32) if fits else np.ones(3, np.int32)
    P = K.Prob(n=n, L=L, W=W, zt=zt, dy0=dy0, dy1=dy1, tz=int(math.floor(EPS * scale + 1e-9)), near=scale // 2, sh=sh,
               payload=float(v.max_payload_kg) + SLACK, vol_all=float(vol.sum()) or 1.0,
               nrot=nrot, dims=dims, dmin=dmin, need=need, inv=inv, weight=weight, cap=cap, nostack=nostack, stop=stop, vol=vol, sig=sig,
               obs=obs, obs_nc=obs_nc, scale=float(scale), size=size, solid=solid,
               end=float(v.inner_l), roof=float(v.inner_h), door=float(v.door_h), ya=ya, yb=ya + float(v.door_w))
    dead = v.door_w > v.inner_w + EPS or v.door_h > v.inner_h + EPS or dy1 <= dy0 or zt <= 0
    return Encoded(P, scale, rot_type, true_dims, misfit, dead)


def require_room(P: K.Prob, S: K.State) -> None:
    """Từ chối trạng thái cấp cho bài nhỏ hơn. Gọi trước mỗi lần vào hạt nhân với một trạng thái dùng lại."""
    boxes = P.n + len(P.obs)
    per_box = {"bid": 0, "brot": 0, "rec": 0, "cap": 0, "dl": 0, "tj": 0, "ta": 0, "sp": 1}
    columns = (boxes + K.PAD - 1) // K.PAD * K.PAD                         # lượt quét đọc tới hết vòng lệnh vector
    ok = S.B.shape[0] == 8 and S.B.shape[1] >= columns and all(len(getattr(S, a)) >= columns + more for a, more in per_box.items())
    ok = ok and all(len(getattr(S, a)) >= P.n for a in ("placed", "queue", "stuck"))
    ok = ok and len(S.sj) == len(S.sf) and len(S.order) > len(S.px) and len(S.cand) > K.PAD and len(S.halt) == 1
    ok = ok and len({len(getattr(S, a)) for a in ("px", "py", "pz", "pa", "ex", "ey", "ez", "pf", "free")}) == 1
    if not ok:
        raise ValueError(f"trạng thái dựng không đủ chỗ cho {P.n} kiện và {len(P.obs)} vật cản")


def new_state(P: K.Prob, points: Optional[int] = None, links: Optional[int] = None, log: Optional[int] = None) -> K.State:
    """Cấp sẵn bộ nhớ cho một trạng thái dựng. Ba số sau chỉ để test ép cho mảng nhanh đầy: bỏ trống thì cỡ theo số hộp."""
    boxes = P.n + len(P.obs)
    cap = (boxes // K.PAD + 2) * K.PAD
    pts = 16 * boxes + 256 if points is None else points
    links = 24 * boxes + 1024 if links is None else links
    log = 8 * pts if log is None else log
    i4, i8, f8 = np.int32, np.int64, np.float64
    return K.State(
        B=np.full((8, cap), -1, i4), bid=np.zeros(cap, i8), brot=np.zeros(cap, i8), rec=np.zeros(cap, f8), cap=np.zeros(cap, f8),
        sp=np.zeros(cap + 1, i8), sj=np.zeros(links, i8), sf=np.zeros(links, f8),
        px=np.zeros(pts, i4), py=np.zeros(pts, i4), pz=np.zeros(pts, i4), pa=np.zeros(pts, i4),
        ex=np.zeros(pts, i4), ey=np.zeros(pts, i4), ez=np.zeros(pts, i4),
        pf=np.zeros(pts, f8), order=np.zeros(pts + 1, i4), free=np.zeros(pts, i4), log=np.zeros(log, i4), cand=np.zeros(K.PAD + 1, i4),
        placed=np.zeros(P.n + 1, i8), cnt=np.zeros(16, i8), tot=np.zeros(4, f8),
        dl=np.zeros(cap, f8), tj=np.zeros(cap, i8), ta=np.zeros(cap, f8), queue=np.zeros(P.n + 1, i8), stuck=np.zeros(P.n + 1, i8),
        halt=np.zeros(1, i8))


def mixed(seed: int) -> int:
    """splitmix64: hai hạt giống kề nhau cho hai dãy khác hẳn nhau. Không bao giờ 0, vì xorshift đứng yên ở 0."""
    mask = (1 << 64) - 1
    z = (int(seed) + 0x9E3779B97F4A7C15) & mask
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & mask
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & mask
    return (z ^ (z >> 31)) or 1


def new_search(P: K.Prob, seed: int, scale: int = GRIDS[0]) -> K.Search:
    """Cấp sẵn bộ nhớ cho phần tìm kiếm của một bài. Mọi mảng dài theo số kiện `n` và số điểm giao, không theo số lượt dựng."""
    n = P.n
    i8, f8 = np.int64, np.float64
    base = np.lexsort((np.arange(n), -P.stop)).astype(i8)
    late = -P.stop[base]
    ns = int(P.stop.max()) + 1 if n else 0

    def gene():
        return K.Gene(order=base.copy(), rots=np.full(n, -1, i8), g=np.zeros(K.KNOBS, f8), buf=np.ones(1, i8))
    val = np.zeros(8, f8)
    val[K.CUR_COST] = val[K.BEST_COST] = K.INF
    val[K.TALL_STEP] = 0.01 * scale                     # r3_plan làm tròn khối lượng × độ cao tới 0,01 kg·cm
    return K.Search(
        rng=np.array([mixed(seed)], np.uint64),
        base=base, lo=np.searchsorted(late, late, "left").astype(i8), hi=np.searchsorted(late, late, "right").astype(i8),
        key=np.zeros(n, f8), mark=np.zeros(n, i8),
        cur=gene(), best=gene(), new=gene(),
        rows=np.zeros((K.SLOTS, n, 5), i8), count=np.zeros(K.SLOTS, i8),
        marks=np.zeros(K.SLOTS, np.uint64),
        keys=np.full((K.SLOTS, ns + 3), K.INF, f8), now=np.zeros(ns + 3, f8), near=np.zeros(ns, i8), far=np.zeros(ns, i8),
        num=np.zeros(16, i8), val=val)


def new_beam(P: K.Prob, S: K.State, width: int = BEAM_WIDTH) -> K.Beam:
    """Cấp kho cho beam search trên trạng thái `S`. Bề rộng bị kẹp theo bộ nhớ: bài càng to, beam càng hẹp."""
    parts = [getattr(S, a) for a in K.Store._fields]
    width = min(max(1, width), max(2, BEAM_BYTES // (2 * sum(a.nbytes for a in parts))))
    kept = K.Store(*(np.zeros((2 * width,) + a.shape, a.dtype) for a in parts))
    kept.B[:] = -1                                      # cột sau hộp cuối luôn là -1, như trong `State`
    i8, f8 = np.int64, np.float64
    return K.Beam(
        here=K.Store(*(a[None] for a in parts)), kept=kept,
        mark=np.zeros(max(P.n, 1), i8), turn=np.zeros(1, i8),
        top=np.zeros((width, 5), i8), score=np.zeros(width, f8), kid=np.zeros((width, 6), i8), value=np.zeros(width, f8))


def boxes_of(P: K.Prob, S: K.State) -> np.ndarray:
    """Các kiện trong trạng thái theo thứ tự đặt: cột kiện, hướng, x, y, z."""
    a, b = len(P.obs), int(S.cnt[K.NB])
    return np.stack([S.bid[a:b], S.brot[a:b], S.B[K.X1, a:b], S.B[K.Y1, a:b], S.B[K.Z1, a:b]], 1).astype(np.int64)


def placements_of(problem: Problem, enc: Encoded, rows: np.ndarray) -> List[Placement]:
    """Dịch các dòng (kiện, hướng, x, y, z) về `Placement`, giữ thứ tự đặt: kiện đỡ đứng trước kiện được đỡ."""
    rows = np.asarray(rows, np.int64)
    spots = np.empty((len(rows), 3))
    K.settle(enc.P, rows, spots)
    out = []
    for i, ((pk, r, *_), (x, y, z)) in enumerate(zip(rows.tolist(), spots.tolist())):
        out.append(Placement(problem.packages[pk].id, x, y, z, *enc.dims[pk][r],
                             rotation_type=int(enc.rot_type[pk, r]), step_sequence=i + 1))
    return out
