"""
Nhóm tiến trình dùng chung cho các việc độc lập của một job tối ưu (cờ OPTIMIZATION_PARALLEL_WORKERS).

Một job chạy trong asyncio.to_thread của tiến trình uvicorn nên phần tính toán Python bị GIL giữ trên một nhân. Cờ N > 0
cho tối đa N tiến trình phụ cho cả tiến trình uvicorn (mọi job cộng lại) chạy cùng lúc các việc độc lập của một job: chuỗi
Lumo Ultimate A / B / C (lmai_ultimate), chuỗi SA lmai A / B / C (lmai_sa), các lượt dựng M9 (lmai_builder). Mỗi việc
giữ nguyên ngân sách và seed, kết quả gom theo đúng thứ tự cũ → phương án như chạy lần lượt. 0 = như cũ: mọi thứ lần lượt
trong luồng của job, không tạo tiến trình nào (nơi gọi không tới mô-đun này ngoài `enabled()`).

- Nhóm: ProcessPoolExecutor(max_workers=N), context spawn ở mọi hệ điều hành (không fork: uvicorn có thread; Windows chỉ
  có spawn — cùng một cách chạy ở máy dev, CI và VPS). Tạo lười ở lần cần đầu tiên, hoặc lúc app khởi động
  (`start_warm_up`, để job đầu không chịu thời gian khởi động tiến trình); đóng lúc app tắt (`shutdown`). Việc chạy ở
  app/ml/lmai_worker.py — mô-đun chỉ import lmai nên tiến trình phụ nhẹ.
- Chỗ: một bộ đếm N chỗ dùng chung (semaphore). Việc nào không xin được chỗ ngay (job khác đang dùng đủ N) thì `submit`
  trả None và nơi gọi chạy việc đó lần lượt trong luồng hiện tại như cũ — không xếp hàng chờ làm trễ job. Chỗ chỉ trả khi
  việc thật sự xong (kể cả việc đã bị bỏ vì quá hạn) nên số tiến trình bận không bao giờ quá N.
- Lỗi: tiến trình phụ chết / nhóm hỏng (BrokenProcessPool), lỗi pickle, lỗi trong việc → một dòng WARN, `gather` trả việc
  đó trong danh sách phải chạy lại để nơi gọi chạy lại tại chỗ; nhóm hỏng bị bỏ và tạo lại ở lần cần sau. Job không bao giờ
  hỏng vì song song.
- Hạn chót: tiến trình phụ nhận số giây còn lại (lmai_worker.chain_deadline); `gather` chờ tới hạn của bước rồi bỏ kết quả
  muộn.
"""
from __future__ import annotations

import logging
import multiprocessing
import os
import threading
import time
from concurrent.futures import Future, ProcessPoolExecutor, wait
from concurrent.futures.process import BrokenProcessPool
from typing import Any, Callable, Hashable, Optional

from app.config.settings import settings
from app.ml.lmai.deadline import BudgetExpired

logger = logging.getLogger(__name__)

# Tiến trình cha chờ việc ở tiến trình phụ thêm tối đa từng ấy giây sau lúc việc phải xong (gửi kết quả về, lượt cuối của
# chuỗi vượt hạn một chút) — vẫn không quá hạn của cả bước.
WAIT_GRACE_SEC = 1.0
WARM_UP_SEC = 60.0        # chờ tối đa khi khởi động sẵn (spawn + import numpy, lmai)
WARM_UP_PING_SEC = 0.1    # mỗi việc rỗng lúc khởi động giữ tiến trình phụ từng ấy giây (để việc chia đều các tiến trình)


class _Slots:
    """Bộ đếm chỗ dùng chung (semaphore không chờ): `take` không bao giờ chặn; `busy` để ghi log và để test kiểm."""

    def __init__(self, size: int):
        self.size = size
        self._busy = 0
        self._lock = threading.Lock()

    def take(self) -> bool:
        with self._lock:
            if self._busy >= self.size:
                return False
            self._busy += 1
            return True

    def give(self) -> None:
        with self._lock:
            self._busy = max(0, self._busy - 1)

    @property
    def busy(self) -> int:
        return self._busy


_lock = threading.Lock()
_pool: Optional[ProcessPoolExecutor] = None
_slots: Optional[_Slots] = None
_size = 0


def workers() -> int:
    return max(0, int(settings.OPTIMIZATION_PARALLEL_WORKERS or 0))


def enabled() -> bool:
    return workers() > 0


def busy() -> int:
    """Số chỗ đang bận (việc đã gửi, chưa xong)."""
    slots = _slots
    return slots.busy if slots is not None else 0


def _new_pool(size: int) -> ProcessPoolExecutor:
    # numpy của tiến trình này nạp trước, rồi mới đặt biến: OpenBLAS của tiến trình phụ một luồng (mỗi tiến trình một
    # chuỗi — N tiến trình không tranh nhân); không đè nếu máy đã đặt.
    import numpy  # noqa: F401

    os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")
    from app.ml import lmai_worker

    pool = ProcessPoolExecutor(max_workers=size, mp_context=multiprocessing.get_context("spawn"),
                               initializer=lmai_worker.init_worker)
    logger.info("Song song: tạo nhóm %d tiến trình phụ", size)
    return pool


def _state() -> tuple[Optional[ProcessPoolExecutor], Optional[_Slots]]:
    """(nhóm, chỗ) theo cờ hiện tại, tạo nhóm nếu chưa có. Cờ đổi số tiến trình thì đóng nhóm cũ, bộ đếm mới."""
    global _pool, _slots, _size
    size = workers()
    old = None
    with _lock:
        if size != _size:
            old, _pool, _slots, _size = _pool, None, (_Slots(size) if size else None), size
        if size and _pool is None:
            _pool = _new_pool(size)
        pool, slots = _pool, _slots
    if old is not None:
        _close(old)
    return pool, slots


def submit(fn: Callable, *args) -> Optional[Future]:
    """Gửi một việc nếu còn chỗ ngay. None = không gửi (cờ tắt, hết chỗ, không tạo được nhóm, nhóm hỏng) → nơi gọi chạy
    việc đó tại chỗ."""
    if not enabled():
        return None
    try:
        pool, slots = _state()
    except Exception as exc:  # không tạo được nhóm thì chạy lần lượt, không làm hỏng job
        logger.warning("Song song: không tạo được nhóm tiến trình, chạy lần lượt: %s", exc)
        return None
    if pool is None or slots is None or not slots.take():
        return None
    try:
        fut = pool.submit(fn, *args)
    except Exception as exc:  # nhóm đã hỏng / đã đóng
        slots.give()
        _drop(pool, exc)
        return None
    fut.lm_pool = pool
    fut.add_done_callback(lambda _f, s=slots: s.give())
    return fut


def gather(futures: dict[Hashable, Future], until: Optional[float], what: str) -> tuple[dict[Hashable, Any], list]:
    """Chờ các việc đã gửi tới `until` (time.monotonic(); None = chờ tới khi xong). Trả (kết quả theo khoá, khoá phải chạy
    lại tại chỗ — việc lỗi, theo thứ tự của `futures`). Việc chưa xong lúc `until` bị bỏ: kết quả muộn không dùng, chỗ của
    nó trả khi việc dừng."""
    results: dict[Hashable, Any] = {}
    failed: list = []
    if not futures:
        return results, failed
    timeout = None if until is None else max(0.0, until - time.monotonic())
    wait(list(futures.values()), timeout=timeout)
    for key, fut in futures.items():
        if not fut.done():
            cancelled = fut.cancel()
            state = "cancelled_before_start" if cancelled else (
                "late_result_discarded_running" if fut.running() else "late_result_discarded_not_cancelled")
            logger.warning("Song song %s[%s]: %s", what, key, state)
            continue
        try:
            results[key] = fut.result()
        except BudgetExpired:
            logger.warning("Song song %s[%s]: cooperative_timeout, result discarded", what, key)
        except Exception as exc:
            logger.warning("Song song %s[%s]: tiến trình phụ lỗi (%s: %s), chạy lại tại chỗ", what, key,
                           type(exc).__name__, exc)
            if isinstance(exc, BrokenProcessPool):
                _drop(getattr(fut, "lm_pool", None), exc)
            failed.append(key)
    return results, failed


def _drop(pool: Optional[ProcessPoolExecutor], reason) -> None:
    """Bỏ nhóm hỏng (nếu còn là nhóm hiện tại); lần cần sau tạo nhóm mới."""
    global _pool
    if pool is None:
        return
    with _lock:
        if _pool is not pool:
            return
        _pool = None
    logger.warning("Song song: bỏ nhóm tiến trình hỏng (%s), tạo lại ở lần cần sau", reason)
    _close(pool)


def _close(pool: ProcessPoolExecutor) -> None:
    """Đóng nhóm không chờ; dừng luôn các tiến trình phụ còn chạy (việc đã bỏ, app đang tắt)."""
    processes = list((getattr(pool, "_processes", None) or {}).values())
    try:
        pool.shutdown(wait=False, cancel_futures=True)
    except Exception:
        pass
    for process in processes:
        try:
            if process.is_alive():
                process.terminate()
        except Exception:
            pass


def warm_up() -> list[int]:
    """Khởi động sẵn N tiến trình phụ (spawn + initializer). Trả pid các tiến trình đã trả lời; cờ 0 → [].

    Lượt gửi đầu tạo đủ N tiến trình, nhưng tiến trình khởi động xong trước có thể nhận hết các việc rỗng; nên gửi lại
    từng lượt (mỗi việc rỗng giữ tiến trình WARM_UP_PING_SEC) tới khi đủ N tiến trình đã trả lời hoặc hết WARM_UP_SEC."""
    if not enabled():
        return []
    from app.ml import lmai_worker

    seen: set[int] = set()
    end = time.monotonic() + WARM_UP_SEC
    while len(seen) < workers() and time.monotonic() < end:
        futures = {}
        for i in range(workers()):
            fut = submit(lmai_worker.ping, WARM_UP_PING_SEC)
            if fut is None:
                break
            futures[i] = fut
        got, _ = gather(futures, end, "khởi động")
        if not got:
            break
        seen.update(got.values())
    return sorted(seen)


def start_warm_up() -> None:
    """Lúc app khởi động: cờ > 0 thì khởi động sẵn nhóm ở luồng nền (không chặn app); cờ 0 không làm gì."""
    if not enabled():
        return

    def run():
        try:
            t0 = time.monotonic()
            pids = warm_up()
            logger.info("Song song: %d tiến trình phụ sẵn sàng sau %.1fs", len(pids), time.monotonic() - t0)
        except Exception as exc:
            logger.warning("Song song: khởi động sẵn nhóm lỗi, sẽ tạo lại khi job cần: %s", exc)

    threading.Thread(target=run, name="optimize-pool-warm-up", daemon=True).start()


def shutdown() -> None:
    """Lúc app tắt: đóng nhóm, dừng tiến trình phụ. Lần cần sau (nếu có) tạo nhóm mới."""
    global _pool, _slots, _size
    with _lock:
        pool, _pool, _slots, _size = _pool, None, None, 0
    if pool is not None:
        _close(pool)
