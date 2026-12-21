"""
Cách xếp của bộ dựng EP dự phòng (LayoutStrategy) và trạng thái job theo các phương án.

Review 3: phương án chọn bằng review3_plans (r3_plan.compare_key) — không còn ba mục tiêu A · B · C, điểm J hay chọn
theo mục tiêu ở đây.
"""
from __future__ import annotations

from typing import Optional

from app.dto.optimization.engine.engine_response import (
    CandidatePlanData,
    EngineOptimizationResponse,
)


class LayoutStrategy:
    """Nhãn cách xếp của bộ dựng EP. Review 3: bộ dựng xếp DBLF cho mọi nhãn; nhãn chỉ còn chọn thứ tự kiện ban đầu của
    nhiễm sắc thể GA / SA cũ (metaheuristic.seed_genome) và đánh tên cách xếp."""
    CENTER_FIRST = "CENTER_FIRST"
    DEEP_FIRST = "DEEP_FIRST"
    HEAVY_FIRST = "HEAVY_FIRST"
    AXLE_TARGET = "AXLE_TARGET"


def _axle_capacity(vehicle) -> Optional[tuple[float, float, float, float]]:
    """(giới hạn trước, giới hạn sau, tải rỗng trước, tải rỗng sau) khi xe khai đủ, không thì None."""
    values = (
        getattr(vehicle, "front_axle_limit_kg", None),
        getattr(vehicle, "rear_axle_limit_kg", None),
        getattr(vehicle, "empty_front_axle_load_kg", None),
        getattr(vehicle, "empty_rear_axle_load_kg", None),
    )
    if any(v is None for v in values):
        return None
    front_limit, rear_limit, empty_front, empty_rear = (float(v) for v in values)
    if front_limit <= 0 or rear_limit <= 0:
        return None
    return front_limit, rear_limit, empty_front, empty_rear


def layout_strategies_for(vehicle) -> list[str]:
    """Các cách xếp sẽ thử, theo thứ tự. AXLE_TARGET chỉ khi xe khai đủ dữ liệu trục."""
    strategies = [
        LayoutStrategy.CENTER_FIRST,
        LayoutStrategy.DEEP_FIRST,
        LayoutStrategy.HEAVY_FIRST,
    ]
    if (
        _axle_capacity(vehicle) is not None
        and getattr(vehicle, "front_axle_x", None) is not None
        and getattr(vehicle, "rear_axle_x", None) is not None
    ):
        strategies.append(LayoutStrategy.AXLE_TARGET)
    return strategies


def _packed(result: EngineOptimizationResponse) -> int:
    return len(result.placements or [])


def job_status_of(candidates: list[CandidatePlanData]) -> str:
    """NO_SOLUTION khi mọi phương án không xếp được kiện nào; COMPLETED khi có phương án xếp hết; còn lại PARTIAL."""
    from app.constant.optimization.job_status import OptimizationJobStatus

    if all(_packed(c.result) == 0 for c in candidates):
        return OptimizationJobStatus.NO_SOLUTION.value
    if any(_packed(c.result) > 0 and not c.result.unplaced for c in candidates):
        return OptimizationJobStatus.COMPLETED.value
    return OptimizationJobStatus.PARTIAL.value
