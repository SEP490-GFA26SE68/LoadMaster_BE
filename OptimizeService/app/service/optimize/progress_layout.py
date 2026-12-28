"""
Cách xếp thật gửi kèm tiến độ (khoá `layout_seq`, `best_layout` của optimization_jobs.progress — docs/progress.md): web vẽ
đúng các kiện đang có trong lúc chạy. Chỉ dùng khi R3_PROGRESS_LAYOUT_ENABLED bật; tắt thì runner dùng ProgressReporter.

Gửi cách tốt nhất đã qua kiểm mỗi khi có cách tốt hơn, hai gói cách nhau ít nhất MIN_SECONDS. Chỉ đọc cách xếp, không dùng số
ngẫu nhiên, nên kết quả của lần chạy không đổi.
"""
from __future__ import annotations

import time
from typing import Any, Callable, Iterable, Optional

from app.service.optimize.job_progress import SAVING, ProgressReporter, notify

# Nhiều kiện hơn thì không gửi: gói lớn nhất khoảng 25 KB, và hình nhỏ không đọc được nhiều kiện hơn thế.
MAX_BOXES = 600
# Hai gói cách nhau ít nhất từng ấy giây; cách tốt hơn tới sớm thì đợi. Web hỏi trạng thái một tới hai giây một lần.
MIN_SECONDS = 2.0


class LayoutBoxes:
    """Đổi các chỗ xếp thành gói, và giữ chỗ của từng kiện trong mảng qua các lần gửi."""

    def __init__(self, packages: Iterable[Any]) -> None:
        self._stops = {str(package.id): package.stop_index for package in packages}
        self._places: list[str] = []

    def rows(self, placements: list[Any]) -> Optional[list[list[int]]]:
        """Mỗi kiện một hàng; None khi không có kiện nào, quá MAX_BOXES kiện, hay có một kiện không đổi được."""
        if not placements or len(placements) > MAX_BOXES:
            return None
        rows = {str(p.package_id): _row(p, self._stops.get(str(p.package_id))) for p in placements}
        if len(rows) != len(placements) or any(row is None for row in rows.values()):
            return None    # thiếu một kiện là hình khác số kiện đang hiện: bỏ cả gói
        self._places = self._arrange(rows)
        return [rows[name] for name in self._places]

    def _arrange(self, rows: dict[str, Any]) -> list[str]:
        """Kiện đã gửi giữ nguyên chỗ, kiện mới lấp chỗ của kiện đã bỏ rồi nối cuối: nơi đọc trượt đúng kiện sang chỗ mới."""
        known = set(self._places)
        fresh = iter([name for name in rows if name not in known])
        kept = [name if name in rows else next(fresh, None) for name in self._places]
        return [name for name in kept if name is not None] + list(fresh)


def _row(placement: Any, stop: Optional[int]) -> Optional[list[int]]:
    """[x, y, z, dài, rộng, cao, điểm giao], sáu số đầu theo 0,1 cm; None khi không vẽ được kiện này."""
    corner = [round(cm * 10) for cm in (placement.x, placement.y, placement.z)]
    size = [round(cm * 10) for cm in (placement.packed_l, placement.packed_w, placement.packed_h)]
    if not stop or min(corner) < 0 or min(size) < 1:
        return None
    return [*corner, *size, stop]


class LayoutReporter(ProgressReporter):
    """Bộ báo tiến độ có kèm cách xếp.

    Thread bộ giải chỉ giữ tham chiếu tới cách xếp tốt nhất (`layout_done`); gói được dựng trong `snapshot`, ở thread ghi DB và
    theo nhịp ghi. Cả hai chạy trong khoá của lớp cha, nên gói mới luôn đi cùng số của chính cách xếp đó.
    """

    def __init__(self, packages: list[Any], clock: Callable[[], float] = time.monotonic) -> None:
        super().__init__(total_packages=len(packages), clock=clock)
        self._boxes = LayoutBoxes(packages)
        self._best_layout: Any = None                       # cách xếp mang ba số của `_best`
        self._sent_layout: Any = None
        self._sent_at = 0.0
        self._sent: Optional[tuple[int, list[list[int]]]] = None    # (layout_seq, best_layout) của gói gần nhất

    def layout_done(self, layout: Any) -> None:
        with self._lock:
            best = self._best
            super().layout_done(layout)
            if self._best is not best:
                self._best_layout = layout

    def snapshot(self) -> Optional[dict]:
        with self._lock:
            snap = super().snapshot()
            if snap is None or snap["stage"] == SAVING:
                return snap
            if self._due():
                notify(self._send)                          # dựng gói lỗi thì các số vẫn được ghi
            if self._sent is not None:
                snap["layout_seq"], snap["best_layout"] = self._sent
            return snap

    def _due(self) -> bool:
        if self._best_layout is self._sent_layout:          # chưa có cách nào, hoặc cách tốt nhất đã gửi rồi
            return False
        return self._sent is None or self._elapsed() - self._sent_at >= MIN_SECONDS

    def _send(self) -> None:
        self._sent_layout = self._best_layout               # đặt trước: cách không gửi được thì không thử lại ở mỗi nhịp
        rows = self._boxes.rows(self._best_layout.placements)
        if rows is not None:
            self._sent_at = self._elapsed()
            self._sent = (self._sent[0] + 1 if self._sent else 1, rows)
