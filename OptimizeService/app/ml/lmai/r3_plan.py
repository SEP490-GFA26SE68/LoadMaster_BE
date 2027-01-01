# Chép từ LoadMaster_AI/lmai/r3_plan.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Review 3 giai đoạn 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 9): MỘT hàm so sánh phương án, chọn tối đa ba phương án trả ra,
bộ giữ phương án cho tìm kiếm, chỉ số của phương án, phân loại khi không xếp đủ.

Module thuần (thư viện chuẩn + các module thuần của lmai, không torch) để backend dùng lại qua bản chép `app/ml/lmai`.

Hai lớp dữ liệu:
- So sánh / chọn / giữ (`compare_key`, `better`, `argbest`, `select_plans`, `PlanPool`) nhận dữ liệu TRUNG TÍNH:
  `PlanView` = danh sách `Box(id, x, y, z, l, w, h, stop, weight)` (cm, kg; kích thước đã xoay) + hợp lệ hay không + tổng
  số kiện của chuyến + chiều dài thùng (+ thể tích thùng, vật cản chịu tải nếu có). `view_of(problem, placements, valid)`
  dựng từ `Problem` / `Placement` của lmai; backend viết bộ chuyển từ DTO của mình (hoặc dùng `Problem.from_request`).
- Chỉ số và phân loại (`plan_metrics`, `unfit_reasons`) cần đủ thuộc tính kiện (tải chồng, dễ vỡ, hướng xoay, vật cản)
  nên nhận `Problem` của lmai — backend đã có `Problem.from_request(request.model_dump(mode="json"), …)`; mọi phép tính
  dùng lại `validate.py` / `state.py` / `packer.py` / `generator.py`, không viết công thức thứ hai.

Quy ước: X = 0 ở vách trước, X = L ở cửa sau. Điểm giao có chỉ số nhỏ được giao TRƯỚC (dỡ trước, như `unload_check`).

Khoá so sánh (nhỏ hơn = tốt hơn), đúng thứ tự mục 9:
  1. hợp lệ (0) trước không hợp lệ (1);
  2. số kiện lên xe nhiều hơn (−n);
  3. (tuỳ chọn, giai đoạn 5 — chỉ khi `with_vehicle=True`, so hai phương án khác xe) thể tích thùng nhỏ hơn; mặc định 0;
  4. chiều dài thùng đã dùng ngắn hơn = max(x + l);
  5. kiện giao trước gần cửa hơn: với từng điểm giao theo thứ tự giao, L − min x của các kiện điểm đó (nhỏ hơn = tốt hơn).
Số thực làm tròn về lưới cố định `TOL_CM` = 0,01 cm (`_q`; thể tích theo `TOL_CM3` = 1 cm³) rồi so số nguyên — tất định,
hai giá trị cùng ô lưới là hoà.
"""
from __future__ import annotations

import math
import os
from dataclasses import dataclass, field
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple

TOL_CM = 0.01          # lưới làm tròn của mọi độ dài khi so (cm)
TOL_CM3 = 1.0          # lưới của thể tích thùng (cm³) ở cấp 3
TOL_KGCM = 0.01        # lưới của Σ khối lượng × độ cao (kg·cm)
TOL_RATIO = 1e-6       # lưới của tỉ lệ đỡ đáy

GON_NHAT = "GON_NHAT"              # Gọn nhất (mặc định): tốt nhất theo khoá so sánh
GOM_DIEM_GIAO = "GOM_DIEM_GIAO"    # Gom theo điểm giao: tổng chồng lấn đoạn thùng của mọi cặp điểm giao nhỏ nhất
VUNG_NHAT = "VUNG_NHAT"            # Vững nhất: Σ khối lượng × độ cao ĐÁY kiện nhỏ nhất, rồi tỉ lệ đỡ đáy thấp nhất lớn nhất
PLAN_NAMES = (GON_NHAT, GOM_DIEM_GIAO, VUNG_NHAT)

# Năng lượng cho chấp nhận Metropolis (xem `energy`)
COUNT_GAP = 1000.0
LENGTH_SCALE = 100.0


def _q(v: float, tol: float = TOL_CM) -> int:
    return int(round(float(v) / tol))


# ------------------------------------------------------------------------------------------------ dữ liệu trung tính
@dataclass(frozen=True)
class Box:
    id: str
    x: float
    y: float
    z: float
    l: float
    w: float
    h: float
    stop: int
    weight: float


@dataclass(frozen=True)
class PlanView:
    boxes: Tuple[Box, ...]
    valid: bool
    n_total: int
    inner_l: float
    vehicle_volume: Optional[float] = None
    # mặt đỡ từ nóc vật cản CHỊU TẢI: (x, y, z, l, w, h) — chỉ để tính tỉ lệ đỡ đáy của "Vững nhất"
    supports: Tuple[Tuple[float, float, float, float, float, float], ...] = ()
    data: Any = field(default=None, compare=False, hash=False)    # dữ liệu của phía gọi (vd. PlanResult), không so

    @property
    def complete(self) -> bool:
        return self.valid and len(self.boxes) == self.n_total and self.n_total > 0


def view_of(problem, placements: Sequence, valid: bool, data: Any = None) -> PlanView:
    """`PlanView` từ `Problem` + danh sách `Placement` của lmai."""
    pk = {p.id: p for p in problem.packages}
    v = problem.vehicle
    boxes = tuple(Box(str(p.package_id), float(p.x), float(p.y), float(p.z), float(p.packed_l), float(p.packed_w),
                      float(p.packed_h), int(pk[p.package_id].stop_index), float(pk[p.package_id].weight))
                  for p in placements)
    sup = tuple((float(o.x), float(o.y), float(o.z), float(o.l), float(o.w), float(o.h))
                for o in (v.obstacles or []) if o.load_bearing)
    return PlanView(boxes, bool(valid), len(problem.packages), float(v.inner_l), float(v.volume), sup, data)


def view_of_result(res, data: Any = "self") -> Optional[PlanView]:
    """`PlanView` từ `PlanResult` của lmai (`data` mặc định là chính kết quả)."""
    if res is None:
        return None
    return view_of(res.problem, res.placements, bool(res.verdict.valid and res.placements),
                   res if isinstance(data, str) and data == "self" else data)


# ------------------------------------------------------------------------------------------------ khoá so sánh
def used_length(boxes: Iterable[Box]) -> float:
    """Chiều dài thùng đã dùng = mép phía cửa (x + l) của kiện xa vách trước nhất."""
    return max((b.x + b.l for b in boxes), default=0.0)


def stop_segments(boxes: Iterable[Box]) -> Dict[int, Tuple[float, float]]:
    """Đoạn thùng mỗi điểm giao chiếm theo X: [min x, max(x + l)]."""
    seg: Dict[int, Tuple[float, float]] = {}
    for b in boxes:
        lo, hi = seg.get(b.stop, (b.x, b.x + b.l))
        seg[b.stop] = (min(lo, b.x), max(hi, b.x + b.l))
    return seg


def door_depths(boxes: Iterable[Box], inner_l: float) -> Tuple[Tuple[int, float], ...]:
    """(điểm giao, khoảng cách xa nhất từ cửa tới một kiện của điểm đó = L − min x), theo thứ tự giao."""
    seg = stop_segments(boxes)
    return tuple((s, float(inner_l) - seg[s][0]) for s in sorted(seg))


def compare_key(plan: PlanView, with_vehicle: bool = False) -> tuple:
    """Khoá so sánh (nhỏ hơn = tốt hơn). `with_vehicle`: cấp 3 (thể tích thùng nhỏ hơn) — chỉ khi so phương án trên các
    xe khác nhau (giai đoạn 5); cùng xe thì để False (cấp 3 là 0 ở mọi phương án)."""
    vol = _q(plan.vehicle_volume or 0.0, TOL_CM3) if with_vehicle else 0
    depths = tuple(_q(d) for _, d in door_depths(plan.boxes, plan.inner_l))
    return (0 if plan.valid else 1, -len(plan.boxes), vol, _q(used_length(plan.boxes)), depths)


def better(a: PlanView, b: PlanView, with_vehicle: bool = False) -> bool:
    """a tốt hơn b (khoá nhỏ hơn hẳn)."""
    return compare_key(a, with_vehicle) < compare_key(b, with_vehicle)


def argbest(plans: Sequence[PlanView], with_vehicle: bool = False) -> int:
    """Chỉ số phương án tốt nhất; hoà thì cái đứng trước. Danh sách rỗng → −1."""
    best, bk = -1, None
    for i, p in enumerate(plans):
        k = compare_key(p, with_vehicle)
        if bk is None or k < bk:
            best, bk = i, k
    return best


def energy(plan: PlanView) -> float:
    """Năng lượng cho chấp nhận Metropolis (nhỏ hơn = tốt hơn):

        E = COUNT_GAP · (N − n) + LENGTH_SCALE · L_dùng / L,   L_dùng làm tròn lưới TOL_CM, COUNT_GAP = 1000, LENGTH_SCALE = 100

    (phương án không hợp lệ không có năng lượng — bên tìm kiếm dùng khoá NO_KEY như trước). Đơn điệu YẾU theo khoá so sánh
    trên các phương án hợp lệ: a tốt hơn b ⇒ E(a) ≤ E(b) (thiếu một kiện là +1000 > mọi chênh chiều dài ≤ 100; cùng số kiện
    thì chiều dài quyết; cấp 5 không vào E nên hoà). Thang 100 điểm cho cả chiều dài thùng ≈ thang điểm J cũ, nên nhiệt độ
    SA (T0 = 1 → 0,02) giữ nghĩa: dài thêm 1 % thùng = 1 điểm."""
    return COUNT_GAP * (plan.n_total - len(plan.boxes)) + LENGTH_SCALE * _q(used_length(plan.boxes)) * TOL_CM / max(
        plan.inner_l, 1e-9)


class R3Key:
    """Khoá của tìm kiếm dưới Review 3, cùng giao diện với khoá số thực cũ (lớn hơn = tốt hơn):
    - so sánh (<, >, ==, max, sắp) = `compare_key` (đảo dấu) — đúng thứ tự mục 9;
    - `a − b` = E(b) − E(a) (> 0 khi a tốt hơn theo năng lượng) — chỉ dùng trong xác suất Metropolis exp((k − cur) / T);
    - lớn hơn mọi số (khoá NO_KEY = −1e18 của phương án không hợp lệ là số); `k + ε` = k (so "hơn rõ" = hơn theo khoá).
    `float(k)` = −E (để in nhật ký)."""

    __slots__ = ("ck", "e")

    def __init__(self, plan: PlanView):
        self.ck = compare_key(plan)
        self.e = energy(plan)

    def _cmp(self, o) -> int:
        if isinstance(o, R3Key):
            return (o.ck > self.ck) - (o.ck < self.ck)
        return 1                    # mọi số (NO_KEY) kém hơn

    def __lt__(self, o): return self._cmp(o) < 0
    def __le__(self, o): return self._cmp(o) <= 0
    def __gt__(self, o): return self._cmp(o) > 0
    def __ge__(self, o): return self._cmp(o) >= 0
    def __eq__(self, o): return isinstance(o, R3Key) and o.ck == self.ck
    def __hash__(self): return hash(self.ck)
    def __add__(self, o): return self
    __radd__ = __add__

    def __sub__(self, o):
        return (o.e - self.e) if isinstance(o, R3Key) else 1e18

    def __rsub__(self, o):
        return -1e18

    def __float__(self):
        return -self.e

    def __format__(self, spec):
        return format(float(self), spec)

    def __repr__(self):
        return f"R3Key(E={self.e:.4f}, {self.ck})"


NO_KEY = -1e18          # = sa.NO_KEY: khoá của phương án không hợp lệ / rỗng ở các hàm tìm kiếm


def search_key(problem, placements: Sequence, valid: bool = True):
    """Khoá tìm kiếm của một phương án dưới Review 3: `R3Key` khi hợp lệ và có kiện, không thì NO_KEY."""
    if not valid or not placements:
        return NO_KEY
    return R3Key(view_of(problem, placements, True))


def result_key(res):
    """`search_key` của một `PlanResult`."""
    if res is None:
        return NO_KEY
    return search_key(res.problem, res.placements, bool(res.verdict.valid))


def pool_add_result(pool: Optional["PlanPool"], res) -> None:
    """Thêm một `PlanResult` đã kiểm vào bộ giữ phương án (data = chính kết quả)."""
    if pool is not None and res is not None:
        pool.add(view_of_result(res))


# ------------------------------------------------------------------------------------------------ ba tiêu chí
def stop_overlap(plan: PlanView) -> float:
    """Gom theo điểm giao: Σ độ dài phần chồng nhau giữa đoạn thùng của hai điểm giao, trên MỌI cặp điểm có kiện trên xe. Chỉ
    cộng hai điểm giao liền nhau thì hàng điểm 1 đặt trên hàng điểm 3 vẫn ra 0."""
    segs = list(stop_segments(plan.boxes).values())
    return sum(max(0.0, min(a[1], b[1]) - max(a[0], b[0])) for i, a in enumerate(segs) for b in segs[i + 1:])


def weight_height(plan: PlanView) -> float:
    """Vững nhất: Σ khối lượng × độ cao ĐÁY kiện (kg·cm; kiện nằm sàn = 0)."""
    return sum(b.weight * b.z for b in plan.boxes)


def _placement(b: Box):
    from .problem import Placement
    return Placement(b.id, b.x, b.y, b.z, b.l, b.w, b.h)


def support_ratios(plan: PlanView) -> List[float]:
    """Tỉ lệ đỡ đáy của từng kiện (theo thứ tự `boxes`): kiện nằm sàn 1; kiện trên cao = diện tích hợp các mặt tiếp xúc
    (nóc kiện khác + nóc vật cản chịu tải) / diện tích đáy — cùng phép tính với HC-05 của `validate.supported`."""
    from .problem import Obstacle
    from .state import EPS, union_area
    from .validate import _contacts, _obstacle_rects
    pls = [_placement(b) for b in plan.boxes]
    obs = [Obstacle(*s, load_bearing=True) for s in plan.supports]
    out = []
    for i, p in enumerate(pls):
        if p.z <= EPS:
            out.append(1.0)
            continue
        rects, _ = _contacts(p, pls[:i] + pls[i + 1:])
        rects = rects + _obstacle_rects(p, obs)
        out.append(min(1.0, union_area(rects) / (p.packed_l * p.packed_w)) if rects else 0.0)
    return out


def _min_support(plan: PlanView) -> float:
    return min(support_ratios(plan), default=1.0)


def _crit(plan: PlanView, name: str, _cache: Optional[dict] = None) -> tuple:
    """Khoá của một tiêu chí (nhỏ hơn = tốt hơn), phá hoà bằng khoá so sánh."""
    ck = compare_key(plan)
    if name == GON_NHAT:
        return ck
    if name == GOM_DIEM_GIAO:
        return (_q(stop_overlap(plan)), ck)
    return (_q(weight_height(plan), TOL_KGCM), -_q(_min_support(plan), TOL_RATIO), ck)


def signature(plan: PlanView) -> tuple:
    """Chỗ đặt nhìn từ ngoài (điểm giao, khối lượng, toạ độ và kích thước xếp, làm tròn 0,1 cm): hai phương án cùng chữ ký là
    trùng. Không mang mã kiện, nên hai kiện giống hệt nhau đổi chỗ cho nhau vẫn là một cách xếp."""
    return tuple(sorted((b.stop, b.weight, round(b.x, 1), round(b.y, 1), round(b.z, 1),
                         round(b.l, 1), round(b.w, 1), round(b.h, 1)) for b in plan.boxes))


@dataclass
class Chosen:
    name: str               # GON_NHAT | GOM_DIEM_GIAO | VUNG_NHAT
    plan: PlanView
    complete: bool          # False: phương án thiếu kiện (hay không hợp lệ) trả khi không có phương án đủ kiện
    alternative: bool = False   # True: cách tốt nhất của tiêu chí này đã thuộc phương án khác, đây là cách kế tiếp, kém hơn


def select_plans(plans: Sequence[PlanView]) -> List[Chosen]:
    """Chọn ba phương án trả ra (mục 9) từ các phương án của MỘT job (cùng xe):
    - chỉ xét phương án hợp lệ, đủ kiện; theo thứ tự Gọn nhất, Gom theo điểm giao, Vững nhất; mỗi tiêu chí lấy phương án
      đầu tiên có khoá tiêu chí nhỏ nhất;
    - tiêu chí có cách tốt nhất trùng chữ ký (`signature`) với phương án đứng trước thì lấy cách tốt kế tiếp của chính nó,
      ghi `alternative=True` khi nó kém hơn thật (hoà khoá thì nó cũng là tốt nhất). Các cách kế tiếp được chọn sau cùng, để
      không lấy mất cách tốt nhất thật của tiêu chí khác;
    - job có dưới ba cách xếp đủ kiện khác nhau thì trả bấy nhiêu;
    - không có phương án đủ kiện: chỉ phương án tốt nhất theo khoá so sánh (`complete=False`); danh sách rỗng → []."""
    full = [(p, signature(p)) for p in plans if p.complete]
    if not full:
        i = argbest(plans)
        return [] if i < 0 else [Chosen(GON_NHAT, plans[i], False)]
    keys = {name: [_crit(p, name) for p, _ in full] for name in PLAN_NAMES}
    out: Dict[str, Chosen] = {}
    seen = set()
    for again in (False, True):
        for name in PLAN_NAMES:
            left = [i for i, (_, sig) in enumerate(full) if not again or sig not in seen]
            if name in out or not left:
                continue
            i = min(left, key=keys[name].__getitem__)
            if full[i][1] not in seen:
                seen.add(full[i][1])
                out[name] = Chosen(name, full[i][0], True, min(keys[name]) < keys[name][i])
    return [out[name] for name in PLAN_NAMES if name in out]


class PlanPool:
    """Giữ phương án gặp trên đường tìm kiếm với bộ nhớ bị chặn (tối đa 8 phương án): mỗi tiêu chí giữ các cách xếp đủ kiện
    khác nhau tốt nhất của nó (cùng luật phá hoà "cái đầu tiên") — Gọn nhất một, hai tiêu chí kia ba, vì hai cách đầu có thể
    đã thuộc phương án khác — + phương án tốt nhất theo khoá so sánh trong mọi phương án đã thêm (cho trường hợp không có
    phương án đủ kiện). `select()` cho đúng kết quả `select_plans` trên MỌI phương án đã thêm (tests/test_r3_plan.py)."""

    RANKS = {GON_NHAT: 1, GOM_DIEM_GIAO: 3, VUNG_NHAT: 3}

    def __init__(self, wanted: int = len(PLAN_NAMES)):
        self.wanted = wanted    # số phương án nơi gọi cần; lõi lấn giờ để tìm cho đủ (r3_core). Xếp thử một xe chỉ cần một
        # tiêu chí → các hạng: (khoá, thứ tự thêm, chữ ký, phương án)
        self._rank: Dict[str, List[Tuple[tuple, int, tuple, PlanView]]] = {name: [] for name in PLAN_NAMES}
        self._any: Optional[Tuple[int, tuple, PlanView]] = None
        self._n = 0
        self.added = 0          # số phương án đã thêm
        self.complete_added = 0

    def wants(self, plan: PlanView) -> bool:
        """Phương án đủ kiện này (GIẢ SỬ hợp lệ) có đáng qua kiểm cuối (đắt) không: nó hơn cách tốt nhất của một tiêu chí,
        hoặc chưa đủ ba phương án mà nó là một cách xếp mới."""
        if len(plan.boxes) != plan.n_total or plan.n_total <= 0:
            return False
        p = plan if plan.valid else PlanView(plan.boxes, True, plan.n_total, plan.inner_l, plan.vehicle_volume,
                                             plan.supports)
        if any(not rows or _crit(p, name) < rows[0][0] for name, rows in self._rank.items()):
            return True
        have = {row[2] for rows in self._rank.values() for row in rows}
        return len(have) < len(PLAN_NAMES) and signature(p) not in have

    def add(self, plan: Optional[PlanView]) -> bool:
        """Thêm một phương án (hợp lệ hay không). Trả True nếu nó được giữ."""
        if plan is None:
            return False
        self.added += 1
        idx = self._n
        self._n += 1
        kept = False
        ck = compare_key(plan)
        if self._any is None or ck < self._any[1]:
            self._any = (idx, ck, plan)
            kept = True
        if plan.complete:
            self.complete_added += 1
            sig = None
            for name, rows in self._rank.items():
                k = _crit(plan, name)
                if len(rows) == self.RANKS[name] and not k < rows[-1][0]:
                    continue
                sig = sig or signature(plan)
                same = next((row for row in rows if row[2] == sig), None)
                if same is not None:
                    if not k < same[0]:
                        continue
                    rows.remove(same)
                rows.append((k, idx, sig, plan))
                rows.sort(key=lambda row: row[:2])
                del rows[self.RANKS[name]:]
                kept = True
        return kept

    def kept(self) -> List[PlanView]:
        """Các phương án đang giữ, theo thứ tự thêm (không trùng)."""
        held = {idx: plan for rows in self._rank.values() for _, idx, _, plan in rows}
        if self._any:
            held[self._any[0]] = self._any[2]
        return [held[idx] for idx in sorted(held)]

    def best(self) -> Optional[PlanView]:
        """Phương án tốt nhất theo khoá so sánh (kể cả thiếu kiện / không hợp lệ)."""
        return self._any[2] if self._any else None

    def select(self) -> List[Chosen]:
        return select_plans(self.kept())


# ------------------------------------------------------------------------------------------------ chỉ số
def unload_order(problem, placements: Sequence) -> Optional[List[str]]:
    """Thứ tự dỡ từng kiện — đúng trình tự mô phỏng dỡ của `validate.unload_check` tìm ra; None khi không dỡ được."""
    from .validate import unload_check
    order: List[int] = []
    if unload_check(problem, list(placements), order=order) is not None:
        return None
    return [placements[i].package_id for i in order]


def plan_metrics(problem, placements: Sequence, order: Optional[List[str]] = None) -> Dict[str, Any]:
    """Chỉ số trả ra cùng một phương án (mục 9), dict JSON được. `order`: thứ tự dỡ đã có (không thì tính bằng mô phỏng dỡ).

    Khoá:
    - used_length_cm, used_length_ratio, volume_fill (thể tích kiện / thể tích thùng), weight_fill (khối lượng / tải
      trọng), packed_count, total_count, stop_overlap_cm (Gom), weight_height_kgcm (Vững: Σ khối lượng × độ cao đáy),
      min_support_ratio;
    - stops: mỗi điểm giao có kiện trên xe (theo thứ tự giao) {stop, count, volume_cm3, weight_kg, x_start_cm, x_end_cm,
      farthest_from_door_cm (L − x_start), unload_order (mã kiện theo thứ tự dỡ; None khi phương án không dỡ được)};
    - packages: mỗi kiện (thứ tự của phương án) {package_id, stop, on_floor, top_load_kg (tải đè lên nó: truyền theo tỉ lệ
      diện tích tiếp xúc qua mọi tầng, `validate._transfer`), top_load_limit_kg (luật kg Review 3: `packer.bearing_kg`;
      None = không khai, không giới hạn), support_ratio, tips_when / slides_when (tình huống kiện dễ đổ / dễ trượt:
      BRAKING, CORNERING — `r3_restraint`)} — phía gọi gom theo loại kiện bằng `group_packages`;
    - loose_count, tip_count, slide_count: số kiện có ít nhất một tình huống dễ đổ hoặc trượt / dễ đổ / dễ trượt (chỉ cảnh
      báo); restraint: gia tốc, hệ số ma sát giả định và khe hở đã dùng;
    - reference: {cog_x_cm, cog_y_cm, cog_z_cm, front_axle_kg, rear_axle_kg} — trọng tâm của hàng có khi có kiện;
      tải trục chỉ khi xe khai đủ trục, không thì None (không điền 0)."""
    from .packer import bearing_kg
    from .r3_restraint import assumptions, loose_when
    from .state import EPS, LoadState
    from .validate import _transfer
    v = problem.vehicle
    pk = {p.id: p for p in problem.packages}
    pls = list(placements)
    view = view_of(problem, pls, True)
    used = used_length(view.boxes)
    vol = sum(b.l * b.w * b.h for b in view.boxes)
    mass = sum(b.weight for b in view.boxes)
    if order is None:
        order = unload_order(problem, pls) if pls else []
    pos = {pid: k for k, pid in enumerate(order or [])}
    recv, _, _ = _transfer(pls, pk, list(v.obstacles or []))
    sup = support_ratios(view)
    seg = stop_segments(view.boxes)
    stops = []
    for s in sorted(seg):
        bs = [b for b in view.boxes if b.stop == s]
        stops.append({
            "stop": s, "count": len(bs), "volume_cm3": sum(b.l * b.w * b.h for b in bs),
            "weight_kg": sum(b.weight for b in bs), "x_start_cm": seg[s][0], "x_end_cm": seg[s][1],
            "farthest_from_door_cm": float(v.inner_l) - seg[s][0],
            "unload_order": None if order is None else sorted((b.id for b in bs), key=lambda i: pos[i]),
        })
    limit = [bearing_kg(pk[p.package_id]) for p in pls]
    loose = loose_when(v, view.boxes)
    packages = [{"package_id": p.package_id, "stop": b.stop, "on_floor": p.z <= EPS, "top_load_kg": float(recv[i]),
                 "top_load_limit_kg": limit[i] if math.isfinite(limit[i]) else None, "support_ratio": sup[i],
                 "tips_when": loose[i][0], "slides_when": loose[i][1]}
                for i, (p, b) in enumerate(zip(pls, view.boxes))]
    ref = {"cog_x_cm": None, "cog_y_cm": None, "cog_z_cm": None, "front_axle_kg": None, "rear_axle_kg": None}
    if pls and mass > 0:
        st = LoadState(problem)
        st.total_weight = mass
        st.mx = sum(b.weight * (b.x + b.l / 2) for b in view.boxes)
        st.my = sum(b.weight * (b.y + b.w / 2) for b in view.boxes)
        st.mz = sum(b.weight * (b.z + b.h / 2) for b in view.boxes)
        cx, cy, cz = st.cog()
        front, rear = st.axle_loads() if v.axles_usable else (None, None)
        ref = {"cog_x_cm": cx, "cog_y_cm": cy, "cog_z_cm": cz, "front_axle_kg": front, "rear_axle_kg": rear}
    return {
        "used_length_cm": used, "used_length_ratio": used / float(v.inner_l),
        "volume_fill": vol / float(v.volume), "weight_fill": (mass / float(v.max_payload_kg)) if v.max_payload_kg else None,
        "packed_count": len(pls), "total_count": len(problem.packages),
        "stop_overlap_cm": stop_overlap(view), "weight_height_kgcm": weight_height(view),
        "min_support_ratio": min(sup, default=1.0),
        "loose_count": sum(1 for t, sl in loose if t or sl), "tip_count": sum(1 for t, _ in loose if t),
        "slide_count": sum(1 for _, sl in loose if sl), "restraint": assumptions(),
        "stops": stops, "packages": packages, "reference": ref,
    }


def group_packages(metrics: Dict[str, Any], key_of_package) -> Dict[Any, Dict[str, Any]]:
    """Gom chỉ số từng kiện theo khoá do phía gọi đưa (`key_of_package(package_id)`, vd. loại kiện): {khoá: {count,
    on_floor, upper, max_load_ratio (tải đè / giới hạn lớn nhất trong nhóm; giới hạn 0 mà có tải → inf; không tải → 0),
    max_top_load_kg và top_load_limit_kg (của kiện đạt max_load_ratio, kiện đầu tiên khi hoà), min_support_ratio}}. Kiện
    không khai giới hạn (None) không tính vào tỉ lệ; cả nhóm không khai thì top_load_limit_kg None và max_top_load_kg là
    tải lớn nhất."""
    out: Dict[Any, Dict[str, Any]] = {}
    for p in metrics["packages"]:
        g = out.setdefault(key_of_package(p["package_id"]), {
            "count": 0, "on_floor": 0, "upper": 0, "max_top_load_kg": 0.0, "top_load_limit_kg": None,
            "max_load_ratio": 0.0, "min_support_ratio": 1.0})
        g["count"] += 1
        g["on_floor" if p["on_floor"] else "upper"] += 1
        load, lim = p["top_load_kg"], p["top_load_limit_kg"]
        if lim is None:
            if g["top_load_limit_kg"] is None:
                g["max_top_load_kg"] = max(g["max_top_load_kg"], load)
        else:
            ratio = (load / lim) if lim > 0 else (float("inf") if load > 1e-9 else 0.0)
            if g["top_load_limit_kg"] is None or ratio > g["max_load_ratio"]:
                g["max_load_ratio"], g["max_top_load_kg"], g["top_load_limit_kg"] = ratio, load, lim
        g["min_support_ratio"] = min(g["min_support_ratio"], p["support_ratio"])
    return out


# ------------------------------------------------------------------------------------------------ khi không xếp đủ
UNFIT_WEIGHT = "TOTAL_WEIGHT_EXCEEDS_PAYLOAD"
UNFIT_VOLUME = "TOTAL_VOLUME_EXCEEDS_CARGO_SPACE"
UNFIT_BOX = "PACKAGE_EXCEEDS_CARGO_SPACE"        # không hướng xoay cho phép nào nằm trong lòng thùng
UNFIT_DOOR = "PACKAGE_CANNOT_PASS_DOOR"          # nằm được trong thùng nhưng không hướng nào lọt cửa
UNFIT_CODES = (UNFIT_WEIGHT, UNFIT_VOLUME, UNFIT_BOX, UNFIT_DOOR)


def undeclared_top_load(problem) -> List[str]:
    """Kiện cho xếp chồng, không dễ vỡ mà chưa khai tải trên tối đa lẫn tải của một kiện đặt lên, theo thứ tự đầu vào.

    Luật 22/12/2026 coi ô để trống là không giới hạn, nên màn hình cần biết những kiện nào đang được xếp theo giả định đó.
    Chỉ để cảnh báo, không chặn."""
    return [p.id for p in problem.packages
            if p.stackable is not False and not p.r3_fragile and p.max_stack_weight_kg is None and p.max_top_load_kg is None]


def unfit_reasons(problem) -> List[Dict[str, Any]]:
    """Lý do "chắc chắn không vừa" (rỗng = "chưa tìm ra trong thời gian cho phép"): [{code, package_ids}]. Lọt thùng /
    cửa theo đúng điều kiện của `generator.fits_vehicle` (dài ≤ dài thùng; rộng ≤ min(rộng thùng, rộng cửa); cao ≤
    min(cao thùng, cao cửa)) ở mọi hướng `Package.rotations()`; `package_ids` theo thứ tự của bài."""
    from .generator import fits_vehicle
    from .state import EPS
    v = problem.vehicle
    out: List[Dict[str, Any]] = []
    if sum(p.weight for p in problem.packages) > float(v.max_payload_kg) + EPS:
        out.append({"code": UNFIT_WEIGHT, "package_ids": []})
    if sum(p.volume for p in problem.packages) > float(v.volume) + EPS:
        out.append({"code": UNFIT_VOLUME, "package_ids": []})
    box, door = [], []
    for p in problem.packages:
        if fits_vehicle(p, v):
            continue
        in_box = any(a <= v.inner_l and b <= v.inner_w and c <= v.inner_h for a, b, c in (p.dims(r) for r in p.rotations()))
        (door if in_box else box).append(p.id)
    if box:
        out.append({"code": UNFIT_BOX, "package_ids": box})
    if door:
        out.append({"code": UNFIT_DOOR, "package_ids": door})
    return out


def _improve_switches():
    from .r3_compact import switches
    return switches()


# ------------------------------------------------------------------------------------------------ cửa vào cấp cao
ALGOS = ("ep-dblf", "h4", "sa", "lumo-u")


@dataclass
class CurvePoint:
    """Một mốc của đường cong theo thời gian (`solve(curve=…)`): trạng thái của chuỗi tìm kiếm lúc `t` giây sau khi chuỗi
    bắt đầu (sau phần dựng). `best`: phương án tốt nhất của chuỗi lúc đó (thô, chưa qua bước 4.4; None khi chuỗi chưa có
    phương án nào); `kept`: các `PlanView` bộ giữ đang giữ lúc đó (gồm cả các bản dựng M9); `evaluations`: số lượt đã giải
    mã. Một lượt chạy `search_sec` = 32 cho kết quả ở 1, 2, 4, …, 32 giây."""
    t: float
    best: Any
    kept: List[Any]
    evaluations: int


@dataclass
class Solution:
    plans: List[Dict[str, Any]]          # tối đa ba: {name, complete, valid, source, result (PlanResult), metrics}
    best: Any                            # PlanResult tốt nhất theo khoá so sánh (kể cả thiếu kiện); None khi không dựng gì
    unfit: List[Dict[str, Any]]          # `unfit_reasons` khi phương án tốt nhất thiếu kiện (rỗng khi xếp đủ)
    built: List[Tuple[str, Any, float]]  # (nhãn, PlanResult, giây) của mọi lượt dựng + phương án tốt nhất của chuỗi
    stats: Dict[str, Any] = field(default_factory=dict)
    curve: List[CurvePoint] = field(default_factory=list)


TIM_DON_ENV = "LMAI_TIM_DON"     # bước 4.5: phương án tốt nhất của chuỗi tìm kiếm qua bước 4.4 (`improve_result`)
TIM_DON_DEFAULT = True           # bật 17/12/2026: Pro (SA 8 s) +0,35 điểm xếp đủ [+0,04; +0,66] trên 1.440 bài rb-r3-dev
TIM_DON_SEC = 2.0                # trần của bước này, chạy SAU chuỗi (mọi bài có lợi khi đo cần ≤ 0,32 s)


def _tim_don_on() -> bool:
    v = os.environ.get(TIM_DON_ENV)
    return TIM_DON_DEFAULT if v is None or v.strip() == "" else v.strip() not in ("0", "false", "False")


def chain_improve_on() -> bool:
    """Công tắc `LMAI_TIM_DON` (phương án của chuỗi tìm kiếm qua bước 4.4, tối đa `TIM_DON_SEC` giây sau chuỗi) — lối đọc
    công khai cho backend (chừa `TIM_DON_SEC` sau hạn của chuỗi khi bật)."""
    return _tim_don_on()


def improve_plan(problem, placements: Sequence, compact: Optional[bool] = None, fill: Optional[bool] = None,
                 deadline: Optional[float] = None):
    """Bước 4.4 — lối vào công khai cho backend: dồn nén rồi xếp nốt một phương án BẤT KỲ (kết quả EP-DBLF của gói Basic hay
    của bộ dựng `lmai`), dưới Review 3. `compact` / `fill` None → theo công tắc `LMAI_DON_NEN` / `LMAI_XEP_NOT`
    (`r3_compact.switches`). Trả `r3_compact.Improved(placements, stats)`: phương án không bao giờ kém bản vào theo
    `compare_key`, luôn qua bộ kiểm luật cứng; không đổi gì thì `placements` là chính danh sách vào."""
    from . import r3_compact as RC
    c0, f0 = RC.switches()
    return RC.improve(problem, placements, compact=c0 if compact is None else compact, fill=f0 if fill is None else fill,
                      deadline=deadline)


def improve_result(res, compact: Optional[bool] = None, fill: Optional[bool] = None, deadline: Optional[float] = None):
    """`improve_plan` trên một `PlanResult` của `lmai`; trả (PlanResult, stats) — chính `res` khi không đổi gì."""
    from .result import PlanResult
    from .validate import final_checks
    out = improve_plan(res.problem, res.placements, compact, fill, deadline)
    if out.placements is res.placements:
        return res, out.stats
    placed = {p.package_id for p in out.placements}
    unplaced = [p.id for p in res.problem.packages if p.id not in placed]
    return PlanResult(res.algorithm, res.problem, list(out.placements), unplaced,
                      final_checks(res.problem, list(out.placements)), res.seconds + out.stats["giay"]), out.stats


def build_m9(problem, with_center: bool = True) -> List[Tuple[str, Any, float]]:
    """Các lượt dựng của bước M9 (như `app/ml/lmai_worker.build` của backend): EP-DBLF, EP-trọng-tâm, Heuristic-4 (bốn bộ
    `teacher.presets(problem)` — dưới Review 3 là `PRESETS_R3` khi công tắc bật —, `EnvConfig()`, không nhiễu, rng 0)."""
    import time
    import numpy as np
    from .env import EnvConfig
    from .heuristics import ep_center, ep_dblf
    from .teacher import _rollout, presets
    out = []
    fns = [("EP-DBLF", ep_dblf)] + ([("EP-trong-tam", ep_center)] if with_center else [])
    for name, fn in fns:
        t0 = time.perf_counter()
        res = fn(problem)
        out.append((name, res, time.perf_counter() - t0))
    for k, w in enumerate(presets(problem)):
        t0 = time.perf_counter()
        res = _rollout(problem, EnvConfig(), w, 0.0, np.random.default_rng(0)).result
        out.append((f"H4-{k}", res, time.perf_counter() - t0))
    return out


def _build(problem, algo: str, build_deadline: Optional[float]):
    """Các lượt dựng của job (`solve`), mỗi lượt trong `deadline.budget(build_deadline)`: lượt hết giờ giữa chừng bị bỏ
    (không có phương án dở). Trả (built, tên lượt bị bỏ)."""
    import time
    import numpy as np
    from .deadline import BudgetExpired, budget
    from .env import EnvConfig
    from .heuristics import ep_center, ep_dblf
    from .teacher import _rollout, presets
    jobs = []
    if algo in ("ep-dblf", "sa", "lumo-u"):
        jobs.append(("EP-DBLF", lambda: ep_dblf(problem)))
    if algo in ("sa", "lumo-u"):
        jobs.append(("EP-trong-tam", lambda: ep_center(problem)))
    if algo in ("h4", "sa", "lumo-u"):
        for k, w in enumerate(presets(problem)):
            jobs.append((f"H4-{k}", lambda w=w: _rollout(problem, EnvConfig(), w, 0.0, np.random.default_rng(0)).result))
    out, skipped = [], []
    for name, fn in jobs:
        if build_deadline is not None and time.monotonic() >= build_deadline:
            skipped.append(name)
            continue
        t0 = time.perf_counter()
        try:
            if build_deadline is None:
                res = fn()
            else:
                with budget(build_deadline):
                    res = fn()
        except BudgetExpired:
            skipped.append(name)
            continue
        out.append((name, res, time.perf_counter() - t0))
    return out, skipped


def solve(problem, algo: str, deadline: Optional[float] = None, max_evals: Optional[int] = None, seed: int = 1,
          metrics: bool = True, plan_pool: Optional[PlanPool] = None, search_sec: Optional[float] = None,
          build_deadline: Optional[float] = None, built=None, curve: Sequence[float] = (),
          improve_chain: Optional[bool] = None) -> Solution:
    """Một job Review 3 (`problem.review3` phải bật):

    - "ep-dblf" (gói Basic): một lượt EP-DBLF → đúng một phương án;
    - "h4": bốn lượt Heuristic-4, chọn trong các lượt;
    - "sa" (Pro): M9 (EP-DBLF, EP-trọng-tâm, H4-0…3) + MỘT chuỗi `sa.anneal` (xuất phát như backend: bốn H4, PRESET_DBLF
      + phương án EP-DBLF, PRESET_J);
    - "lumo-u" (Ultimate): M9 + MỘT chuỗi `LumoUltimate.search` không kho (bộ xuất phát mặc định).
    Tìm kiếm dừng ở min(`deadline` (time.monotonic()), lúc bắt đầu chuỗi + `search_sec`) hoặc sau `max_evals` lượt
    (tất định). Mọi phương án dựng / gặp trên đường vào một `PlanPool`; cuối job `select_plans` chọn tối đa ba (đã gắn
    tên + `plan_metrics`).

    Bước 4.5 (tham số mới, đều tuỳ chọn — lời gọi cũ không đổi):
    - `build_deadline` (time.monotonic()): hạn của phần dựng; lượt dựng chưa xong lúc hạn bị bỏ (`stats["build_skipped"]`),
      bước 4.4 của các bản dựng cũng dừng ở hạn này.
    - `built`: các bản dựng M9 nơi gọi đã có (danh sách (nhãn, PlanResult, giây) như `build_m9`, hoặc dict nhãn →
      PlanResult), THÔ (chưa qua bước 4.4); nhãn như `build_m9`: "EP-DBLF", "EP-trong-tam", "H4-0"… Có thì không dựng lại;
      `solve` vẫn áp bước 4.4 và lấy điểm xuất phát của chuỗi từ chúng (thiếu nhãn nào thì thiếu điểm xuất phát đó).
    - `curve`: các mốc (giây kể từ lúc chuỗi bắt đầu) → `Solution.curve` (`CurvePoint`). Mốc sau lúc chuỗi dừng vì hết
      hạn thì không có; chuỗi tự dừng trước (hết láng giềng mới / `max_evals`) thì mọi mốc còn lại là kết quả cuối.
    - `improve_chain` (None → công tắc `LMAI_TIM_DON`): phương án tốt nhất của chuỗi qua bước 4.4 trước khi chọn, thêm vào
      bộ giữ với nhãn "<chuỗi>+4.4". Chạy SAU khi chuỗi dừng, tối đa `TIM_DON_SEC` giây (nơi gọi chừa phần này sau hạn
      của chuỗi)."""
    import time
    if not getattr(problem, "review3", False):
        raise ValueError("r3_plan.solve chỉ chạy dưới Review 3 (problem.review3)")
    if algo not in ALGOS:
        raise ValueError(f"thuật toán lạ {algo!r} — có: {', '.join(ALGOS)}")
    if algo in ("sa", "lumo-u") and deadline is None and max_evals is None and search_sec is None:
        raise ValueError("tìm kiếm cần deadline hoặc max_evals")
    pool = plan_pool if plan_pool is not None else PlanPool()
    t0 = time.perf_counter()
    if built is not None:
        rows = [(n, r, 0.0) for n, r in built.items()] if isinstance(built, dict) else [tuple(b) for b in built]
        use = {"ep-dblf": lambda n: n == "EP-DBLF", "h4": lambda n: n.startswith("H4-")}.get(algo, lambda n: True)
        built = [(n, r, float(sec)) for n, r, sec in rows if r is not None and use(n)]
        skipped: List[str] = []
        prebuilt = True
    else:
        built, skipped = _build(problem, algo, build_deadline)
        prebuilt = False
    raw = {n: r for n, r, _ in built}                  # điểm xuất phát của chuỗi tìm kiếm: phương án đúng như bộ dựng ra
    c_on, f_on = _improve_switches()
    if (c_on or f_on) and built:                        # bước 4.4: dồn nén / xếp nốt từng lượt dựng
        from .r3_compact import job_sec
        t_imp = time.perf_counter()
        dl_imp = time.monotonic() + job_sec()           # trần chung của job; lượt tốt nhất (theo khoá) làm trước
        if deadline is not None:
            dl_imp = min(dl_imp, deadline)
        if build_deadline is not None:
            dl_imp = min(dl_imp, build_deadline)
        rank = sorted(range(len(built)), key=lambda i: (compare_key(view_of_result(built[i][1])), i))
        done = list(built)
        for i in rank:
            if time.monotonic() >= dl_imp:
                break
            n, r, sec_i = built[i]
            r2, st_i = improve_result(r, c_on, f_on, dl_imp)
            done[i] = (n, r2, sec_i + st_i["giay"])
        built = done
        imp_sec = round(time.perf_counter() - t_imp, 3)
    else:
        imp_sec = None
    labels = {id(r): n for n, r, _ in built}
    label = {"ep-dblf": "EP-DBLF", "h4": "H4", "sa": "SA", "lumo-u": "LUMO-U"}[algo]   # phương án gặp trong chuỗi
    for _, r, _ in built:
        pool_add_result(pool, r)
    stats: Dict[str, Any] = {"build_sec": round(time.perf_counter() - t0, 3), "prebuilt": prebuilt,
                             "build_skipped": skipped}
    if imp_sec is not None:
        stats["improve_sec"] = imp_sec
    points: List[CurvePoint] = []
    if algo in ("sa", "lumo-u") and raw:
        from .sa import PRESET_DBLF, PRESET_J, Sol, anneal
        from .teacher import presets
        m9 = raw
        ws = presets(problem)
        starts = [(Sol.of(ws[k]), m9[f"H4-{k}"]) for k in range(len(ws)) if f"H4-{k}" in m9]
        if "EP-DBLF" in m9:
            starts.append((Sol.of(PRESET_DBLF, buf=1, rot=21), m9["EP-DBLF"]))
        tim_don = _tim_don_on() if improve_chain is None else bool(improve_chain)
        c_mono = time.monotonic()                        # gốc của đường cong = gốc của `search_sec`
        dl = deadline if deadline is not None else c_mono + 1e9
        if search_sec is not None:
            dl = min(dl, c_mono + search_sec)
        stats["chain_sec_budget"] = round(max(0.0, dl - time.monotonic()), 3) if max_evals is None else None
        marks = sorted(float(m) for m in curve)
        prev = [c_mono, None, pool.kept(), 0]

        def tick(get_best, evals):
            now = time.monotonic()
            while len(points) < len(marks) and c_mono + marks[len(points)] < now:
                points.append(CurvePoint(marks[len(points)], prev[1], prev[2], prev[3]))
            prev[:] = [now, get_best(), pool.kept(), evals]
        tk = tick if marks else None
        c0 = time.perf_counter()
        if algo == "sa":
            best, _, st = anneal(problem, None, dl, starts=starts + [(Sol.of(PRESET_J), None)], seed=seed,
                                 max_evals=max_evals, plan_pool=pool, tick=tk)
        else:
            from .lumo_ultimate import LumoUltimate
            kho = os.environ.get("LMAI_R3_KHO")   # đường dẫn kho lời giải: chỉ để đo có kho / không kho (bước 4.7)
            lu = LumoUltimate.load(kho, {"r3_kho": True}) if kho else LumoUltimate([], [])
            best, st = lu.search(problem, None, dl, starts, seed=seed, max_evals=max_evals, plan_pool=pool, tick=tk)
        search_end = time.perf_counter()
        if marks:
            stopped_early = max_evals is not None or time.monotonic() < dl - 1e-3
            if best is not None and (prev[1] is None or prev[1] is not best):
                prev[1] = best
            while len(points) < len(marks) and (stopped_early or c_mono + marks[len(points)] <= time.monotonic()):
                points.append(CurvePoint(marks[len(points)], prev[1], prev[2], prev[3]))
        if best is not None:
            labels.setdefault(id(best), label)
            built.append((label, best, search_end - c0))
            if tim_don and (c_on or f_on):
                dl_c = time.monotonic() + TIM_DON_SEC
                t_c = time.perf_counter()
                b2, _ = improve_result(best, c_on, f_on, dl_c)
                stats["chain_improve_sec"] = round(time.perf_counter() - t_c, 3)
                if b2 is not best:
                    labels.setdefault(id(b2), label + "+4.4")
                    built.append((label + "+4.4", b2, time.perf_counter() - c0))
                    pool_add_result(pool, b2)
        stats.update(search_sec=round(search_end - c0, 3), evaluations=st.evaluations)
    stats.update(pool_added=pool.added, pool_complete=pool.complete_added)
    chosen = pool.select()
    best_view = pool.best()
    plans = []
    for c in chosen:
        r = c.plan.data
        plans.append({"name": c.name, "complete": c.complete, "valid": c.plan.valid, "alternative": c.alternative,
                      "source": labels.get(id(r), label), "result": r,
                      "metrics": plan_metrics(r.problem, r.placements) if (metrics and r is not None) else None})
    best = best_view.data if best_view is not None else None
    unfit = [] if (best_view is not None and best_view.complete) else unfit_reasons(problem)
    stats["seconds"] = round(time.perf_counter() - t0, 3)
    return Solution(plans, best, unfit, built, stats, points)
