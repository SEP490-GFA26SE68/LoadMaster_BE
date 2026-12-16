"""
Xếp nốt kiện bị bỏ vì hết giờ (07/12/2026).

Trước đây: bộ dựng hết giờ (hay phương án của bộ dựng lmai bị bỏ vì bước kiểm chưa xong) thì mọi kiện chưa kịp xét nằm ở
`unplaced` với mã OPTIMIZATION_TIME_LIMIT_REACHED, dù thùng còn rất nhiều chỗ (chuyến 500 kiện giống nhau: 136 / 500 kiện,
thể tích 6 %). Giờ, trước bước chọn phương án, cách xếp có nhiều kiện nhất mà còn kiện bị bỏ vì hết giờ được xếp nốt bằng
một lượt tham lam nhanh, rồi kiểm lại toàn bộ như mọi cách xếp:

  - Chỉ kiện mang mã hết giờ; kiện bị bỏ vì lý do khác (vượt tải, không lọt cửa, …) đã được xét và giữ nguyên lý do.
  - Điểm đặt: Extreme Points của các kiện đã xếp + đầu và giữa mỗi vùng điểm giao; trong vùng điểm giao của kiện trước,
    rồi tới cả thùng (như bộ dựng cũ); thấp trước, gần giữa vùng theo X trước (giữ trọng tâm). Kiện của điểm giao sau xếp
    trước (vùng sâu trước).
  - Mỗi chỗ đặt: biên thùng + chồng lấn (numpy), luật thứ tự dỡ từng cặp với kiện đã xếp (HC-09 dạng hình học), rồi
    đủ ConstraintEngine.check_all (vật cản, cửa, hướng xoay, chỗ đỡ, ổn định, tải đè H7 / tải sàn H10, tải trọng). Chỗ
    đầu tiên qua được chọn — không chấm điểm mọi chỗ.
  - Kiểm cuối trên cả phương án: trọng tâm (HC-11), tải trục (HC-12), trình tự dỡ thật (UnloadFeasibilityValidator).
    Không qua (hay hết giờ kiểm) thì bỏ phần xếp nốt, giữ cách xếp gốc — fail-closed như mọi bước khác.

Thời gian: từ lúc gọi tới `end` (hạn của job + OPTIMIZATION_FILL_GRACE_SEC); dừng đặt kiện sớm hơn để còn thời gian kiểm.
"""
from __future__ import annotations

import logging
import time
from typing import Optional

from app.dto.optimization.engine.engine_response import EngineOptimizationResponse, PlacementData, UnplacedData
from app.dto.optimization.engine.problem_request import ProblemRequest
from app.dto.optimization.engine.rotation_contract import orientations
from app.service.optimize.build_order import review3_build_key
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.stop_zone_calculator import StopZoneCalculator
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator

logger = logging.getLogger(__name__)

TIME_CODES = frozenset({"OPTIMIZATION_TIME_LIMIT_REACHED", "UNLOAD_TIME_LIMIT_REACHED"})
EPS = 1e-4
# Phần thời gian (của khoảng còn lại) giữ cho bước kiểm cuối, không dưới CHECK_MIN_SEC.
CHECK_SHARE = 0.5
CHECK_MIN_SEC = 1.5


def time_limited(result: EngineOptimizationResponse) -> list[UnplacedData]:
    """Kiện bị bỏ chỉ vì hết giờ."""
    return [u for u in result.unplaced if TIME_CODES & set(u.violated_constraints or [])]


def _lifo_pair_ok(np, arr, stops, count: int, box, stop: int) -> bool:
    """Luật HC-09 hình học (cùng điều kiện với ConstraintEngine.check_multi_drop_lifo) giữa kiện mới và mọi kiện đã xếp:
    kiện giao sau không chắn hành lang YZ phía cửa của kiện giao trước, không nằm ngay trên kiện giao trước."""
    if not count:
        return True
    x0, y0, z0, x1, y1, z1 = box
    ax0, ay0, az0, ax1, ay1, az1 = (arr[k][:count] for k in range(6))
    st = stops[:count]
    other = st != stop
    if not other.any():
        return True
    oy = np.minimum(y1, ay1) - np.maximum(y0, ay0)
    oz = np.minimum(z1, az1) - np.maximum(z0, az0)
    ox = np.minimum(x1, ax1) - np.maximum(x0, ax0)
    new_late = st < stop   # kiện mới giao sau kiện đã xếp
    new_early = st > stop
    # A. Kiện giao sau ở phía cửa, cùng hành lang YZ.
    corridor = (oy > EPS) & (oz > EPS)
    if (corridor & new_late & (x0 >= ax1 - EPS)).any():
        return False
    if (corridor & new_early & (ax0 >= x1 - EPS)).any():
        return False
    # B. Kiện giao sau nằm ngay trên kiện giao trước.
    flat = (ox > EPS) & (oy > EPS)
    if (flat & new_late & (np.abs(z0 - az1) <= EPS)).any():
        return False
    if (flat & new_early & (np.abs(az0 - z1) <= EPS)).any():
        return False
    return True


def _points_around(p) -> list[tuple[float, float, float]]:
    """Extreme Points của một kiện (phía cửa, bên phải, trên) cộng điểm đối xứng phía vách trước và bên trái (cùng kích
    thước kiện đó) — để lớp kiện mọc đều hai phía quanh giữa vùng / giữa thùng thay vì chỉ một phía."""
    points = [
        (p.x + p.packed_l, p.y, p.z),
        (p.x, p.y + p.packed_w, p.z),
        (p.x, p.y, p.z + p.packed_h),
        (p.x + p.packed_l, p.y + p.packed_w, p.z),
        (p.x - p.packed_l, p.y, p.z),
        (p.x, p.y - p.packed_w, p.z),
    ]
    return [pt for pt in points if pt[0] >= -EPS and pt[1] >= -EPS]


def fill_remaining(
    problem: ProblemRequest,
    result: EngineOptimizationResponse,
    client,
    end: float,
) -> Optional[EngineOptimizationResponse]:
    """Cách xếp `result` cộng các kiện bị bỏ vì hết giờ xếp nốt được; None khi không thêm được kiện nào hoặc kiểm cuối
    không qua. `client`: OptimizationClient (vùng điểm giao, chỉ số). `end`: time.monotonic() phải xong."""
    import numpy as np

    targets = time_limited(result)
    started = time.monotonic()
    if not targets or started >= end:
        return None
    vt = problem.vehicle
    packages_map = {str(p.id): p for p in problem.packages}
    _, zone_res, package_stop = client._stop_groups(problem)
    zone_of = {str(z.stop_id): (float(z.zone_start_x), float(z.zone_end_x)) for z in zone_res.zones}
    place_end = end - max(CHECK_MIN_SEC, CHECK_SHARE * (end - started))
    # Trình tự dỡ (UnloadFeasibilityValidator) chỉ nâng kiện lên rồi kéo ra qua cửa: kiện có mặt trên cao hơn mép trên cửa
    # không bao giờ ra được, nên không đặt ở đó (cửa không khai: bước kiểm cuối sẽ từ chối như mọi cách xếp).
    door_top = float(vt.door_h) if vt.door_h else float(vt.inner_h)

    placements: list[PlacementData] = sorted(result.placements, key=lambda p: p.step_sequence)
    total = len(placements) + len(targets)
    arr = np.zeros((6, total))
    stops = np.zeros(total, dtype=np.int64)
    weight = 0.0
    for i, p in enumerate(placements):
        arr[:, i] = (p.x, p.y, p.z, p.x + p.packed_l, p.y + p.packed_w, p.z + p.packed_h)
        stops[i] = int(packages_map[str(p.package_id)].stop_index)
        weight += float(packages_map[str(p.package_id)].weight)
    count = len(placements)

    eps_set = {(0.0, 0.0, 0.0)}
    # Không chia vùng theo điểm giao (Review 3, _stop_groups trả zones rỗng): đầu và giữa của cả thùng — đúng hai điểm
    # mà khung cả thùng của bộ dựng EP từng cho ở đây.
    bays = list(zone_of.values()) or [(0.0, float(vt.inner_l))]
    for start_x, end_x in bays:
        # Đầu và giữa mỗi vùng (như điểm khởi đầu của bộ dựng cũ).
        eps_set.add((start_x, 0.0, 0.0))
        eps_set.add(((start_x + end_x) / 2.0, 0.0, 0.0))
    for p in placements:
        eps_set.update(_points_around(p))

    def inside(point, upto: int) -> bool:
        x, y, z = point
        a = arr[:, :upto]
        return bool(((a[0] - EPS < x) & (x < a[3] - EPS) & (a[1] - EPS < y) & (y < a[4] - EPS)
                     & (a[2] - EPS < z) & (z < a[5] - EPS)).any())

    points = sorted(pt for pt in eps_set if not inside(pt, count))
    context = {"vehicle": vt, "existing_placements": placements, "packages_map": packages_map,
               "check_cog": False, "check_axle": False}
    blocked: set[tuple] = set()   # (điểm, kích thước) đã chồng lấn / ra ngoài thùng: còn đúng khi xếp thêm kiện
    added: list[str] = []
    last_codes: dict[str, tuple[str, list[str]]] = {}   # kiện đã xét lại mà không đặt được: lý do thật

    order = sorted(
        (packages_map[str(u.package_id)] for u in targets),
        key=(review3_build_key if ConstraintEngine.review3()
             else lambda p: (-int(p.stop_index), -(p.l * p.w * p.h), -float(p.weight), str(p.id))),
    )
    timed_out = False
    for pkg in order:
        if time.monotonic() >= place_end:
            timed_out = True
            break
        key = str(pkg.id)
        if vt.max_payload_kg > 0 and weight + float(pkg.weight) > vt.max_payload_kg + EPS:
            last_codes[key] = ("OVER_WEIGHT", ["WEIGHT_LIMIT_EXCEEDED"])
            continue
        stop = int(pkg.stop_index)
        # Review 3: không vùng theo điểm giao — xếp nốt trên cả thùng.
        zone = None if ConstraintEngine.review3() else zone_of.get(str(package_stop.get(key)))
        dims = [o for o in orientations(pkg)]
        # Trong vùng điểm giao trước, rồi cả thùng; trong mỗi phần: thấp trước (xếp kín từng lớp), gần giữa vùng theo X
        # trước (trọng tâm dọc giữ quanh giữa vùng — xếp sâu trước dồn cả lượt về vách trước, trọng tâm ra ngoài HC-11),
        # rồi gần giữa thùng theo Y (trọng tâm ngang).
        lo, hi = zone if zone else (0.0, float(vt.inner_l))
        mid = (lo + hi) / 2.0
        # Giữa thùng theo Y cho kiện ở hướng đầu tiên (trọng tâm ngang, H11): thêm điểm đặt kiện ngay giữa vùng / giữa thùng.
        y_mid = (float(vt.inner_w) - dims[0][1]) / 2.0 if dims else 0.0
        for seed in ((lo, y_mid, 0.0), (mid, y_mid, 0.0)):
            if seed not in eps_set and not inside(seed, count):
                eps_set.add(seed)
                points.append(seed)
        ranked = sorted(points, key=lambda pt: (not (lo - EPS <= pt[0] < hi - EPS), pt[2], abs(pt[0] - mid),
                                                abs(pt[1] - y_mid), pt[1], pt[0]))
        chosen = None
        codes: list[str] = [] if dims else ["ORIENTATION_NOT_ALLOWED"]
        for pt in ranked:
            if time.monotonic() >= place_end:
                timed_out = True
                break
            px, py, pz = pt
            for ol, ow, oh, rot in dims:
                if (pt, ol, ow, oh) in blocked:
                    continue
                if (px + ol > vt.inner_l + EPS or py + ow > vt.inner_w + EPS or pz + oh > vt.inner_h + EPS
                        or pz + oh > door_top + EPS):
                    blocked.add((pt, ol, ow, oh))
                    continue
                a = arr[:, :count]
                if count and bool(((px < a[3] - EPS) & (a[0] < px + ol - EPS) & (py < a[4] - EPS)
                                   & (a[1] < py + ow - EPS) & (pz < a[5] - EPS) & (a[2] < pz + oh - EPS)).any()):
                    blocked.add((pt, ol, ow, oh))
                    continue
                if pz > EPS and not vt.obstacles and not (count and bool(
                        ((np.abs(a[5] - pz) <= EPS) & (px < a[3] - EPS) & (a[0] < px + ol - EPS)
                         & (py < a[4] - EPS) & (a[1] < py + ow - EPS)).any())):
                    continue   # lơ lửng: không kiện nào có mặt trên chạm đáy (check_all cũng sẽ từ chối)
                box = (px, py, pz, px + ol, py + ow, pz + oh)
                if not _lifo_pair_ok(np, arr, stops, count, box, stop):
                    codes = ["LIFO_BLOCKED" if ConstraintEngine.physics_v2() else "MULTI_DROP_LIFO_VIOLATION"]
                    continue
                candidate = PlacementData(
                    package_id=pkg.id, x=px, y=py, z=pz, packed_l=ol, packed_w=ow, packed_h=oh,
                    rotation_type=rot, step_sequence=count + 1, stop_zone_id=package_stop.get(key),
                )
                violations = ConstraintEngine.check_all(candidate, context)
                if violations:
                    codes = [v.violation_code for v in violations]
                    continue
                chosen = candidate
                break
            if chosen is not None:
                break
        if timed_out:
            break
        if chosen is None:
            last_codes[key] = ("CONSTRAINT_VIOLATED", codes or ["NO_FEASIBLE_SPACE"])
            continue
        placements.append(chosen)
        arr[:, count] = (chosen.x, chosen.y, chosen.z, chosen.x + chosen.packed_l, chosen.y + chosen.packed_w,
                         chosen.z + chosen.packed_h)
        stops[count] = stop
        count += 1
        weight += float(pkg.weight)
        added.append(key)
        fresh = [pt for pt in _points_around(chosen) if pt not in eps_set]
        eps_set.update(fresh)
        points = [pt for pt in points + fresh if not inside(pt, count)]

    if not added:
        logger.info("fill: không xếp thêm được kiện nào (%d kiện hết giờ)", len(targets))
        return None
    if time.monotonic() >= end:
        return None
    # Review 3 (PACKING_REVIEW3): trọng tâm / tải trục chỉ là số tham khảo, không chặn phần xếp nốt.
    for check in ((ConstraintEngine.check_cog, ConstraintEngine.check_axle_load)
                  if ConstraintEngine.balance_rules() else ()):
        res = check(placements, vt, packages_map)
        if not res.passed:
            logger.info("fill: bỏ phần xếp nốt (%s)", res.violation_code)
            return None
    unload = UnloadFeasibilityValidator.validate(placements=placements, packages_map=packages_map, vehicle=vt,
                                                 deadline=end)
    if not unload.passed:
        logger.info("fill: bỏ phần xếp nốt (%s)", unload.violation_code)
        return None

    placed = {str(p.package_id) for p in placements}
    unplaced = []
    for u in result.unplaced:
        key = str(u.package_id)
        if key in placed:
            continue
        if key in last_codes:
            reason, codes = last_codes[key]
            u = u.model_copy(update={"reason": reason, "violated_constraints": codes})
        unplaced.append(u)
    total_weight = sum(float(packages_map[str(p.package_id)].weight) for p in placements)
    total_volume = sum(p.packed_l * p.packed_w * p.packed_h for p in placements)
    rehandling = StopZoneCalculator.count_rehandling(zone_res.zones, placements, package_stop)
    computed = int(result.metrics.computation_ms or 0) + int((time.monotonic() - started) * 1000)
    metrics = client._plan_metrics(placements, packages_map, vt, total_weight, total_volume, rehandling, computed)
    logger.info("fill: xếp nốt %d / %d kiện hết giờ trong %.1fs%s", len(added), len(targets),
                time.monotonic() - started, " (dừng vì hết giờ)" if timed_out else "")
    return result.model_copy(update={"placements": placements, "unplaced": unplaced, "metrics": metrics})
