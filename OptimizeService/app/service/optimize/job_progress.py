"""Tiến độ sống của một lần chạy tối ưu (optimization_jobs.progress, V58).

Bộ giải (thread worker) báo qua các hàm của module này; thread ghi tiến độ của runner đọc snapshot
và ghi xuống DB khoảng mỗi giây. Báo tiến độ không bao giờ làm hỏng, làm chậm đáng kể hay làm đổi kết
quả của job: mỗi lời gọi O(1), không đọc / ghi trạng thái của bộ giải, nuốt mọi ngoại lệ. Không có bộ
báo đang bật (test, engine từ xa, đường chạy cũ) thì mọi hàm là no-op.

Bộ báo đi theo `contextvars`: runner đặt nó trong thread worker trước `asyncio.run(...)`, task của
asyncio sao chép ngữ cảnh đó nên `solve_candidates` (chạy đồng bộ trong task) thấy cùng bộ báo.

JSON ghi xuống DB (Java đổi sang camelCase của OptimizationJobStatusResponse.progress):
  {"stage": "BUILDING", "algorithm": "EP_DBLF", "layouts_tried": 3, "total_packages": 97,
   "best_placed_count": 87, "best_volume_percent": 54.5, "updated_at": "2026-11-27T01:15:02Z"}
Khoá chỉ có khi đã có giá trị (`layouts_planned`, `best_used_length_cm`, `activity`, `search`, `trace`; `layout_seq`,
`best_layout` khi bật R3_PROGRESS_LAYOUT_ENABLED, progress_layout.py) và nghĩa của từng khoá: OptimizeService/docs/progress.md.
"""
from __future__ import annotations

import logging
import threading
import time
from contextvars import ContextVar, Token
from datetime import datetime, timezone
from typing import Any, Callable, Optional

from app.service.optimize.progress_trace import Numbers, ProgressTrace, layout_totals

logger = logging.getLogger(__name__)

BUILDING = "BUILDING"      # các lượt EP + DBLF đầu
IMPROVING = "IMPROVING"    # mô hình Lumo, EP + Lumo-R1.1, GA, SA
SELECTING = "SELECTING"    # chọn ba phương án A · B · C và chấm điểm
SAVING = "SAVING"          # kiểm lại và lưu kết quả
STAGES = (BUILDING, IMPROVING, SELECTING, SAVING)

# Việc làm thêm trong một giai đoạn. Không phải tên giai đoạn mới: máy chủ gặp giai đoạn lạ thì bỏ cả tiến độ.
SMALLER_VEHICLE = "SMALLER_VEHICLE"    # thử xếp vừa một xe nhỏ hơn, sau khi đã chọn xong phương án
ACTIVITIES = (SMALLER_VEHICLE,)

# Nhịp ghi tiến độ xuống DB (giây). Riêng với nhịp heartbeat của lease.
PROGRESS_WRITE_SECONDS = 1.0


class ProgressReporter:
    """Snapshot tiến độ, an toàn giữa thread bộ giải (ghi) và thread ghi DB (đọc)."""

    def __init__(self, total_packages: Optional[int] = None, clock: Callable[[], float] = time.monotonic):
        self._lock = threading.RLock()           # lớp con (progress_layout) khoá thêm quanh các hàm dưới
        self._clock = clock
        self._started = clock()
        self._stage: Optional[str] = None
        self._algorithm: Optional[str] = None
        self._layouts_tried = 0
        self._total_packages = total_packages
        self._best_placed: Optional[int] = None
        self._best_volume: Optional[float] = None
        self._layouts_planned: Optional[int] = None
        self._activity: Optional[str] = None
        self._search: Optional[dict] = None
        self._best: Optional[Numbers] = None     # cách tốt nhất đã qua kiểm (ba số của cùng một cách xếp)
        self._trace = ProgressTrace()

    def stage(self, stage: str, algorithm: Optional[str] = None) -> None:
        if stage not in STAGES:
            return
        with self._lock:
            self._stage = stage
            self._algorithm = algorithm if stage in (BUILDING, IMPROVING) else None
            if stage == IMPROVING:
                self._search = None              # chuỗi mới: số của chuỗi trước không còn đúng
            elif stage == SELECTING and self._best is not None:
                self._trace.settle(self._elapsed(), self._best)

    def layout_done(self, layout: Any) -> None:
        """Một cách xếp đã dựng xong: đếm, và giữ max số kiện xếp được / lấp đầy (hai max độc lập)."""
        placed, volume, length = layout_totals(layout)
        numbers = Numbers.of(placed, volume, length)
        with self._lock:
            self._layouts_tried += 1
            if placed is not None and (self._best_placed is None or placed > self._best_placed):
                self._best_placed = placed
            if volume is not None and (self._best_volume is None or volume > self._best_volume):
                self._best_volume = volume
            if numbers is not None:
                if numbers.better_than(self._best):
                    self._best = numbers
                self._trace.offer(self._elapsed(), numbers)

    def layouts_planned(self, count: int) -> None:
        """Còn dự định dựng `count` cách nữa, tính từ số cách đã dựng."""
        with self._lock:
            self._layouts_planned = self._layouts_tried + count

    def activity(self, name: Optional[str]) -> None:
        """Việc đang làm thêm trong giai đoạn hiện tại; None hay tên lạ là không có."""
        with self._lock:
            self._activity = name if name in ACTIVITIES else None

    def search(self, sample: dict) -> None:
        """Số đang chạy của chuỗi tìm kiếm (search_progress.SearchProgress); mẫu có đủ ba số thì tính vào vệt."""
        numbers = Numbers.of(sample["placed"], sample["volume_percent"], sample["used_length_cm"])
        with self._lock:
            self._search = dict(sample)
            if numbers is not None:
                self._trace.offer(self._elapsed(), numbers)

    def _elapsed(self) -> float:
        return self._clock() - self._started

    def snapshot(self) -> Optional[dict]:
        """Tiến độ hiện tại (chưa có updated_at); None khi bộ giải chưa báo gì."""
        with self._lock:
            if self._stage is None:
                return None
            snap = {
                "stage": self._stage,
                "algorithm": self._algorithm,
                "layouts_tried": self._layouts_tried,
                "total_packages": self._total_packages,
                "best_placed_count": self._best_placed,
                "best_volume_percent": self._best_volume,
            }
            extra = {
                "layouts_planned": self._layouts_planned,
                "best_used_length_cm": self._best.used_length_cm if self._best is not None else None,
                "activity": self._activity,
                "search": dict(self._search) if self._search is not None else None,
                "trace": self._trace.points() or None,
            }
            snap.update((key, value) for key, value in extra.items() if value is not None)
            return snap


_CURRENT: ContextVar[Optional[ProgressReporter]] = ContextVar("optimization_job_progress", default=None)


def activate(reporter: ProgressReporter) -> Token:
    return _CURRENT.set(reporter)


def deactivate(token: Token) -> None:
    try:
        _CURRENT.reset(token)
    except Exception:  # token của ngữ cảnh khác: chỉ cần không làm hỏng job
        _CURRENT.set(None)


def current() -> Optional[ProgressReporter]:
    return _CURRENT.get()


def notify(callback: Optional[Callable[..., Any]], *args: Any) -> None:
    """Gọi một hàm nhận tiến độ. Không có hàm thì thôi; hàm lỗi chỉ được log, lần chạy đi tiếp."""
    if callback is None:
        return
    try:
        callback(*args)
    except Exception:
        logger.debug("job_progress callback ignored", exc_info=True)


def _report(name: str, *args: Any) -> None:
    """Báo cho bộ báo của job đang chạy (không có bộ báo thì không làm gì)."""
    notify(getattr(_CURRENT.get(), name, None), *args)


def stage(name: str, algorithm: Optional[str] = None) -> None:
    """Bộ giải chuyển sang một giai đoạn."""
    _report("stage", name, algorithm)


def layout_done(layout: Any) -> None:
    """Bộ giải vừa dựng xong một cách xếp."""
    _report("layout_done", layout)


def layouts_planned(count: int) -> None:
    """Bộ giải sắp dựng thêm `count` cách xếp."""
    _report("layouts_planned", count)


def activity(name: Optional[str]) -> None:
    """Bộ giải đang làm thêm một việc trong giai đoạn hiện tại (ACTIVITIES); None là đã xong việc đó."""
    _report("activity", name)


def search(sample: dict) -> None:
    """Chuỗi tìm kiếm vừa có số mới (search_progress.SearchProgress)."""
    _report("search", sample)


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


class ProgressWriter:
    """Ghi snapshot xuống DB khi nó đổi. `write(progress) -> bool` trả True khi đã ghi được.

    Mọi lỗi ghi chỉ được log: không đụng lease, không đặt `lost`, không làm hỏng job.
    """

    def __init__(self, reporter: ProgressReporter, write: Callable[[dict], Any],
                 interval: float = PROGRESS_WRITE_SECONDS, clock: Callable[[], str] = _utc_now_iso):
        self.reporter = reporter
        self._write = write
        self.interval = interval
        self._clock = clock
        self._lock = threading.Lock()
        self._last_written: Optional[dict] = None
        self._closed = False

    def flush(self) -> bool:
        """Ghi snapshot nếu nó khác lần đã ghi. True khi có ghi."""
        try:
            with self._lock:
                if self._closed:
                    return False
                snap = self.reporter.snapshot()
                if snap is None or snap == self._last_written:
                    return False
                payload = dict(snap, updated_at=self._clock())
                if self._write(payload) is False:
                    return False  # hàng bị khoá / job không còn RUNNING: thử lại ở nhịp sau
                self._last_written = snap
                return True
        except Exception as exc:
            logger.warning("optimization_progress stage=write_failed exception_type=%s", type(exc).__name__)
            return False

    def close(self) -> None:
        """Sau close() không ghi gì nữa (job đã / sắp ở trạng thái cuối)."""
        with self._lock:
            self._closed = True

    def loop(self, stop: threading.Event) -> None:
        while not stop.wait(self.interval):
            self.flush()
