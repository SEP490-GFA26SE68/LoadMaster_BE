"""Thứ tự xếp ba cấp của Review 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 4, giai đoạn 2) cho các bộ dựng dự phòng của service
(nhánh EP cũ của OptimizationClient.solve_in_process, bước xếp nốt fill_remaining). Chỉ dùng khi PACKING_REVIEW3 bật.

  Cấp 1: điểm giao giảm dần (giao sau vào trước), không xen.
  Cấp 2, trong một điểm giao: kiện chịu tải tốt, nặng, đáy rộng làm nền; kiện yếu, nhẹ, nhỏ lên sau.
  Cấp 3, trong một lớp: kiện to trước; kiện cùng bộ ba kích thước đứng liền nhau.

Khoá đơn giản, tất định — bản tạm tới khi phần `lmai` chốt khoá đã đo; đổi khoá ở một chỗ: `review3_build_key`.
"""
from __future__ import annotations

from app.dto.optimization.engine.problem_request import PackageData

# Bậc chịu tải của kiện không nhận được gì đè lên (đứng dưới mọi kiện có khai tải trên).
NO_TOP_LOAD = -1.0


def top_load_rank(pkg: PackageData) -> float:
    """Tải trên tối đa [kg] theo đúng nghĩa của luật tải chồng Review 3 (ConstraintEngine.check_stacking):
    kiện dễ vỡ hay không cho xếp chồng không nhận tải; `max_stack_weight_kg` trống = không giới hạn (chốt 22/12)."""
    if pkg.fragile or pkg.stackable is False:
        return NO_TOP_LOAD
    if pkg.max_stack_weight_kg is None:
        return float("inf")
    return float(pkg.max_stack_weight_kg)


def review3_build_key(pkg: PackageData) -> tuple:
    """Khoá sắp tăng dần: (điểm giao giảm, bậc chịu tải giảm, khối lượng giảm, diện tích đáy giảm, thể tích giảm,
    bộ ba kích thước đã sắp giảm, mã kiện)."""
    l, w, h = float(pkg.l), float(pkg.w), float(pkg.h)
    dims = sorted((l, w, h), reverse=True)
    return (
        -int(pkg.stop_index or 0),
        -top_load_rank(pkg),
        -float(pkg.weight),
        -(l * w),
        -(l * w * h),
        tuple(-d for d in dims),
        str(pkg.id),
    )


EPS = 1e-4


def lifo_pair_ok(candidate, placements, packages_map) -> bool:
    """Luật LIFO hình học từng cặp (cùng điều kiện với ConstraintEngine.check_multi_drop_lifo, chỉ xét các cặp có kiện
    mới — O(n)): kiện giao sau không nằm phía cửa trong cùng hành lang ngang-cao (Y, Z) của kiện giao trước, và không
    nằm ngay trên kiện giao trước. Chặt hơn mô phỏng dỡ (kiện còn dịch ngang vào khung cửa được), nên phương án dựng
    theo luật này hầu như luôn qua UnloadFeasibilityValidator; bước kiểm cuối vẫn là mô phỏng dỡ."""
    stop = int(packages_map[str(candidate.package_id)].stop_index)
    x0, y0, z0 = float(candidate.x), float(candidate.y), float(candidate.z)
    x1, y1, z1 = x0 + float(candidate.packed_l), y0 + float(candidate.packed_w), z0 + float(candidate.packed_h)
    for p in placements:
        other = int(packages_map[str(p.package_id)].stop_index)
        if other == stop:
            continue
        ax0, ay0, az0 = float(p.x), float(p.y), float(p.z)
        ax1, ay1, az1 = ax0 + float(p.packed_l), ay0 + float(p.packed_w), az0 + float(p.packed_h)
        oy = min(y1, ay1) - max(y0, ay0)
        oz = min(z1, az1) - max(z0, az0)
        ox = min(x1, ax1) - max(x0, ax0)
        if stop > other:   # kiện mới giao sau kiện đã đặt
            if oy > EPS and oz > EPS and x0 >= ax1 - EPS:
                return False
            if ox > EPS and oy > EPS and abs(z0 - az1) <= EPS:
                return False
        else:              # kiện mới giao trước
            if oy > EPS and oz > EPS and ax0 >= x1 - EPS:
                return False
            if ox > EPS and oy > EPS and abs(az0 - z1) <= EPS:
                return False
    return True
