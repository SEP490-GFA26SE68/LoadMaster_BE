"""Bản `unload_check` của lmai trước khi tăng tốc (develop 6053f5bc, 04/12/2026), giữ nguyên làm bản đối chiếu cho
test_lmai_unload_fast.py. Không dùng ngoài test."""
import sys
from typing import List, Optional

from app.ml.lmai import validate as LV
from app.ml.lmai.problem import Placement, Problem
from app.ml.lmai.state import EPS
from app.ml.lmai.validate import _contacts, _finite_pos, obstacle_violation, supported


def unload_check_v0(problem: Problem, pls: List[Placement]) -> Optional[str]:
    """HC-09 cả phương án, cùng thuật toán `UnloadFeasibilityValidator` của backend (`b0f79a4`). None = dỡ được.

    - Dỡ theo thứ tự điểm giao (stop nhỏ trước); trong một điểm giao thử kiện gần cửa trước, DFS + ghi nhớ trạng thái
      không thể, tối đa MAX_SEARCH_STATES trạng thái.
    - Một kiện ra được nếu (không xoay) lọt cửa và có đường đi không chạm kiện còn lại: tới một Y nằm trong khung cửa
      và một Z ≥ Z hiện tại (giữ nguyên hoặc nâng lên cao nhất còn lọt cửa), theo một trong hai thứ tự
      "dịch ngang → nâng → kéo +X" hoặc "nâng → dịch ngang → kéo +X". Không hạ kiện xuống.
    - Bỏ một kiện ra, các kiện còn lại vẫn phải đủ đỡ và ổn định (HC-05 + HC-06).
    - Trước khi tìm: kích thước cửa hợp lệ, kiện nằm trong thùng, không chồng lấn, không phạm vật cản, phương án ban đầu
      ổn định.
    - Vật cản cố định chặn mọi đoạn di chuyển và là mặt đỡ (khi chịu tải) ở mọi trạng thái — như backend.
    """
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
    v2 = problem.physics_v2
    n = len(pls)
    stops: List[int] = []
    for p in pls:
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
        code = obstacle_violation(pls[i], obstacles)
        if code:
            return code
        a = pls[i]
        for j in range(i + 1, n):
            b = pls[j]
            if (min(a.x + a.packed_l, b.x + b.packed_l) - max(a.x, b.x) > EPS
                    and min(a.y + a.packed_w, b.y + b.packed_w) - max(a.y, b.y) > EPS
                    and min(a.z + a.packed_h, b.z + b.packed_h) - max(a.z, b.z) > EPS):
                return "INVALID_UNLOAD_DATA"
    # phương án ban đầu phải ổn định (backend: stable_remaining(initial_state))
    rho = [pk[p.package_id].support_ratio(v2) for p in pls]
    for i, p in enumerate(pls):
        if not supported(p, pls[:i] + pls[i + 1:], rho[i], obstacles):
            return "INVALID_UNLOAD_DATA"

    # Ai đỡ ai (tính trên phương án đầy đủ). Bỏ một kiện chỉ ảnh hưởng các kiện nó đỡ — tương đương kiểm lại mọi kiện
    # còn lại như backend, vì các kiện khác không mất điểm tựa nào.
    above: List[List[int]] = [[] for _ in range(n)]
    for i, p in enumerate(pls):
        _, idx = _contacts(p, pls[:i] + pls[i + 1:])
        for j in idx:
            jj = j if j < i else j + 1
            above[jj].append(i)

    def stable_after_removal(i: int, remaining: frozenset) -> bool:
        for t in above[i]:
            if t in remaining and t != i:
                if not supported(pls[t], [pls[k] for k in remaining if k not in (i, t)], rho[t], obstacles):
                    return False
        return True

    def can_extract(i: int, remaining: frozenset) -> bool:
        p = pls[i]
        x, y, z, l, w, h = p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h
        if w > door_w + EPS or h > door_h + EPS:
            return False

        def path_clear(start, end) -> bool:
            x1, y1, z1 = start
            x2, y2, z2 = end
            min_x, max_x = min(x1, x2), max(x1, x2) + l
            min_y, max_y = min(y1, y2), max(y1, y2) + w
            min_z, max_z = min(z1, z2), max(z1, z2) + h
            for o in obstacles:   # vật cản chặn mọi đoạn di chuyển (giao dương, như backend)
                if o.overlaps(min_x, min_y, min_z, max_x - min_x, max_y - min_y, max_z - min_z):
                    return False
            for j in remaining:
                if j == i:
                    continue
                o = pls[j]
                if (min(max_x, o.x + o.packed_l) - max(min_x, o.x) > EPS
                        and min(max_y, o.y + o.packed_w) - max(min_y, o.y) > EPS
                        and min(max_z, o.z + o.packed_h) - max(min_z, o.z) > EPS):
                    return False
            return True

        min_door_y, max_door_y = door_y_min, door_y_max - w
        if max_door_y < min_door_y - EPS:
            return False
        target_ys = {min_door_y, max_door_y, (min_door_y + max_door_y) / 2.0, min(max(y, min_door_y), max_door_y)}
        max_target_z = min(door_h - h, inner_h - h)
        if max_target_z < z - EPS:
            return False
        target_zs = {z, max_target_z}
        start = (x, y, z)
        for ty in sorted(target_ys):
            if ty < -EPS or ty + w > inner_w + EPS:
                continue
            for tz in sorted(target_zs):
                if tz < z - EPS or tz + h > inner_h + EPS:
                    continue
                aligned, exit_pos = (x, ty, tz), (inner_l, ty, tz)
                via_y = (x, ty, z)  # A: dịch ngang → nâng → kéo ra
                if path_clear(start, via_y) and path_clear(via_y, aligned) and path_clear(aligned, exit_pos):
                    return True
                via_z = (x, y, tz)  # B: nâng → dịch ngang → kéo ra
                if path_clear(start, via_z) and path_clear(via_z, aligned) and path_clear(aligned, exit_pos):
                    return True
        return False

    impossible = set()
    explored = [0]
    limit_hit = [False]
    sys.setrecursionlimit(max(1000, n * 4 + 100))

    def search(remaining: frozenset) -> bool:
        if not remaining:
            return True
        if remaining in impossible:
            return False
        explored[0] += 1
        if explored[0] > LV.MAX_SEARCH_STATES:
            limit_hit[0] = True
            return False
        cur = min(stops[i] for i in remaining)
        cands = sorted((i for i in remaining if stops[i] == cur), key=lambda i: pls[i].x, reverse=True)
        for i in cands:
            if not can_extract(i, remaining):
                continue
            if not stable_after_removal(i, remaining):
                continue
            if search(remaining - {i}):
                return True
            if limit_hit[0]:
                return False
        impossible.add(remaining)
        return False

    if search(frozenset(range(n))):
        return None
    return "UNLOAD_SEARCH_LIMIT_REACHED" if limit_hit[0] else ("LIFO_BLOCKED" if v2 else "MULTI_DROP_LIFO_VIOLATION")
