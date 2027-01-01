# Chép từ LoadMaster_AI/lmai/r3_compact.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Review 3 bước 4.4 (KE-HOACH-CODE-LAI-REVIEW3 mục 10): **dồn nén** rồi **xếp nốt** một phương án đã dựng xong.

Nhận một phương án bất kỳ (danh sách `Placement` + `Problem`, luật Review 3) — kết quả EP-DBLF của gói Basic hay của bộ dựng
`lmai` — nên backend gọi được cho mọi gói. Lối vào công khai: `r3_plan.improve_plan(problem, placements, …)`.

- `compact`: mỗi vòng, mọi kiện **không đỡ kiện nào** (không kiện nào tựa lên mặt trên) được đẩy về vách trước (−X), xuống
  dưới (−Z), sang vách bên gần hơn (Y) tới khi chạm kiện / vật cản / vách; lặp các trục tới khi không dịch thêm. Chỗ mới
  phải qua đúng bộ kiểm từng chỗ của bộ dựng (`LoadState.feasible_positions`: nằm trong thùng, không chồng lấn, đỡ đáy
  ≥ 70 % + tâm trong vùng đỡ, tải chồng, LIFO từng cặp kể cả luật cặp cùng điểm giao Review 3). Kiện đang đỡ kiện khác không
  dịch (dịch nó làm hỏng chỗ tựa của kiện trên). Lặp vòng tới khi không kiện nào dịch, hết `max_rounds` hay hết giờ. Cuối
  mỗi vòng kiểm cả phương án (`final_checks` gồm mô phỏng dỡ + `placement_violations`); hỏng thì bỏ vòng đó và dừng.
- `fill`: dựng lại trạng thái của phương án rồi thử từng kiện chưa xếp (thể tích giảm dần) ở mọi hướng cho phép trên tập
  điểm đặt (`_points`: extreme points của trạng thái + góc dựng từ mép kiện trong dải chiều dài liên quan, lọc trước theo
  diện tích đỡ, giới hạn `MAX_FILL_POINTS`), chọn chỗ hợp lệ
  sâu → thấp → trái nhất. Cuối cùng kiểm cả phương án; hỏng thì thêm lại từng kiện một, giữ kiện nào không làm hỏng.
- `improve`: so các bản (vào; dồn nén; xếp nốt; dồn nén rồi xếp nốt — theo công tắc) bằng `r3_plan.compare_key`, hoà thì
  giữ bản ít đổi hơn. Không bao giờ tệ hơn bản vào theo khoá đó; bản vào không hợp lệ thì trả nguyên.

Công tắc: `LMAI_DON_NEN` (dồn nén), `LMAI_XEP_NOT` (xếp nốt); không đặt thì `COMPACT_DEFAULT` / `FILL_DEFAULT` — cả hai
bật từ 17/12/2026 (đo ghép cặp trên 1.440 bài rb-r3-dev, PROGRESS.md mục bước 4.3–4.4). Chỉ dùng dưới `Problem.review3`.
"""
from __future__ import annotations

import os
import time
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Sequence, Tuple

import numpy as np

from .deadline import BudgetExpired, check, current
from .load_order import loading_order
from .problem import Placement, Problem
from .state import EPS, LoadState
from .validate import final_checks, placement_violations

COMPACT_ENV = "LMAI_DON_NEN"
FILL_ENV = "LMAI_XEP_NOT"
COMPACT_DEFAULT = True   # dồn nén + xếp nốt hơn chỉ xếp nốt: KTC 95 % trên 0 (EP-DBLF và H4)
FILL_DEFAULT = True      # xếp nốt hơn mốc: KTC 95 % trên 0 ở cả hai nửa rb-r3-dev (EP-DBLF và H4)
MAX_ROUNDS = 4            # số vòng dồn nén tối đa
MAX_SLIDE_PASSES = 3      # mỗi kiện: lặp (X, Z, Y) tối đa từng ấy lần
MAX_RETRIES = 6           # vòng dồn nén gặp kiện không đặt lại được: khoá kiện vừa dịch trước nó rồi làm lại vòng
MAX_FILL_POINTS = 60000   # trần số điểm đặt thử cho một (kiện, hướng) khi xếp nốt
IMPROVE_JOB_SEC = 10.0    # trần thời gian của bước 4.4 cho cả một job (`r3_plan.solve`: mọi lượt dựng, tốt nhất trước)
JOB_SEC_ENV = "LMAI_DON_GIAY"   # ghi đè trần trên (giây) — để đo tất định trên rb-r3-dev, không đổi hành vi mặc định


def _on(env: str, default: bool) -> bool:
    v = os.environ.get(env)
    return default if v is None or v.strip() == "" else v.strip() not in ("0", "false", "False")


def job_sec() -> float:
    """Trần thời gian của bước 4.4 cho một job: `LMAI_DON_GIAY` nếu đặt, không thì IMPROVE_JOB_SEC."""
    v = os.environ.get(JOB_SEC_ENV)
    return float(v) if v is not None and v.strip() else IMPROVE_JOB_SEC


def switches() -> Tuple[bool, bool]:
    """(dồn nén, xếp nốt) theo công tắc."""
    return _on(COMPACT_ENV, COMPACT_DEFAULT), _on(FILL_ENV, FILL_DEFAULT)


@dataclass
class Improved:
    placements: List[Placement]
    stats: Dict = field(default_factory=dict)


def _expired(deadline: Optional[float]) -> bool:
    return deadline is not None and time.monotonic() >= deadline


def is_valid(problem: Problem, pls: Sequence[Placement]) -> bool:
    """Bộ kiểm luật cứng của `lmai` (như `r3_eval.judge`): không vi phạm từng chỗ, `final_checks` hợp lệ (mô phỏng dỡ)."""
    pls = list(pls)
    return bool(pls) and not placement_violations(problem, pls) and final_checks(problem, pls).valid


def stop_order(problem: Problem, pls: Sequence[Placement]) -> List[Placement]:
    """Thứ tự bốc Review 3: kiện đỡ trước kiện nằm trên, điểm giao sau trước (cấp 1), rồi sâu → thấp → trái."""
    return loading_order(list(pls), {p.id: p.stop_index for p in problem.packages})


def _key(problem: Problem, pls: Sequence[Placement]) -> tuple:
    from .r3_plan import compare_key, view_of
    return compare_key(view_of(problem, pls, True))


# ------------------------------------------------------------------------------------------------ dồn nén
def _boxes(pls: Sequence[Placement]) -> np.ndarray:
    return np.array([(p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h) for p in pls], float).reshape(-1, 6)


def _free_mask(B: np.ndarray) -> np.ndarray:
    """Kiện không có kiện nào tựa lên mặt trên."""
    n = len(B)
    top = B[:, 2] + B[:, 5]
    ox = np.minimum(B[:, None, 0] + B[:, None, 3], B[None, :, 0] + B[None, :, 3]) - np.maximum(B[:, None, 0], B[None, :, 0])
    oy = np.minimum(B[:, None, 1] + B[:, None, 4], B[None, :, 1] + B[None, :, 4]) - np.maximum(B[:, None, 1], B[None, :, 1])
    rest = (np.abs(top[:, None] - B[None, :, 2]) <= EPS) & (ox > EPS) & (oy > EPS)    # i đỡ j
    rest[np.arange(n), np.arange(n)] = False
    return ~rest.any(axis=1)


def _slides(p: np.ndarray, others: np.ndarray, W: float) -> List[Tuple[float, float, float]]:
    """Các điểm (x, y, z) gặp khi đẩy hộp p = (x, y, z, l, w, h) lần lượt theo −X, −Z, Y về vách bên gần hơn (hoà: y = 0)
    tới khi chạm `others` (k × 6) hay vách; lặp tối đa MAX_SLIDE_PASSES lần. Thêm một chuỗi bắt đầu bằng −Z."""
    x0, y0, z0, l, w, h = (float(t) for t in p)
    bx, by, bz, bl, bw, bh = (others[:, k] for k in range(6))

    def ov(a0, a1, b0, b1):
        return np.minimum(a1, b1) - np.maximum(a0, b0) > EPS

    def sx(x, y, z):
        m = ov(y, y + w, by, by + bw) & ov(z, z + h, bz, bz + bh) & (bx + bl <= x + EPS)
        return max([0.0] + (bx + bl)[m].tolist())

    def sz(x, y, z):
        m = ov(x, x + l, bx, bx + bl) & ov(y, y + w, by, by + bw) & (bz + bh <= z + EPS)
        return max([0.0] + (bz + bh)[m].tolist())

    def sy(x, y, z):
        lo = ov(x, x + l, bx, bx + bl) & ov(z, z + h, bz, bz + bh)
        down = max([0.0] + (by + bw)[lo & (by + bw <= y + EPS)].tolist())
        up = min([W] + by[lo & (by >= y + w - EPS)].tolist()) - w
        if y - 0.0 <= W - (y + w) + EPS:      # vách y = 0 gần hơn (hoà → y = 0); bị chặn thì đứng yên
            return min(down, y)
        return max(up, y)

    out = []
    for first in ("x", "z"):
        x, y, z = x0, y0, z0
        for _ in range(MAX_SLIDE_PASSES):
            before = (x, y, z)
            seq = ("x", "z", "y") if first == "x" else ("z", "x", "y")
            for ax in seq:
                if ax == "x":
                    x = sx(x, y, z)
                elif ax == "z":
                    z = sz(x, y, z)
                else:
                    y = sy(x, y, z)
                out.append((x, y, z))
            if (x, y, z) == before:
                break
    return out


def _place_fixed(st: LoadState, idx: Dict[str, int], p: Placement) -> bool:
    pkg = st.problem.packages[idx[p.package_id]]
    c = st.feasible_positions(pkg, int(p.rotation_type), 0.0, st.veh.inner_l, np.array([[p.x, p.y, p.z]], float))
    if not c:
        return False
    st.place(idx[p.package_id], c[0])
    return True


def _round(problem: Problem, pls: List[Placement], frozen: set, deadline) -> Tuple[Optional[List[Placement]], int, Optional[str]]:
    """Một vòng dồn nén. Trả (phương án mới theo thứ tự đặt, số kiện đã dịch, mã kiện gây xung đột hoặc None)."""
    v = problem.vehicle
    idx = {p.id: i for i, p in enumerate(problem.packages)}
    B = _boxes(pls)
    free = _free_mask(B)
    obs = np.array([(o.x, o.y, o.z, o.l, o.w, o.h) for o in (v.obstacles or [])], float).reshape(-1, 6)
    st = LoadState(problem)
    for i, p in enumerate(pls):                     # kiện đang đỡ kiện khác: giữ nguyên (theo thứ tự bốc: đỡ trước)
        if not free[i] and not _place_fixed(st, idx, p):
            return None, 0, p.package_id
    cur = B.copy()
    moved = 0
    last_moved: Optional[str] = None
    for i, p in enumerate(pls):
        if not free[i]:
            continue
        if _expired(deadline):
            return None, 0, None
        pkg = problem.packages[idx[p.package_id]]
        rot = int(p.rotation_type)
        here = (float(p.x), float(p.y), float(p.z))
        pts = [here]
        if p.package_id not in frozen:
            others = np.vstack([np.delete(cur, i, axis=0), obs]) if len(obs) else np.delete(cur, i, axis=0)
            pts += _slides(cur[i], others, v.inner_w)
        pts = list(dict.fromkeys((round(a, 4), round(b, 4), round(c, 4)) for a, b, c in pts))
        good = st.feasible_positions(pkg, rot, 0.0, v.inner_l, np.array(pts, float))
        if not good:
            return None, 0, last_moved or p.package_id

        def side_gap(c):
            return min(c.y, v.inner_w - (c.y + c.w))
        best = min(good, key=lambda c: (round(c.x, 4), round(c.z, 4), round(side_gap(c), 4)))
        cur_key = (round(here[0], 4), round(here[2], 4), round(min(here[1], v.inner_w - (here[1] + p.packed_w)), 4))
        stay = next((c for c in good if abs(c.x - here[0]) <= 1e-6 and abs(c.y - here[1]) <= 1e-6
                     and abs(c.z - here[2]) <= 1e-6), None)
        if stay is not None and (round(best.x, 4), round(best.z, 4), round(side_gap(best), 4)) >= cur_key:
            best = stay
        else:
            moved += 1
            last_moved = p.package_id
        st.place(idx[p.package_id], best)
        cur[i] = (best.x, best.y, best.z, best.l, best.w, best.h)
    return st.placements(), moved, None


def compact(problem: Problem, pls: Sequence[Placement], deadline: Optional[float] = None,
            max_rounds: int = MAX_ROUNDS) -> Tuple[List[Placement], int]:
    """Dồn nén (xem đầu file). Trả (phương án theo thứ tự bốc `stop_order`, tổng số lần dịch kiện). Không dịch được gì
    thì trả nguyên danh sách vào."""
    cur = stop_order(problem, pls)
    total = 0
    for _ in range(max_rounds):
        frozen: set = set()
        new = None
        for _ in range(MAX_RETRIES + 1):
            if _expired(deadline):
                break
            new, moved, bad = _round(problem, cur, frozen, deadline)
            if new is not None or bad is None or bad in frozen:
                break
            frozen.add(bad)
            new = None
        if new is None or moved == 0:
            break
        new = stop_order(problem, new)
        if not is_valid(problem, new):
            break
        cur, total = new, total + moved
    return (cur if total else list(pls)), total


# ------------------------------------------------------------------------------------------------ xếp nốt
def _points(st: LoadState, l: float, w: float, h: float, rho: float) -> np.ndarray:
    """Điểm đặt thử cho hộp l × w × h: extreme points của trạng thái + góc (x, y) ở từng mặt z ∈ {0} ∪ {mặt trên các kiện}
    (cùng ý với `r3_diag._corners`, rẻ hơn): ở mặt z, góc dựng từ mép các kiện đỡ (mặt trên đúng z) và mép các kiện cắt dải
    cao [z, z + h] (vách bên của chỗ đặt), cộng vách. Lọc rẻ trước khi gọi `feasible_positions`: ở mặt z > 0 tổng diện
    tích đáy nằm trên các kiện đỡ phải ≥ ρ·l·w (kiện cùng mặt z không chồng nhau theo XY nên tổng = hợp; vật cản chịu tải
    tính như kiện đỡ); không chồng lấn và mặt trên không chạm đáy kiện cũ (như `r3_diag._free`, chỉ với các kiện trong dải).
    Giữ tối đa MAX_FILL_POINTS điểm sâu → thấp nhất."""
    v = st.veh
    L, W = v.inner_l, v.inner_w
    ztop = min(v.inner_h, v.door_h)
    b = st.box[: st.n]
    n = st.n
    room = np.minimum(st.limit[:n], st.max_top_load[:n]) - st.received[:n]
    bear = st.stackable[:n] & ~st.chain_fragile[:n] & (room > EPS)         # còn nhận thêm tải (như r3_diag.bearing_of)
    sup = np.vstack([b[bear], st.obs[st.obs_bear]]) if len(st.obs) else b[bear]
    stops = sup[:, 2] + sup[:, 5]
    pts = [np.array(sorted(st.eps), float).reshape(-1, 3)] if st.eps else []
    for z in np.unique(np.round(np.concatenate([[0.0], stops]), 4)):
        if z + h > ztop + EPS:
            continue
        band = b[(b[:, 2] < z + h + EPS) & (b[:, 2] + b[:, 5] > z + EPS)]     # cắt dải cao (gồm kiện chạm mặt trên)
        xs = [[0.0, L - l], band[:, 0] + band[:, 3], band[:, 0] - l]
        ys = [[0.0, W - w], band[:, 1] + band[:, 4], band[:, 1] - w]
        if z > EPS:
            S = sup[np.abs(stops - z) <= EPS]
            if not len(S):
                continue
            xs += [S[:, 0], S[:, 0] + S[:, 3] - l]
            ys += [S[:, 1], S[:, 1] + S[:, 4] - w]
        xs = np.unique(np.concatenate(xs))
        ys = np.unique(np.concatenate(ys))
        if z > EPS:     # chỗ đặt phải đè lên khung bao của các kiện đỡ
            xs = xs[(xs > S[:, 0].min() - l + EPS) & (xs < (S[:, 0] + S[:, 3]).max() - EPS)]
            ys = ys[(ys > S[:, 1].min() - w + EPS) & (ys < (S[:, 1] + S[:, 4]).max() - EPS)]
        xs = xs[(xs >= -EPS) & (xs + l <= L + EPS)]
        ys = ys[(ys >= -EPS) & (ys + w <= W + EPS)]
        if not len(xs) or not len(ys):
            continue
        X, Y = np.meshgrid(xs, ys, indexing="ij")
        X, Y = X.ravel(), Y.ravel()
        keep = np.ones(len(X), bool)
        if z > EPS:
            ox = np.clip(np.minimum(X[:, None] + l, S[None, :, 0] + S[None, :, 3]) - np.maximum(X[:, None], S[None, :, 0]), 0, None)
            oy = np.clip(np.minimum(Y[:, None] + w, S[None, :, 1] + S[None, :, 4]) - np.maximum(Y[:, None], S[None, :, 1]), 0, None)
            keep = (ox * oy).sum(1) >= rho * l * w - 1e-6
            X, Y = X[keep], Y[keep]
        if len(band) and len(X):
            bx, by, bz, bl, bw, bh = (band[:, k][None, :] for k in range(6))
            Xc, Yc = X[:, None], Y[:, None]
            sep = ((Xc + l <= bx + EPS) | (bx + bl <= Xc + EPS) | (Yc + w <= by + EPS) | (by + bw <= Yc + EPS)
                   | (z + h <= bz + EPS) | (bz + bh <= z + EPS))
            ovx = np.minimum(Xc + l, bx + bl) - np.maximum(Xc, bx)
            ovy = np.minimum(Yc + w, by + bw) - np.maximum(Yc, by)
            under = (np.abs(bz - (z + h)) <= EPS) & (ovx > EPS) & (ovy > EPS)
            ok = (sep & ~under).all(axis=1)
            X, Y = X[ok], Y[ok]
        if len(X):
            pts.append(np.stack([X, Y, np.full(len(X), float(z))], axis=1))
    if not pts:
        return np.zeros((0, 3))
    P = np.unique(np.round(np.vstack(pts), 4), axis=0)
    if len(P) > MAX_FILL_POINTS:
        P = P[np.lexsort((P[:, 1], P[:, 2], P[:, 0]))[:MAX_FILL_POINTS]]
    return P


def _signature(pkg, rho: float) -> tuple:
    """Hai kiện cùng chữ ký có cùng tập chỗ đặt hợp lệ trên cùng trạng thái (kích thước theo hướng, điểm giao, khối lượng,
    luật tải / đỡ của chính nó)."""
    return (tuple(pkg.dims(r) for r in pkg.rotations()), pkg.stop_index, pkg.weight, rho, pkg.stackable,
            pkg.max_top_load_kg, pkg.r3_stack_limit, pkg.r3_fragile)


def _best_spot(st: LoadState, pkg, rho: float, cache: Dict[tuple, np.ndarray], deadline: Optional[float]):
    """(chỗ đặt sâu → thấp → trái nhất của `pkg`, đã hết giờ chưa). Hết giờ giữa chừng thì trả chỗ tốt nhất đã tìm được: vẫn
    là chỗ đặt hợp lệ, chỉ chưa so hết các hướng. Một kiện trên thùng gần đầy có thể tốn vài giây nên phải hỏi giờ ở trong."""
    v, best, outer = st.veh, None, st.deadline
    st.deadline = current(deadline)       # `feasible_positions` tự hỏi mốc này
    try:
        for rot in pkg.rotations():
            l, w, h = pkg.dims(rot)
            if w > v.door_w + EPS or h > v.door_h + EPS or l > v.inner_l + EPS or w > v.inner_w + EPS:
                continue
            check(deadline)
            ck = (st.n, l, w, h, rho)        # điểm chỉ phụ thuộc trạng thái + kích thước: dùng lại cho kiện cùng cỡ
            P = cache.get(ck)
            if P is None:
                P = cache[ck] = _points(st, l, w, h, rho)
            if not len(P):
                continue
            for c in st.feasible_positions(pkg, rot, 0.0, v.inner_l, P):
                key = (round(c.x, 4), round(c.z, 4), round(c.y, 4), rot)
                if best is None or key < best[0]:
                    best = (key, c)
    except BudgetExpired:
        return best, True
    finally:
        st.deadline = outer
    return best, False


def _try_fill(problem: Problem, base: List[Placement], todo: Sequence[int], deadline) -> Tuple[List[Placement], List[int]]:
    st = LoadState.from_placements(problem, base)
    v = problem.vehicle
    added = []
    failed: set = set()        # chữ ký kiện vừa không đặt được (xoá khi đặt thêm một kiện)
    cache: Dict[tuple, np.ndarray] = {}
    for k in todo:
        if _expired(deadline):
            break
        pkg = problem.packages[k]
        rho = pkg.support_ratio(problem.v2_rules)
        sig = _signature(pkg, rho)
        if sig in failed or st.total_weight + pkg.weight > v.max_payload_kg + EPS:
            continue
        best, ended = _best_spot(st, pkg, rho, cache, deadline)
        if best is not None:
            st.place(k, best[1])
            added.append(k)
            failed.clear()
            cache.clear()
        else:
            failed.add(sig)
        if ended:
            break
    return stop_order(problem, st.placements()), added


def fill(problem: Problem, pls: Sequence[Placement], deadline: Optional[float] = None) -> Tuple[List[Placement], int]:
    """Xếp nốt (xem đầu file). Trả (phương án, số kiện thêm được); không thêm được thì trả nguyên danh sách vào."""
    base = stop_order(problem, pls)
    placed = {p.package_id for p in base}
    todo = [i for i, p in enumerate(problem.packages) if p.id not in placed]
    todo.sort(key=lambda i: (-problem.packages[i].volume, problem.packages[i].id))
    if not todo or _expired(deadline):
        return list(pls), 0
    new, added = _try_fill(problem, base, todo, deadline)
    if not added:
        return list(pls), 0
    if is_valid(problem, new):
        return new, len(added)
    # mô phỏng dỡ cả phương án hỏng: thêm lại từng kiện một, giữ kiện không làm hỏng
    cur, kept = base, 0
    for k in added:
        if _expired(deadline):
            break
        cand, got = _try_fill(problem, cur, [k], deadline)
        if got and is_valid(problem, cand):
            cur, kept = cand, kept + 1
    return (cur, kept) if kept else (list(pls), 0)


# ------------------------------------------------------------------------------------------------ cửa vào
_compact, _fill = compact, fill      # tên tham số của `improve` che tên hàm
def improve(problem: Problem, pls: Sequence[Placement], compact: bool = True, fill: bool = True,
            deadline: Optional[float] = None, max_rounds: int = MAX_ROUNDS) -> Improved:
    """Dồn nén và / hoặc xếp nốt `pls`, chọn bản tốt nhất theo `r3_plan.compare_key` (hoà → bản ít đổi hơn). `deadline`
    (time.monotonic()) dừng giữa chừng, giữ phần đã làm xong và hợp lệ."""
    t0 = time.perf_counter()
    stats = {"vao_hop_le": True, "don_nen": 0, "xep_not": 0, "chon": "vao", "giay": 0.0}
    if not getattr(problem, "review3", False):
        raise ValueError("r3_compact chỉ chạy dưới Review 3 (problem.review3)")
    pls_in = pls
    pls = list(pls)
    if not pls or not is_valid(problem, pls):
        stats["vao_hop_le"] = False
        stats["giay"] = round(time.perf_counter() - t0, 4)
        return Improved(pls_in, stats)
    options = [("vao", pls_in, 0, 0)]
    c_pls, moved = (_compact(problem, pls, deadline, max_rounds) if compact else (pls, 0))
    if moved:
        options.append(("don_nen", c_pls, moved, 0))
    if fill:
        f_pls, n = _fill(problem, pls, deadline)
        if n:
            options.append(("xep_not", f_pls, 0, n))
        if moved:
            cf, n2 = _fill(problem, c_pls, deadline)
            if n2:
                options.append(("don_nen+xep_not", cf, moved, n2))
    best = options[0]
    bk = _key(problem, best[1])
    for opt in options[1:]:
        k = _key(problem, opt[1])
        if k < bk:
            best, bk = opt, k
    stats.update(chon=best[0], don_nen=best[2], xep_not=best[3], giay=round(time.perf_counter() - t0, 4))
    return Improved(best[1], stats)
