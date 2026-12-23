"""
Số đang chạy của một chuỗi tìm kiếm (khoá `search` của optimization_jobs.progress).

Hai bộ tìm kiếm của lmai (SA, Lumo Ultimate) gọi móc `tick(lấy cách tốt nhất, số lượt)` ở mỗi lượt. Móc ở đây chỉ so
đồng hồ; đủ một nhịp mới đọc cách tốt nhất, nên không đụng bộ số ngẫu nhiên và gần như không tốn giờ của chuỗi. Số ở
đây chưa qua luật của dịch vụ: chuỗi xong thì cách tốt nhất mới được kiểm và báo bằng `job_progress.layout_done`.
"""
from __future__ import annotations

import time
from typing import Any, Callable, Optional

from app.ml.lmai import r3_plan
from app.service.optimize import job_progress
from app.service.optimize.progress_trace import one_decimal

SAMPLE_SECONDS = 1.0


class SearchProgress:
    """Gửi một mẫu lúc chuỗi bắt đầu, mỗi giây một mẫu, và một mẫu lúc chuỗi dừng. Lỗi khi báo không tới chuỗi."""

    def __init__(self, on_search: Callable[[dict], None], budget_sec: float,
                 clock: Callable[[], float] = time.monotonic):
        self._on_search = on_search
        self._budget_sec = budget_sec
        self._clock = clock
        self._started = clock()
        self._next = self._started + SAMPLE_SECONDS
        self.finish(None, 0)

    def tick(self, best: Callable[[], Any], evaluations: int) -> None:
        now = self._clock()
        if now < self._next:
            return
        self._next = now + SAMPLE_SECONDS   # đặt trước khi đọc: đọc lỗi thì cũng chờ hết nhịp mới thử lại
        job_progress.notify(lambda: self._send(best(), evaluations))

    def finish(self, plan: Any, evaluations: int) -> None:
        """Một mẫu ngay bây giờ; `plan` None là chuỗi chưa có phương án nào."""
        job_progress.notify(self._send, plan, evaluations)

    def _send(self, plan: Any, evaluations: int) -> None:
        self._on_search({
            "evaluations": int(evaluations),
            "elapsed_sec": one_decimal(self._clock() - self._started),
            "budget_sec": one_decimal(self._budget_sec),
            **_numbers(r3_plan.view_of_result(plan)),
        })


def _numbers(view: Optional[r3_plan.PlanView]) -> dict:
    """Ba số của một phương án, cùng cách tính với số của dịch vụ; phương án không hợp lệ thì để trống cả ba."""
    if view is None or not view.valid:
        return {"placed": None, "volume_percent": None, "used_length_cm": None}
    ratio = sum(box.l * box.w * box.h for box in view.boxes) / view.vehicle_volume
    return {
        "placed": len(view.boxes),
        "volume_percent": one_decimal(round(ratio, 4) * 100),
        "used_length_cm": one_decimal(r3_plan.used_length(view.boxes)),
    }
