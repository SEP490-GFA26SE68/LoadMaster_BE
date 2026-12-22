# Chép từ LoadMaster_AI/lmai/validate.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Chấm một phương án hoàn chỉnh theo đúng luật của OptimizeService (đối chiếu `develop b0f79a4`, 25/11/2026).

- Kiểm đầu vào: xe thiếu / sai cửa hoặc 6 thông số trục → mọi phương án bị chặn (như `LoadBalanceSearch.input_violations`
  của backend; chủ dự án xác nhận 25/11 là cố ý, Q-D7).
- Kiểm từng kiện: HC-01 → HC-10 (như ConstraintEngine.check_all, tính lại từ đầu). Backend đã **bỏ** kiểm HC-09 từng
  cặp khỏi check_all (`check_multi_drop_lifo` không còn nơi gọi) → ở đây cũng bỏ; HC-09 chỉ còn ở bước dỡ cả phương án.
- Kiểm cả phương án: HC-11 trọng tâm, HC-12 tải trục, HC-09 dỡ được theo thứ tự (UnloadFeasibilityValidator: kéo
  thẳng +X, có thể dịch ngang vào khung cửa và / hoặc nâng lên trước khi kéo — P15).
OptimizeService từ chối cả phương án nếu trọng tâm, tải trục hoặc thứ tự dỡ sai — ở đây cũng tính như vậy.

Luật mới (`Problem.physics_v2`, M5 — như backend PHYSICS_RULES_V2, PR #123): ρ theo kiện (H8) ở cả kiểm từng kiện lẫn
kiểm dỡ hàng; H7 áp lực + H10 tải sàn thay HC-07 / HC-08; H11 chỉ trọng tâm ngang theo r_y; H12 mã `LIFO_BLOCKED`;
H13 thiếu kiện `must_load` → cả phương án không hợp lệ (`MUST_LOAD_UNPLACED`).
"""
from __future__ import annotations

from .deadline import check, current, scan

# Tính tầng đỡ: ở bản chép trong OptimizeService (gói `app.ml.lmai`) dùng đúng module của service; ở bản gốc
# LoadMaster_AI (gói `lmai`, chạy không có backend) dùng bản sao `lmai/support_layers.py` — giữ trùng nội dung.
if __package__.startswith("app."):
    from app.service.optimize.support_layers import support_layer_counts, package_contacts
else:
    from .support_layers import support_layer_counts, package_contacts

import sys
from dataclasses import dataclass, field
import math
from typing import Dict, List, Optional, Sequence

from .problem import Placement, Problem
from .state import EPS, SUPPORT_RATIO, center_in_hull, over_limit, union_area

MAX_SEARCH_STATES = 20000


@dataclass
class Verdict:
    valid: bool
    placement_violations: List[str] = field(default_factory=list)
    cog_ok: bool = True
    axle_ok: bool = True
    unload_ok: bool = True
    cog_x: float = 0.0  # độ lệch tỉ lệ
    cog_y: float = 0.0
    front_axle: Optional[float] = None
    rear_axle: Optional[float] = None
    input_violations: List[str] = field(default_factory=list)  # thiếu / sai cấu hình xe hay dữ liệu kiện
    unload_code: Optional[str] = None  # mã lý do khi unload_ok = False (như violation_code của backend)
    must_load_missing: List[str] = field(default_factory=list)  # H13 (luật mới): kiện must_load chưa xếp
    balance_hard: bool = True   # False dưới Review 3: cog_ok / axle_ok chỉ là số tham khảo, không phải lý do hỏng

    def reasons(self) -> List[str]:
        r = list(self.input_violations) + list(self.placement_violations[:5])
        if self.balance_hard and not self.cog_ok:
            r.append("CENTER_OF_GRAVITY_OUT_OF_RANGE")
        if self.balance_hard and not self.axle_ok:
            r.append("AXLE_LOAD_EXCEEDED")
        if not self.unload_ok:
            r.append(self.unload_code or "MULTI_DROP_LIFO_VIOLATION")
        if self.must_load_missing:
            r.append("MUST_LOAD_UNPLACED")
        return r


def _contacts(top: Placement, others: Sequence[Placement]):
    rects, idx = [], []
    for j, p in enumerate(others):
        if abs(p.z + p.packed_h - top.z) > EPS:
            continue
        x1, x2 = max(top.x, p.x), min(top.x + top.packed_l, p.x + p.packed_l)
        y1, y2 = max(top.y, p.y), min(top.y + top.packed_w, p.y + p.packed_w)
        if x2 > x1 + EPS and y2 > y1 + EPS:
            rects.append((x1, x2, y1, y2))
            idx.append(j)
    return rects, idx


def _obstacle_rects(top: Placement, obstacles: Sequence = ()) -> List[tuple]:
    """Mặt đỡ từ nóc vật cản chịu tải (như `check_support_area(obstacles=…)` của backend)."""
    rects = []
    for o in obstacles:
        if not o.load_bearing or abs(o.z + o.h - top.z) > EPS:
            continue
        x1, x2 = max(top.x, o.x), min(top.x + top.packed_l, o.x + o.l)
        y1, y2 = max(top.y, o.y), min(top.y + top.packed_w, o.y + o.w)
        if x2 > x1 + EPS and y2 > y1 + EPS:
            rects.append((x1, x2, y1, y2))
    return rects


def obstacle_violation(p: Placement, obstacles: Sequence = ()) -> Optional[str]:
    """`ConstraintEngine.check_obstacles`: chồng lên vật cản, hay tựa lên vật cản không chịu tải."""
    for o in obstacles:
        if o.overlaps(p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h):
            return "OBSTACLE_OVERLAP"
        xy = (min(p.x + p.packed_l, o.x + o.l) - max(p.x, o.x) > 0
              and min(p.y + p.packed_w, o.y + o.w) - max(p.y, o.y) > 0)
        if not o.load_bearing and xy and abs(p.z - o.z - o.h) <= EPS:
            return "NON_BEARING_SUPPORT"
    return None


def supported(p: Placement, others: Sequence[Placement], ratio: float = SUPPORT_RATIO, obstacles: Sequence = ()) -> bool:
    """HC-05 + HC-06 cho một kiện so với tập kiện còn lại (`ratio` = ρ của kiện, H8) và vật cản chịu tải."""
    if p.z <= EPS:
        return True
    rects, _ = _contacts(p, others)
    rects = rects + _obstacle_rects(p, obstacles)
    if not rects:
        return False
    if union_area(rects) / (p.packed_l * p.packed_w) < ratio - 1e-9:
        return False
    return center_in_hull(p.x + p.packed_l / 2, p.y + p.packed_w / 2, rects)


_AXLE_FIELDS = ("front_axle_x", "rear_axle_x", "front_axle_limit_kg", "rear_axle_limit_kg",
                "empty_front_axle_load_kg", "empty_rear_axle_load_kg")


def _finite_pos(x) -> bool:
    try:
        return x is not None and math.isfinite(float(x)) and float(x) > 0
    except (TypeError, ValueError):
        return False


def input_violations(problem: Problem) -> List[str]:
    """Kiểm đầu vào như `LoadBalanceSearch.input_violations` của backend (trừ kiện ghim — lmai không có).

    Có mã nào thì backend trả 0 chỗ đặt cho MỌI kiện → mọi phương án ở đây coi là không hợp lệ.
    `DOOR_CONFIG_*` được backend báo ra ngoài là `PACKAGE_CANNOT_PASS_DOOR`; ở đây giữ mã gốc cho dễ đọc.
    """
    v = problem.vehicle
    if not all(_finite_pos(getattr(v, f)) for f in ("inner_l", "inner_w", "inner_h", "max_payload_kg")):
        return ["INVALID_VEHICLE_DATA"]
    if not v.door_declared or v.door_w is None or v.door_h is None:
        return ["DOOR_CONFIG_MISSING"]
    if not (_finite_pos(v.door_w) and _finite_pos(v.door_h)):
        return ["DOOR_CONFIG_INVALID"]
    if problem.review3:   # Review 3: tải trục chỉ là số tham khảo → xe không khai (hay khai sai) trục vẫn xếp được
        return _package_input_violations(problem)
    for f in _AXLE_FIELDS:
        x = getattr(v, f)
        if x is None:
            return ["AXLE_CONFIG_MISSING"]
        try:
            if not math.isfinite(float(x)):
                return ["AXLE_CONFIG_INVALID"]
        except (TypeError, ValueError):
            return ["AXLE_CONFIG_INVALID"]
    if (v.rear_axle_x - v.front_axle_x <= 0 or v.front_axle_limit_kg <= 0 or v.rear_axle_limit_kg <= 0
            or v.empty_front_axle_load_kg < 0 or v.empty_rear_axle_load_kg < 0):
        return ["AXLE_CONFIG_INVALID"]
    return _package_input_violations(problem)


def _package_input_violations(problem: Problem) -> List[str]:
    for p in problem.packages:
        if not all(_finite_pos(x) for x in (p.l, p.w, p.h, p.weight)):
            return ["INVALID_PACKAGE_DATA"]
    return []


def final_checks(problem: Problem, pls: List[Placement], deadline=None) -> Verdict:
    deadline = current(deadline)
    check(deadline)
    v = problem.vehicle
    pk = {p.id: p for p in problem.packages}
    ver = Verdict(valid=True, balance_hard=not problem.review3)
    if not pls:
        return ver
    # Backend chặn ngay ở kiểm đầu vào, không xếp gì → phương án nào cũng không hợp lệ. Các mục dưới vẫn tính để chẩn đoán.
    ver.input_violations = input_violations(problem)
    ver.placement_violations = _package_stacking(pls, pk, list(v.obstacles or []), deadline=deadline,
                                                 layers=not problem.review3)
    check(deadline)
    tw = sum(pk[p.package_id].weight for p in pls)
    mx = sum(pk[p.package_id].weight * (p.x + p.packed_l / 2) for p in pls)
    my = sum(pk[p.package_id].weight * (p.y + p.packed_w / 2) for p in pls)
    ver.cog_x = abs(mx / tw - v.inner_l / 2) / v.inner_l
    ver.cog_y = abs(my / tw - v.inner_w / 2) / v.inner_w
    if problem.physics_v2:   # H11: chỉ trọng tâm ngang (chiều dọc do tải trục lo)
        ver.cog_ok = ver.cog_y <= v.cog_limit_y + EPS
    else:
        ver.cog_ok = ver.cog_x <= v.max_cog_offset_ratio + EPS and ver.cog_y <= v.max_cog_offset_ratio + EPS
    if v.axles_usable:
        wb = v.rear_axle_x - v.front_axle_x
        rear = (mx - tw * v.front_axle_x) / wb
        front = tw - rear
        ver.front_axle = v.empty_front_axle_load_kg + front
        ver.rear_axle = v.empty_rear_axle_load_kg + rear
        ver.axle_ok = (ver.front_axle <= v.front_axle_limit_kg + EPS and ver.rear_axle <= v.rear_axle_limit_kg + EPS
                       and ver.front_axle >= -EPS and ver.rear_axle >= -EPS)
    ver.unload_code = unload_check(problem, pls, deadline=deadline)
    ver.unload_ok = ver.unload_code is None
    if problem.v2_rules:   # H13 (Review 3 bỏ kiện bắt buộc)
        placed = {p.package_id for p in pls}
        ver.must_load_missing = [p.id for p in problem.packages if p.must_load and p.id not in placed]
    # Review 3: trọng tâm và tải trục vẫn tính, vẫn trả ra, nhưng không còn là điều kiện hợp lệ
    balance_ok = (ver.cog_ok and ver.axle_ok) if ver.balance_hard else True
    ver.valid = (not ver.input_violations and not ver.placement_violations and balance_ok and ver.unload_ok
                 and not ver.must_load_missing)
    check(deadline)
    return ver


def unload_feasible(problem: Problem, pls: List[Placement]) -> bool:
    return unload_check(problem, pls) is None


def unload_check(problem: Problem, pls: List[Placement], deadline=None, order: Optional[List[int]] = None) -> Optional[str]:
    """HC-09 cả phương án, cùng thuật toán `UnloadFeasibilityValidator` của backend (`b0f79a4`). None = dỡ được.

    `order` (Review 3 giai đoạn 3, chỉ ĐỌC RA, không đổi kết luận): danh sách rỗng → khi dỡ được, được điền chỉ số kiện
    (trong `pls`) theo đúng trình tự dỡ mà phép tìm này tìm ra.

    - Dỡ theo thứ tự điểm giao (stop nhỏ trước); trong một điểm giao thử kiện gần cửa trước: tham lam không quay lui
      trước, bế tắc thì DFS + ghi nhớ trạng thái không thể, tối đa MAX_SEARCH_STATES trạng thái.
    - Kiện không ra được cửa ngay cả khi trong xe chỉ còn nó (vật cản / khung cửa chặn) → không dỡ được, trả mã LIFO ngay.
    - Một kiện ra được nếu (không xoay) lọt cửa và có đường đi không chạm kiện còn lại: tới một Y nằm trong khung cửa
      và một Z ≥ Z hiện tại (giữ nguyên hoặc nâng lên cao nhất còn lọt cửa), theo một trong hai thứ tự
      "dịch ngang → nâng → kéo +X" hoặc "nâng → dịch ngang → kéo +X". Không hạ kiện xuống.
    - Bỏ một kiện ra, các kiện còn lại vẫn phải đủ đỡ và ổn định (HC-05 + HC-06).
    - Trước khi tìm: kích thước cửa hợp lệ, kiện nằm trong thùng, không chồng lấn, không phạm vật cản, phương án ban đầu
      ổn định.
    - Vật cản cố định chặn mọi đoạn di chuyển và là mặt đỡ (khi chịu tải) ở mọi trạng thái — như backend.
    """
    deadline = current(deadline)
    check(deadline)
    v = problem.vehicle
    if not pls:
        return None
    if v.door_w is None or v.door_h is None or not (_finite_pos(v.door_w) and _finite_pos(v.door_h)):
        return "INVALID_UNLOAD_DATA"
    inner_l, inner_w, inner_h = float(v.inner_l), float(v.inner_w), float(v.inner_h)
    door_w, door_h = float(v.door_w), float(v.door_h)
    if door_w > inner_w + EPS or door_h > inner_h + EPS:
        return "INVALID_UNLOAD_DATA"
    door_y_min = (inner_w - door_w) / 2.0
    door_y_max = door_y_min + door_w
    pk = {p.id: p for p in problem.packages}
    v2 = problem.v2_rules
    n = len(pls)
    stops: List[int] = []
    for p in pls:
        check(deadline)
        pkg = pk.get(p.package_id)
        if pkg is None or pkg.stop_index is None or int(pkg.stop_index) < 1:
            return "INVALID_UNLOAD_DATA"
        stops.append(int(pkg.stop_index))
        if (p.packed_l <= 0 or p.packed_w <= 0 or p.packed_h <= 0 or p.x < -EPS or p.y < -EPS or p.z < -EPS
                or p.x + p.packed_l > inner_l + EPS or p.y + p.packed_w > inner_w + EPS
                or p.z + p.packed_h > inner_h + EPS):
            return "INVALID_UNLOAD_DATA"
    if len({p.package_id for p in pls}) != n:
        return "INVALID_UNLOAD_DATA"
    obstacles = list(v.obstacles or [])
    for i in range(n):
        check(deadline)
        code = obstacle_violation(pls[i], obstacles)
        if code:
            return code
        a = pls[i]
        for j in range(i + 1, n):
            check(deadline)
            b = pls[j]
            if (min(a.x + a.packed_l, b.x + b.packed_l) - max(a.x, b.x) > EPS
                    and min(a.y + a.packed_w, b.y + b.packed_w) - max(a.y, b.y) > EPS
                    and min(a.z + a.packed_h, b.z + b.packed_h) - max(a.z, b.z) > EPS):
                return "INVALID_UNLOAD_DATA"
    # phương án ban đầu phải ổn định (backend: stable_remaining(initial_state))
    rho = [pk[p.package_id].support_ratio(v2) for p in pls]
    for i, p in enumerate(pls):
        check(deadline)
        if not supported(p, pls[:i] + pls[i + 1:], rho[i], obstacles):
            return "INVALID_UNLOAD_DATA"

    # Ai đỡ ai (tính trên phương án đầy đủ). Bỏ một kiện chỉ ảnh hưởng các kiện nó đỡ — tương đương kiểm lại mọi kiện
    # còn lại như backend, vì các kiện khác không mất điểm tựa nào.
    above: List[List[int]] = [[] for _ in range(n)]
    for i, p in enumerate(pls):
        check(deadline)
        _, idx = _contacts(p, pls[:i] + pls[i + 1:])
        for j in idx:
            check(deadline)
            jj = j if j < i else j + 1
            above[jj].append(i)

    def stable_after_removal(i: int, remaining: frozenset) -> bool:
        check(deadline)
        for t in above[i]:
            check(deadline)
            if t in remaining and t != i:
                if not supported(pls[t], [pls[k] for k in remaining if k not in (i, t)], rho[t], obstacles):
                    return False
        return True

    # Đường ra của từng kiện (04/12/2026, như UnloadFeasibilityValidator backend PR #172; trước đây path_clear so tuần
    # tự với mọi kiện còn lại ở mỗi trạng thái của DFS — có phương án mất 24 s một lần kiểm, làm job Lumo Ultimate vượt
    # 60 s). Một đoạn đường (bao quét của kiện khi tịnh tiến) chạm kiện j hay vật cản chỉ phụ thuộc hình học, không phụ
    # thuộc trạng thái tìm kiếm → mỗi đoạn chỉ so một lần (cùng công thức và EPS), ra tập kiện chặn dạng bitmask; ở mỗi
    # trạng thái chỉ còn AND bit với tập kiện còn trong xe. Đoạn tính khi cần, đúng thứ tự và cách dừng sớm như cũ.
    bit = [1 << i for i in range(n)]
    segment_cache: Dict[tuple, Optional[int]] = {}
    route_cache: Dict[int, tuple] = {}
    route_masks: Dict[tuple, Optional[int]] = {}

    def mask_of(indices) -> int:
        check(deadline)
        m = 0
        for i in indices:
            check(deadline)
            m |= bit[i]
        return m

    def blockers(i: int, start, end, l: float, w: float, h: float) -> Optional[int]:
        """Bitmask các kiện (khác i) chạm đoạn start → end; None khi đoạn chạm vật cản cố định."""
        check(deadline)
        key = (i, start, end)
        if key in segment_cache:
            return segment_cache[key]
        x1, y1, z1 = start
        x2, y2, z2 = end
        min_x, max_x = min(x1, x2), max(x1, x2) + l
        min_y, max_y = min(y1, y2), max(y1, y2) + w
        min_z, max_z = min(z1, z2), max(z1, z2) + h
        res: Optional[int] = 0
        for o in obstacles:   # vật cản chặn mọi đoạn di chuyển (giao dương, như backend)
            check(deadline)
            if o.overlaps(min_x, min_y, min_z, max_x - min_x, max_y - min_y, max_z - min_z):
                res = None
                break
        if res is not None:
            for j, o in enumerate(pls):
                check(deadline)
                if j == i or o.x + o.packed_l <= min_x:   # mép sau không qua min_x: giao theo X ≤ 0, không thể chạm
                    continue
                if (min(max_x, o.x + o.packed_l) - max(min_x, o.x) > EPS
                        and min(max_y, o.y + o.packed_w) - max(min_y, o.y) > EPS
                        and min(max_z, o.z + o.packed_h) - max(min_z, o.z) > EPS):
                    res |= bit[j]
        segment_cache[key] = res
        return res

    def routes(i: int) -> tuple:
        """(l, w, h, các lộ trình ra cửa): mỗi lộ trình ba đoạn (start, end), cùng đích và thứ tự thử như trước."""
        check(deadline)
        if i in route_cache:
            return route_cache[i]
        p = pls[i]
        x, y, z, l, w, h = p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h
        out: List[tuple] = []
        route_cache[i] = (l, w, h, out)
        if w > door_w + EPS or h > door_h + EPS:
            return route_cache[i]
        min_door_y, max_door_y = door_y_min, door_y_max - w
        if max_door_y < min_door_y - EPS:
            return route_cache[i]
        target_ys = {min_door_y, max_door_y, (min_door_y + max_door_y) / 2.0, min(max(y, min_door_y), max_door_y)}
        max_target_z = min(door_h - h, inner_h - h)
        if max_target_z < z - EPS:
            return route_cache[i]
        target_zs = {z, max_target_z}
        start = (x, y, z)
        for ty in sorted(target_ys):
            check(deadline)
            if ty < -EPS or ty + w > inner_w + EPS:
                continue
            for tz in sorted(target_zs):
                check(deadline)
                if tz < z - EPS or tz + h > inner_h + EPS:
                    continue
                aligned, exit_pos = (x, ty, tz), (inner_l, ty, tz)
                # A: dịch ngang → nâng → kéo ra; B: nâng → dịch ngang → kéo ra
                for via in ((x, ty, z), (x, y, tz)):
                    check(deadline)
                    out.append(((start, via), (via, aligned), (aligned, exit_pos)))
        return route_cache[i]

    def can_extract(i: int, remaining_mask: int) -> bool:
        check(deadline)
        l, w, h, paths = routes(i)
        for k, segments in enumerate(paths):
            check(deadline)
            key = (i, k)
            if key in route_masks:   # đã tính đủ ba đoạn: None = chạm vật cản
                m = route_masks[key]
                if m is not None and not (m & remaining_mask):
                    return True
                continue
            m: Optional[int] = 0
            clear = True
            for a, b in segments:
                check(deadline)
                seg = blockers(i, a, b, l, w, h)
                if seg is None:
                    m = None
                    break
                m |= seg
                if seg & remaining_mask:
                    clear = False
                    break
            if m is None:
                route_masks[key] = None
            elif clear:
                route_masks[key] = m
                return True
        return False

    lifo_code = "LIFO_BLOCKED" if v2 else "MULTI_DROP_LIFO_VIOLATION"
    # Loại sớm kiện bị chặn vĩnh viễn: thử lấy từng kiện ra khi trong xe chỉ còn chính nó (vật cản và khung cửa vẫn còn).
    # Bớt kiện chỉ làm đường thoáng hơn, nên kiện rớt ở đây thì rớt ở mọi trạng thái → không có trình tự dỡ nào.
    for i in range(n):
        check(deadline)
        if not can_extract(i, bit[i]):
            return lifo_code

    def candidates(remaining: frozenset) -> List[int]:
        check(deadline)
        cur = min(stops[i] for i in remaining)
        return sorted((i for i in remaining if stops[i] == cur), key=lambda i: pls[i].x, reverse=True)

    def greedy() -> bool:
        """Mỗi điểm giao lấy kiện gần cửa nhất dỡ được, không quay lui — đúng nhánh DFS đi đầu tiên (đi hết thì DFS
        cũng trả dỡ được sau đúng n trạng thái). Bế tắc → False, chạy DFS như cũ."""
        check(deadline)
        remaining = frozenset(range(n))
        seq: List[int] = []
        while remaining:
            check(deadline)
            mask = mask_of(remaining)
            for i in candidates(remaining):
                check(deadline)
                if can_extract(i, mask) and stable_after_removal(i, remaining):
                    remaining = remaining - {i}
                    seq.append(i)
                    break
            else:
                return False
        if order is not None:
            order[:] = seq
        return True

    if n <= MAX_SEARCH_STATES and greedy():
        return None

    impossible = set()
    explored = [0]
    limit_hit = [False]
    sys.setrecursionlimit(max(1000, n * 4 + 100))

    def search(remaining: frozenset) -> bool:
        check(deadline)
        if not remaining:
            return True
        if remaining in impossible:
            return False
        explored[0] += 1
        if explored[0] > MAX_SEARCH_STATES:
            limit_hit[0] = True
            return False
        mask = mask_of(remaining)
        for i in candidates(remaining):
            check(deadline)
            if not can_extract(i, mask):
                continue
            if not stable_after_removal(i, remaining):
                continue
            if search(remaining - {i}):
                path.append(i)
                return True
            if limit_hit[0]:
                return False
        impossible.add(remaining)
        return False

    path: List[int] = []   # trình tự dỡ, ghi ngược (từ kiện dỡ cuối)
    if search(frozenset(range(n))):
        if order is not None:
            order[:] = path[::-1]
        return None
    return "UNLOAD_SEARCH_LIMIT_REACHED" if limit_hit[0] else lifo_code


def placement_violations(problem: Problem, pls: List[Placement]) -> List[str]:
    """Kiểm lại từng kiện như ConstraintEngine.check_all khi lần lượt thêm vào (không cần bản gốc)."""
    v = problem.vehicle
    pk = {p.id: p for p in problem.packages}
    out: List[str] = []
    placed: List[Placement] = []
    total_w = 0.0
    for p in pls:
        pkg = pk[p.package_id]
        tag = f"{p.package_id}:"
        if (p.x < -EPS or p.y < -EPS or p.z < -EPS or p.x + p.packed_l > v.inner_l + EPS
                or p.y + p.packed_w > v.inner_w + EPS or p.z + p.packed_h > v.inner_h + EPS):
            out.append(tag + "BOUNDARY_VIOLATION")
        for o in placed:
            if not (p.x + p.packed_l <= o.x + EPS or o.x + o.packed_l <= p.x + EPS or p.y + p.packed_w <= o.y + EPS
                    or o.y + o.packed_w <= p.y + EPS or p.z + p.packed_h <= o.z + EPS or o.z + o.packed_h <= p.z + EPS):
                out.append(tag + "NON_OVERLAP_VIOLATION")
                break
        total_w += pkg.weight
        if total_w > v.max_payload_kg + EPS:
            out.append(tag + "PAYLOAD_EXCEEDED")
        if p.packed_w > v.door_w + EPS or p.packed_h > v.door_h + EPS:
            out.append(tag + "PACKAGE_CANNOT_PASS_DOOR")
        if int(p.rotation_type) not in pkg.rotations():
            out.append(tag + "ORIENTATION_NOT_ALLOWED")
        if tuple(round(t, 4) for t in pkg.dims(int(p.rotation_type))) != (round(p.packed_l, 4), round(p.packed_w, 4), round(p.packed_h, 4)):
            out.append(tag + "ORIENTATION_DIMENSION_MISMATCH")
        obstacles = list(v.obstacles or [])
        code = obstacle_violation(p, obstacles)
        if code:
            out.append(tag + code)
        if not supported(p, placed, pkg.support_ratio(problem.v2_rules), obstacles):
            out.append(tag + "INSUFFICIENT_SUPPORT_OR_STABILITY")
        # HC-09 từng cặp: backend đã bỏ khỏi check_all (chỉ còn bước dỡ cả phương án, xem unload_check)
        placed.append(p)
    # HC-07 + HC-08 (luật mới: H7 + H10): tải chỉ tăng khi thêm kiện, nên kiểm một lần trên phương án cuối là đủ
    obstacles = list(v.obstacles or [])
    out.extend("PLAN:" + c for c in _package_stacking(placed, pk, obstacles, layers=not problem.review3))
    if problem.v2_rules:
        q = v.floor_load_capacity_kg_m2
        out.extend("PLAN:" + c for c in _pressure_and_floor(placed, pk, None if q is None else float(q), obstacles))
    else:
        out.extend("PLAN:" + c for c in _stack_and_fragile(placed, pk, obstacles, problem.review3))
    return out


def _obstacle_area(top: Placement, obstacles: Sequence) -> float:
    """Diện tích đáy tựa lên vật cản chịu tải: có trong tổng diện tích chia tải, vật cản gánh phần đó (như backend)."""
    return sum((r[1] - r[0]) * (r[3] - r[2]) for r in _obstacle_rects(top, obstacles))


def _transfer(placed: List[Placement], pk: Dict, obstacles: Sequence = (), deadline=None):
    """Truyền tải từ trên xuống như `ConstraintEngine.check_stacking`: (tải nhận kg, diện tích mặt trên đang chịu tải
    cm², lỗi). Lỗi = "INVALID_STACKING_DATA" khi có kiện treo (không có kiện hay vật cản chịu tải đỡ trực tiếp)."""
    check(deadline)
    n = len(placed)
    recv, area = [0.0] * n, [0.0] * n
    for i in scan(sorted(range(n), key=lambda k: placed[k].z, reverse=True), deadline):
        if placed[i].z <= EPS:
            continue
        rects, idx = _contacts(placed[i], placed[:i] + placed[i + 1:])
        sups = [((j if j < i else j + 1), (r[1] - r[0]) * (r[3] - r[2])) for r, j in zip(rects, idx)]
        oa = _obstacle_area(placed[i], obstacles)
        if not sups and oa <= 0:
            return recv, area, "INVALID_STACKING_DATA"
        load = pk[placed[i].package_id].weight + recv[i]
        tot = sum(a for _, a in sups) + oa
        for j, a in scan(sups, deadline):
            recv[j] += load * a / tot
            area[j] += a
    return recv, area, None


def _package_stacking(placed: List[Placement], pk: Dict, obstacles: Sequence = (), deadline=None,
                      layers: bool = True) -> List[str]:
    recv, area, err = _transfer(placed, pk, obstacles, deadline=deadline)
    if err:
        return [err]
    for i, p in scan(enumerate(placed), deadline):
        pkg = pk[p.package_id]
        if pkg.stackable is False and area[i] > EPS:
            return ["PACKAGE_NOT_STACKABLE"]
        if pkg.max_top_load_kg is not None and recv[i] > pkg.max_top_load_kg + EPS:
            return ["PACKAGE_TOP_LOAD_EXCEEDED"]
    if layers and any(pkg.max_layers is not None for pkg in pk.values()):   # Review 3 bỏ luật số tầng
        boxes = [(p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h) for p in placed]
        graph = [[(j, a) for j, a in package_contacts(box, boxes, EPS) if j != i]
                 for i, box in enumerate(boxes)]
        try:
            layers = support_layer_counts(graph)
        except ValueError:
            return ["INVALID_STACKING_DATA"]
        if any(pk[p.package_id].max_layers is not None and layers[i] > pk[p.package_id].max_layers
               for i, p in enumerate(placed)):
            return ["MAX_LAYERS_EXCEEDED"]
    return []


def _pressure_and_floor(placed: List[Placement], pk: Dict, q: Optional[float], obstacles: Sequence = ()) -> List[str]:
    """H7 + H10 trên cả phương án (như `ConstraintEngine._check_pressure`)."""
    recv, area, err = _transfer(placed, pk, obstacles)
    if err:
        return [err]
    for i, p in enumerate(placed):
        if recv[i] <= EPS:
            continue
        sig = pk[p.package_id].sigma
        if sig is None or over_limit(recv[i] / (area[i] / 1e4), sig):
            return ["STACK_PRESSURE_EXCEEDED"]
    if q is not None:
        for i, p in enumerate(placed):
            if p.z <= EPS and over_limit((pk[p.package_id].weight + recv[i]) / (p.packed_l * p.packed_w / 1e4), q):
                return ["FLOOR_LOAD_EXCEEDED"]
    return []


def _stack_and_fragile(placed: List[Placement], pk: Dict, obstacles: Sequence = (), review3: bool = False) -> List[str]:
    """Luật kg: không truyền tải xuống kiện dễ vỡ, tải nhận được không quá tải khai. Review 3: `r3_fragile`,
    `r3_stack_limit` (không khai = không giới hạn); đường cũ: không khai = 0."""
    n = len(placed)
    sups: List[List[tuple]] = []
    for i, p in enumerate(placed):
        rects, idx = _contacts(p, placed[:i] + placed[i + 1:])
        sups.append([((j if j < i else j + 1), (r[1] - r[0]) * (r[3] - r[2])) for r, j in zip(rects, idx)])
    errs: List[str] = []
    # dễ vỡ: không kiện nào truyền tải (trực tiếp/gián tiếp) xuống kiện dễ vỡ
    for i in range(n):
        seen, st = set(), [j for j, _ in sups[i]]
        while st:
            j = st.pop()
            if j in seen:
                continue
            seen.add(j)
            under = pk[placed[j].package_id]
            if under.r3_fragile if review3 else under.fragile:
                errs.append("FRAGILITY_VIOLATION")
                st = []
                break
            st.extend(k for k, _ in sups[j])
        if errs:
            break
    recv = [0.0] * n
    for i in sorted(range(n), key=lambda k: placed[k].z, reverse=True):
        if placed[i].z <= EPS:
            continue
        oa = _obstacle_area(placed[i], obstacles)
        if not sups[i] and oa <= 0:
            errs.append("INVALID_STACKING_DATA")
            break
        load = pk[placed[i].package_id].weight + recv[i]
        tot = sum(a for _, a in sups[i]) + oa
        for j, a in sups[i]:
            recv[j] += load * a / tot
    for i in range(n):
        pkg = pk[placed[i].package_id]
        lim = pkg.r3_stack_limit if review3 else float(pkg.max_stack_weight_kg or 0.0)
        if recv[i] > lim + EPS:
            errs.append("STACKING_WEIGHT_EXCEEDED")
            break
    return errs
