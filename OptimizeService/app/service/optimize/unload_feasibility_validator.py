
from __future__ import annotations

import bisect
import math
import time
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple

from app.dto.optimization.engine.problem_request import (
    PackageData,
    VehicleData,
)
from app.dto.optimization.engine.engine_response import PlacementData


@dataclass
class UnloadValidationResult:
    passed: bool
    violation_code: Optional[str] = None
    detail: str = ""
    unload_sequence: List[str] = field(default_factory=list)


class UnloadFeasibilityValidator:
    """
    HC-09: Multi-drop LIFO — Straight-X Unloading.

    Quy ước:
    - X = 0: đầu sâu trong xe.
    - X = inner_l: cửa sau.
    - Dỡ kiện theo chiều +X.
    - Không xoay; có thể nâng/dịch ngang rồi kéo ra nếu đường đi không bị chặn.
    - stop_index nhỏ hơn được giao trước.
    - Kiểm tra toàn bộ trình tự dỡ hàng.

    Giả định V1:
    - Cửa sau nằm chính giữa theo chiều Y.
    - Mép dưới cửa ở Z = 0.
    - Các kiện là hộp chữ nhật song song trục XYZ.
    """

    EPSILON = 1e-4
    MAX_SEARCH_STATES = 20000

    @classmethod
    def validate(
            cls,
            placements: List[PlacementData],
            packages_map: Dict[str, PackageData],
            vehicle: VehicleData,
            *,
            deadline: Optional[float] = None,
            incremental: bool = True,
    ) -> UnloadValidationResult:
        """
        `incremental` (mặc định bật, 28/11/2026): khi tìm trình tự dỡ, sau khi lấy một kiện ra chỉ kiểm lại HC-05 / HC-06
        cho các kiện mà kiện đó có thể đang đỡ trực tiếp. Cùng kết luận với cách kiểm lại mọi kiện còn trong xe
        (`incremental=False`, giữ làm bản đối chiếu cho test):
        - check_support_area / check_stability của một kiện chỉ dùng tập kiện có mặt trên chạm đáy nó và giao XY > 0
          (thứ tự không ảnh hưởng; hình học mọi kiện đã kiểm ở bước 2, nên vòng kiểm dữ liệu của chúng luôn qua);
        - search chỉ đi tiếp từ trạng thái đã ổn định (trạng thái đầu đã kiểm đủ; trạng thái sau chỉ nhận khi ổn định),
          nên bỏ kiện i chỉ có thể đổi kết quả của các kiện được i đỡ.
        Đường tìm kiếm, trình tự dỡ và mã lỗi giữ nguyên; chỉ nhanh hơn (bài 289 kiện: 36 s → vài giây).
        """

        def fail(code: str, detail: str) -> UnloadValidationResult:
            return UnloadValidationResult(
                passed=False,
                violation_code=code,
                detail=detail,
            )

        def expired() -> bool:
            return deadline is not None and time.monotonic() >= deadline

        def timeout() -> UnloadValidationResult:
            return fail("UNLOAD_TIME_LIMIT_REACHED", "Unload validation exceeded the optimization deadline")

        if expired():
            return timeout()

        # 1. Kiểm tra hình học xe và cửa.
        vehicle_values = (
            vehicle.inner_l,
            vehicle.inner_w,
            vehicle.inner_h,
            vehicle.door_w,
            vehicle.door_h,
        )

        if any(value is None for value in vehicle_values):
            return fail(
                "INVALID_UNLOAD_DATA",
                "Missing vehicle or cargo door dimensions",
            )

        if not all(
                math.isfinite(float(value))
                and float(value) > 0
                for value in vehicle_values
        ):
            return fail(
                "INVALID_UNLOAD_DATA",
                "Invalid vehicle or cargo door dimensions",
            )

        inner_l = float(vehicle.inner_l)
        inner_w = float(vehicle.inner_w)
        inner_h = float(vehicle.inner_h)
        door_w = float(vehicle.door_w)
        door_h = float(vehicle.door_h)

        if (
                door_w > inner_w + cls.EPSILON
                or door_h > inner_h + cls.EPSILON
        ):
            return fail(
                "INVALID_UNLOAD_DATA",
                "Cargo door exceeds vehicle interior dimensions",
            )

        # Cửa nằm chính giữa chiều rộng xe.
        door_y_min = (inner_w - door_w) / 2.0
        door_y_max = door_y_min + door_w

        if not placements:
            return UnloadValidationResult(passed=True)

        # 2. Kiểm tra metadata và hình học ban đầu.
        stops: List[int] = []
        seen_ids = set()

        for p in placements:
            if expired():
                return timeout()
            package_id = str(p.package_id)

            if package_id in seen_ids:
                return fail(
                    "INVALID_UNLOAD_DATA",
                    f"Duplicate placement for package {package_id}",
                )

            seen_ids.add(package_id)

            pkg = packages_map.get(package_id)

            if pkg is None or pkg.stop_index is None:
                return fail(
                    "INVALID_UNLOAD_DATA",
                    f"Missing stop information for package {package_id}",
                )

            try:
                stop = int(pkg.stop_index)
                if (
                        isinstance(pkg.stop_index, bool)
                        or stop < 1
                        or float(pkg.stop_index) != stop
                ):
                    raise ValueError()
            except (ValueError, TypeError, OverflowError):
                return fail(
                    "INVALID_UNLOAD_DATA",
                    f"Invalid stop_index for package {package_id}",
                )

            stops.append(stop)

            values = (
                p.x, p.y, p.z,
                p.packed_l, p.packed_w, p.packed_h,
            )

            if not all(
                    math.isfinite(float(v))
                    for v in values
            ):
                return fail(
                    "INVALID_UNLOAD_DATA",
                    f"Invalid geometry for package {package_id}",
                )

            x, y, z = float(p.x), float(p.y), float(p.z)
            l = float(p.packed_l)
            w = float(p.packed_w)
            h = float(p.packed_h)

            if (
                    l <= 0 or w <= 0 or h <= 0
                    or x < -cls.EPSILON
                    or y < -cls.EPSILON
                    or z < -cls.EPSILON
                    or x + l > inner_l + cls.EPSILON
                    or y + w > inner_w + cls.EPSILON
                    or z + h > inner_h + cls.EPSILON
            ):
                return fail(
                    "INVALID_UNLOAD_DATA",
                    f"Package {package_id} exceeds vehicle boundaries",
                )

        # 3. Kiểm tra toàn bộ load plan ban đầu hợp lệ
        # về va chạm và hỗ trợ hình học.
        from app.constant.optimization.violation_codes import LIFO_BLOCKED
        from app.service.optimize.constraint_engine import ConstraintEngine

        for i, p in enumerate(placements):
            if expired():
                return timeout()
            others = [
                other
                for j, other in enumerate(placements)
                if j != i
            ]

            obstacle_result = ConstraintEngine.check_obstacles(p, vehicle)
            if not obstacle_result.passed:
                return fail(obstacle_result.violation_code, obstacle_result.detail)

            if not ConstraintEngine.check_non_overlap(
                    p, others
            ).passed:
                return fail(
                    "INVALID_UNLOAD_DATA",
                    f"Overlapping packages near {p.package_id}",
                )

        def stable_one(i: int, indices: frozenset[int]) -> bool:
            """Kiện i (thuộc `indices`) thỏa HC-05 và HC-06 khi các kiện `indices` còn trong xe."""
            p = placements[i]
            if incremental:
                # Chỉ các kiện có thể đỡ trực tiếp kiện i (07/12/2026). check_support_area / check_stability chỉ dùng kiện
                # có mặt trên chạm đáy i và giao XY > 0 — `supporters[i]` là tập rộng hơn của đúng những kiện đó (vòng
                # kiểm dữ liệu của các kiện khác luôn qua, đã kiểm ở bước 2) → cùng kết quả. Trước đây mỗi lần gọi duyệt
                # mọi kiện còn trong xe: bài 500 kiện mất hơn 30 s chỉ ở bước tìm trình tự dỡ.
                others = [
                    placements[j]
                    for j in supporters[i]
                    if j in indices
                ]
            else:
                others = [
                    placements[j]
                    for j in indices
                    if j != i
                ]

            if not ConstraintEngine.check_support_area(
                    p, others, obstacles=vehicle.obstacles,
                    required_ratio=ConstraintEngine.support_ratio_for(
                        packages_map.get(str(p.package_id))),
            ).passed:
                return False

            return ConstraintEngine.check_stability(
                p, others, obstacles=vehicle.obstacles
            ).passed

        def stable_remaining(indices: frozenset[int]) -> bool:
            """
            Những kiện còn trong xe phải tiếp tục
            thỏa HC-05 và HC-06.
            """
            for i in indices:
                if expired():
                    return False
                if not stable_one(i, indices):
                    return False

            return True

        # Kiện k có thể được kiện i đỡ trực tiếp: mặt trên của i ở cao độ đáy k và hình chiếu XY chạm nhau. Lấy rộng
        # (dung sai 10 × EPSILON, chạm mép cũng tính) — tập rộng hơn chỉ làm kiểm lại thêm, không đổi kết quả.
        tol = 10 * cls.EPSILON
        boxes = [
            (
                float(p.x), float(p.y), float(p.z),
                float(p.x) + float(p.packed_l),
                float(p.y) + float(p.packed_w),
                float(p.z) + float(p.packed_h),
            )
            for p in placements
        ]
        dependents: List[List[int]] = [[] for _ in placements]
        if incremental:
            by_bottom = sorted(range(len(boxes)), key=lambda k: boxes[k][2])
            bottoms = [boxes[k][2] for k in by_bottom]
            for i, (ax0, ay0, _, ax1, ay1, az1) in enumerate(boxes):
                lo = bisect.bisect_left(bottoms, az1 - tol)
                hi = bisect.bisect_right(bottoms, az1 + tol)
                for k in by_bottom[lo:hi]:
                    bx0, by0, _, bx1, by1, _ = boxes[k]
                    if (
                            k != i
                            and ax0 <= bx1 + tol and bx0 <= ax1 + tol
                            and ay0 <= by1 + tol and by0 <= ay1 + tol
                    ):
                        dependents[i].append(k)
        # Chiều ngược của `dependents`: supporters[k] = các kiện i có thể đỡ trực tiếp k (dùng ở stable_one).
        supporters: List[List[int]] = [[] for _ in placements]
        for i, above in enumerate(dependents):
            for k in above:
                supporters[k].append(i)

        def stable_after_removal(next_remaining: frozenset[int], removed: int) -> bool:
            """= stable_remaining(next_remaining) khi next_remaining ∪ {removed} đã ổn định (bất biến của search)."""
            if not incremental:
                return stable_remaining(next_remaining)
            for i in dependents[removed]:
                if i not in next_remaining:
                    continue
                if expired():
                    return False
                if not stable_one(i, next_remaining):
                    return False

            return True

        initial_state = frozenset(range(len(placements)))

        if not stable_remaining(initial_state):
            if expired():
                return timeout()
            return fail(
                "INVALID_UNLOAD_DATA",
                "Initial load plan has unsupported or unstable packages",
            )


        # Đường ra của từng kiện (04/12/2026; trước đây path_clear so tuần tự với mọi kiện còn lại ở mỗi trạng thái của
        # DFS — gần hết thời gian kiểm). Một đoạn đường (bao quét của kiện khi tịnh tiến) chạm kiện j hay chạm vật cản chỉ
        # phụ thuộc hình học, không phụ thuộc trạng thái tìm kiếm. Nên mỗi đoạn chỉ so một lần: vật cản bằng
        # obstacle_overlaps_bounds như cũ; kiện bằng một phép so numpy trên mảng toạ độ, lọc trước theo X (chỉ kiện có mép
        # sau nằm phía cửa so với kiện đang dỡ), cùng công thức và EPSILON như cũ → tập kiện chặn dạng bitmask. Một lộ
        # trình (dịch ngang / nâng / kéo ra) thông khi cả ba đoạn không chạm vật cản và tập kiện chặn của nó không giao
        # các kiện còn trong xe — đúng kết luận của path_clear cũ.
        import numpy as np

        box_x0 = np.array([float(p.x) for p in placements])
        box_y0 = np.array([float(p.y) for p in placements])
        box_z0 = np.array([float(p.z) for p in placements])
        box_x1 = np.array([float(p.x + p.packed_l) for p in placements])
        box_y1 = np.array([float(p.y + p.packed_w) for p in placements])
        box_z1 = np.array([float(p.z + p.packed_h) for p in placements])
        bit = [1 << i for i in range(len(placements))]
        segment_cache: Dict[tuple, Optional[int]] = {}
        route_cache: Dict[int, tuple] = {}
        route_masks: Dict[Tuple[int, int], Optional[int]] = {}

        def mask_of(indices) -> int:
            mask = 0
            for i in indices:
                mask |= bit[i]
            return mask

        def blockers(index: int, start, end, l: float, w: float, h: float) -> Optional[int]:
            """Bitmask các kiện (khác `index`) chạm đoạn start → end; None khi đoạn chạm vật cản cố định."""
            key = (index, start, end)
            if key in segment_cache:
                return segment_cache[key]

            x1, y1, z1 = start
            x2, y2, z2 = end

            # Bao hình học quét của một hộp
            # tịnh tiến theo một trục.
            min_x, max_x = min(x1, x2), max(x1, x2) + l
            min_y, max_y = min(y1, y2), max(y1, y2) + w
            min_z, max_z = min(z1, z2), max(z1, z2) + h

            result: Optional[int] = 0
            # Fixed obstacles persist in every DFS state and block every movement segment.
            for obstacle in vehicle.obstacles:
                if ConstraintEngine.obstacle_overlaps_bounds(obstacle,
                        (min_x, min_y, min_z), (max_x, max_y, max_z)):
                    result = None
                    break

            if result is not None:
                # Mép sau x1 ≤ min_x thì giao theo X ≤ 0: không thể chạm, bỏ trước khi so.
                near = np.flatnonzero(box_x1 > min_x)
                if near.size:
                    hit = near[
                        (np.minimum(max_x, box_x1[near]) - np.maximum(min_x, box_x0[near]) > cls.EPSILON)
                        & (np.minimum(max_y, box_y1[near]) - np.maximum(min_y, box_y0[near]) > cls.EPSILON)
                        & (np.minimum(max_z, box_z1[near]) - np.maximum(min_z, box_z0[near]) > cls.EPSILON)
                    ]
                    result = mask_of(j for j in hit.tolist() if j != index)

            segment_cache[key] = result
            return result

        def routes(index: int) -> tuple:
            """(l, w, h, các lộ trình ra cửa): mỗi lộ trình là ba đoạn (start, end), cùng vị trí đích và hai thứ tự di
            chuyển, cùng thứ tự thử như trước; không có lộ trình khi kiện không lọt cửa."""
            if index in route_cache:
                return route_cache[index]

            p = placements[index]

            x = float(p.x)
            y = float(p.y)
            z = float(p.z)

            l = float(p.packed_l)
            w = float(p.packed_w)
            h = float(p.packed_h)

            out: List[tuple] = []
            route_cache[index] = (l, w, h, out)

            # Kiện ở hướng xếp hiện tại phải lọt cửa.
            # Xoay khi dỡ sẽ bổ sung ở bước sau.
            if w > door_w + cls.EPSILON:
                return route_cache[index]
            if h > door_h + cls.EPSILON:
                return route_cache[index]

            # Các vị trí Y phù hợp với cửa giữa xe.
            min_door_y = door_y_min
            max_door_y = door_y_max - w

            if max_door_y < min_door_y - cls.EPSILON:
                return route_cache[index]

            target_y_candidates = {
                min_door_y,
                max_door_y,
                (min_door_y + max_door_y) / 2.0,
                min(max(y, min_door_y), max_door_y),
                }

            # Chỉ cho phép giữ độ cao hoặc nâng lên.
            # Chưa hỗ trợ hạ kiện bằng thiết bị.
            max_target_z = min(
                door_h - h,
                inner_h - h,
                )

            if max_target_z < z - cls.EPSILON:
                return route_cache[index]

            target_z_candidates = {
                z,
                max_target_z,
            }

            start = (x, y, z)

            for target_y in sorted(target_y_candidates):
                if (
                        target_y < -cls.EPSILON
                        or target_y + w > inner_w + cls.EPSILON
                ):
                    continue

                for target_z in sorted(target_z_candidates):
                    if (
                            target_z < z - cls.EPSILON
                            or target_z + h > inner_h + cls.EPSILON
                    ):
                        continue

                    aligned = (x, target_y, target_z)
                    exit_position = (
                        inner_l,
                        target_y,
                        target_z,
                    )

                    # Phương án A: dịch ngang -> nâng -> kéo ra; phương án B: nâng -> dịch ngang -> kéo ra
                    for via in ((x, target_y, z), (x, y, target_z)):
                        out.append(((start, via), (via, aligned), (aligned, exit_position)))

            return route_cache[index]

        def can_extract(
                index: int,
                remaining: frozenset[int],
                remaining_mask: Optional[int] = None,
        ) -> bool:
            """Kiện `index` ra được cửa khi các kiện `remaining` còn trong xe (`remaining_mask`: bitmask của chúng)."""
            if expired():
                return False
            if remaining_mask is None:
                remaining_mask = mask_of(remaining)
            l, w, h, paths = routes(index)
            for k, segments in enumerate(paths):
                key = (index, k)
                if key in route_masks:   # đã tính đủ ba đoạn: None = chạm vật cản
                    mask = route_masks[key]
                    if mask is not None and not (mask & remaining_mask):
                        return True
                    continue
                # Tính từng đoạn khi cần, dừng ở đoạn đầu bị chặn như path_clear cũ (phương án dễ không phải dựng mọi đoạn).
                mask: Optional[int] = 0
                clear = True
                for start, end in segments:
                    seg = blockers(index, start, end, l, w, h)
                    if seg is None:
                        mask = None
                        break
                    mask |= seg
                    if seg & remaining_mask:
                        clear = False
                        break
                if mask is None:
                    route_masks[key] = None
                elif clear:
                    route_masks[key] = mask
                    return True
            return False

        lifo_code = LIFO_BLOCKED if ConstraintEngine.physics_v2() else "MULTI_DROP_LIFO_VIOLATION"

        # Loại sớm kiện bị chặn vĩnh viễn (04/12/2026): thử lấy từng kiện ra khi trong xe chỉ còn chính nó (vật cản cố
        # định và khung cửa vẫn còn). can_extract chỉ có thể đúng hơn khi bớt kiện: cửa và vật cản không đổi, mọi đoạn
        # đường kiểm va chạm với đúng các kiện còn lại. Nên kiện rớt ở đây thì rớt ở mọi trạng thái của tìm kiếm → không có
        # trình tự dỡ nào, trả ngay mã LIFO thay vì DFS tới MAX_SEARCH_STATES (bài có vật cản từng mất ~64 s một lần kiểm).
        for i, p in enumerate(placements):
            if expired():
                return timeout()
            if not can_extract(i, frozenset((i,))):
                return fail(
                    lifo_code,
                    f"Package {p.package_id} cannot reach the cargo door even with every other package removed",
                )

        # 4. Tìm một trình tự dỡ hàng hợp lệ.
        #
        # Dùng DFS + memoization:
        # Nếu một lựa chọn dỡ hàng thất bại,
        # thử kiện khác cùng stop.
        #
        # Không bao giờ chuyển sang stop tiếp theo
        # nếu stop hiện tại vẫn còn kiện.
        impossible_states = set()
        explored_states = 0
        search_limit_reached = False

        def search(
                remaining: frozenset[int],
        ) -> Optional[Tuple[int, ...]]:
            nonlocal explored_states, search_limit_reached

            if expired():
                return None

            if not remaining:
                return ()

            if remaining in impossible_states:
                return None

            explored_states += 1

            if explored_states > cls.MAX_SEARCH_STATES:
                search_limit_reached = True
                return None

            current_stop = min(stops[i] for i in remaining)
            remaining_mask = mask_of(remaining)

            candidates = [
                i for i in remaining
                if stops[i] == current_stop
            ]

            # Ưu tiên kiện gần cửa, nhưng vẫn thử
            # các phương án khác nếu cần.
            candidates.sort(
                key=lambda i: float(placements[i].x),
                reverse=True,
            )

            for i in candidates:
                if not can_extract(i, remaining, remaining_mask):
                    continue

                next_remaining = remaining - {i}

                # Dỡ một kiện không được khiến các kiện
                # còn lại mất vùng đỡ hoặc mất ổn định.
                if not stable_after_removal(next_remaining, i):
                    continue

                suffix = search(next_remaining)

                if suffix is not None:
                    return (i,) + suffix

                if search_limit_reached or expired():
                    return None

            impossible_states.add(remaining)
            return None

        def greedy() -> Optional[Tuple[int, ...]]:
            """
            Thử tham lam trước (04/12/2026): mỗi điểm giao lấy kiện gần cửa nhất (x lớn nhất) dỡ được, không quay lui.
            Đây đúng là nhánh DFS đi đầu tiên — cùng thứ tự ứng viên, cùng các tập `remaining` — nên khi đi hết thì là
            đúng trình tự `search` trả về (DFS đi nhánh đầu qua đúng len(placements) trạng thái, nên chỉ dùng khi số đó
            không vượt MAX_SEARCH_STATES). Bế tắc → None, chạy DFS như cũ. Chạy bằng vòng lặp: phương án dỡ được cỡ
            1.000 kiện không còn chạm giới hạn đệ quy của Python như DFS.
            """
            remaining = initial_state
            order: List[int] = []

            while remaining:
                if expired():
                    return None

                current_stop = min(stops[i] for i in remaining)
                remaining_mask = mask_of(remaining)

                candidates = [
                    i for i in remaining
                    if stops[i] == current_stop
                ]
                candidates.sort(
                    key=lambda i: float(placements[i].x),
                    reverse=True,
                )

                for i in candidates:
                    if not can_extract(i, remaining, remaining_mask):
                        continue

                    next_remaining = remaining - {i}

                    if not stable_after_removal(next_remaining, i):
                        continue

                    order.append(i)
                    remaining = next_remaining
                    break
                else:
                    return None

            return tuple(order)

        sequence = greedy() if len(placements) <= cls.MAX_SEARCH_STATES else None

        if sequence is None and not expired():
            sequence = search(initial_state)

        if expired():
            return timeout()

        if sequence is None:
            if expired():
                return timeout()
            if search_limit_reached:
                return fail(
                    "UNLOAD_SEARCH_LIMIT_REACHED",
                    (
                        "Unable to determine unloading feasibility "
                        "within the configured search limit"
                    ),
                )

            return fail(
                # H12: luật mới ghi mã mới; mã cũ là bí danh (violation_codes.canonical).
                lifo_code,
                (
                    "No feasible straight-X unloading sequence "
                    "exists for the delivery stop order"
                ),
            )

        return UnloadValidationResult(
            passed=True,
            unload_sequence=[
                str(placements[i].package_id)
                for i in sequence
            ],
        )
