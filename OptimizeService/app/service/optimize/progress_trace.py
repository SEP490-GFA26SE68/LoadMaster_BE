"""
Số của một cách xếp, và vệt của lần chạy (khoá `trace` của optimization_jobs.progress): mỗi điểm là một lúc có cách
xếp tốt hơn.

Thuần: không đồng hồ, không khoá — ProgressReporter giữ cả hai. Mọi số của một điểm thuộc CÙNG một cách xếp.
"""
from __future__ import annotations

from typing import Any, NamedTuple, Optional

# Số điểm tối đa: đủ vẽ một đường, và cả các khoá mới không quá 1,5 KB trong phản hồi.
TRACE_POINTS = 40


class Numbers(NamedTuple):
    """Ba số của một cách xếp: số kiện, lấp đầy (%), chiều dài thùng đã dùng (cm)."""

    placed: int
    volume_percent: float
    used_length_cm: float

    @classmethod
    def of(cls, placed: Optional[int], volume_percent: Optional[float],
           used_length_cm: Optional[float]) -> Optional[Numbers]:
        """None khi thiếu một số: không ghép số của hai cách xếp."""
        if not placed or volume_percent is None or used_length_cm is None:
            return None
        return cls(placed, one_decimal(volume_percent), one_decimal(used_length_cm))

    def better_than(self, other: Optional[Numbers]) -> bool:
        """Nhiều kiện hơn; bằng số kiện thì dùng ít chiều dài hơn (thứ tự của lmai.r3_plan.compare_key)."""
        return other is None or (-self.placed, self.used_length_cm) < (-other.placed, other.used_length_cm)


def one_decimal(value: float) -> int | float:
    """Một chữ số lẻ; số tròn ghi dạng nguyên để JSON gọn."""
    rounded = round(float(value), 1)
    return int(rounded) if rounded == int(rounded) else rounded


def layout_totals(layout: Any) -> tuple[Optional[int], Optional[float], Optional[float]]:
    """(số kiện, lấp đầy %, chiều dài đã dùng cm) của một cách xếp; số nào cách xếp không có thì None."""
    metrics = getattr(layout, "metrics", None)
    placements = getattr(layout, "placements", None)
    placed = getattr(metrics, "packed_count", None) if metrics is not None else None
    if placed is None:
        placed = len(placements) if placements is not None else None
    ratio = getattr(metrics, "volume_utilization", None) if metrics is not None else None
    # volume_utilization là tỷ lệ 0–1 (như load_plans.volume_utilization); web đọc phần trăm 0–100.
    volume = round(float(ratio) * 100.0, 1) if ratio is not None else None
    # Chiều dài đã dùng: từ vách trước tới mặt sau của kiện gần cửa nhất.
    length = max((p.x + p.packed_l for p in placements), default=None) if placements else None
    return (int(placed) if placed is not None else None), volume, length


class ProgressTrace:
    def __init__(self) -> None:
        self._points: list[tuple[float, Numbers]] = []

    def offer(self, at_sec: float, numbers: Numbers) -> None:
        """Thêm một điểm khi cách xếp này tốt hơn điểm cuối."""
        if numbers.better_than(self._points[-1][1] if self._points else None):
            self._add(at_sec, numbers)

    def settle(self, at_sec: float, numbers: Numbers) -> None:
        """Chốt vệt ở cách xếp này, kể cả khi nó kém điểm cuối."""
        if not self._points or self._points[-1][1] != numbers:
            self._add(at_sec, numbers)

    def _add(self, at_sec: float, numbers: Numbers) -> None:
        points = self._points
        points.append((at_sec, numbers))
        if len(points) > TRACE_POINTS:
            # Giữ điểm đầu và điểm cuối; bỏ điểm giữa mà hai điểm kề nó gần nhau nhất để vệt thưa đều.
            del points[min(range(1, len(points) - 1), key=lambda i: points[i + 1][0] - points[i - 1][0])]

    def points(self) -> list[list]:
        """[[giây, số kiện, lấp đầy %, chiều dài cm], …] theo thời gian; danh sách mới ở mỗi lần gọi."""
        return [[one_decimal(at_sec), *numbers] for at_sec, numbers in self._points]
