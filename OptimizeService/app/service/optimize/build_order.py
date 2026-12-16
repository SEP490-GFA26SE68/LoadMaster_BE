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
    `max_stack_weight_kg` trống = không nhận tải; kiện dễ vỡ hay không cho xếp chồng cũng không nhận tải."""
    if pkg.fragile or pkg.stackable is False or pkg.max_stack_weight_kg is None:
        return NO_TOP_LOAD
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
