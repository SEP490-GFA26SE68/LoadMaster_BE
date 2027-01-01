from enum import Enum


class OptimizationObjective(str, Enum):
    """Mục tiêu của lần chạy (optimization_jobs.objective)."""
    MAX_VOLUME = "MAX_VOLUME"
    AXLE_BALANCE = "AXLE_BALANCE"
    # Mục tiêu trước Review 3: chỉ còn để đọc job cũ (CHECK của optimization_jobs.objective, V32), không lần chạy nào ghi.
    MIN_REHANDLING = "MIN_REHANDLING"
