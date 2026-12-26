"""
Nối lõi xếp mới (`app/ml/lmai/r3_core.py`, Python + Numba) vào chuỗi tìm kiếm của gói PRO và ULTIMATE, sau cờ
`PACKING_LOI_MOI` (mặc định tắt).

`review3_plans.run_chain` gọi `search` ở đúng chỗ của chuỗi SA (PRO) / Lumo Ultimate (ULTIMATE): cùng phần giờ, cùng bộ
giữ phương án, cùng hạt giống. Lõi nhận sẵn các bản dựng M9 của job, kiểm từng bản bằng trọng tài của lmai rồi tìm
tiếp, nên kết quả không kém bản dựng nào của gói BASIC. Phần sau chuỗi (dồn nén / xếp nốt, luật của service cho từng
phương án) là phần chung ở `run_chain`, lõi mới không được miễn bước nào.

ULTIMATE chia phần giờ của mình (`first_sec`): lượt đầu y hệt lượt của PRO, nên gói cao không trả bản kém gói thấp (một mạch 30
giây đi đường khác hẳn mạch 8 giây, không phải là đi tiếp). Bản dựng M9 đã đủ kiện mà lượt đầu chưa hơn được — chuyến vài
trăm kiện — thì phần giờ còn lại trả cho chuỗi Lumo Ultimate cũ, vốn sửa từng chút từ chính bản M9; không thì chạy thêm một lượt từ
hạt giống khác. Chuyến trên `LARGE` kiện mà M9 còn để kiện ở ngoài thì không chia: ở cỡ đó 8 giây chỉ được chừng mười lượt dựng,
chia ra thì xếp được ít kiện hơn hẳn (đo 26/12 trên đề 500 kiện: 455 so với 474 và 469 kiện).

Lõi mới không bao giờ làm hỏng job: thiếu numba, chưa biên dịch xong, bài quá lớn, dữ liệu trọng tài không nhận hay lỗi
bất kỳ thì `search` ghi cảnh báo và trả None, job chạy chuỗi cũ.

Lần chạy đầu của lõi phải biên dịch một đến hai phút (sau đó đọc bản đã biên dịch ở thư mục cache, dưới một giây) nên
`start_warm_up` biên dịch ở luồng nền ngay khi dịch vụ khởi động. Mỗi tiến trình uvicorn tự làm việc này: job chạy ở luồng
của chính tiến trình đó, các tiến trình phụ của `parallel_pool` không chạy lõi.
"""
from __future__ import annotations

import logging
import threading
import time
from types import SimpleNamespace
from typing import Optional, Sequence

from app.config.settings import settings

logger = logging.getLogger("uvicorn.error")     # logger duy nhất hiện mức INFO khi chạy bằng uvicorn, như config/diagnostics.py

LARGE = 300     # kiện; cũng là mốc LoadMasterService cho job thêm giờ

_lock = threading.Lock()
_thread: Optional[threading.Thread] = None
_ready = False
_reason = "chưa biên dịch xong"     # vì sao chưa dùng được, cho dòng cảnh báo của job


def _core():
    from app.ml.lmai import r3_core

    return r3_core


def _compile() -> None:
    global _ready, _reason
    t0 = time.monotonic()
    try:
        _core().warm_up()
    except Exception as exc:  # thiếu numba, biên dịch hỏng… : dịch vụ vẫn chạy bằng chuỗi cũ
        _reason = f"{type(exc).__name__}: {exc}"
        logger.warning("Lõi xếp mới không dùng được, mọi job chạy chuỗi cũ: %s", _reason)
    else:
        _ready = True
        logger.info("Lõi xếp mới đã biên dịch xong sau %.1fs", time.monotonic() - t0)


def start_warm_up() -> None:
    """Biên dịch lõi ở luồng nền, một lần cho mỗi tiến trình. Cờ tắt thì không làm gì, không nạp cả numba."""
    global _thread
    if not settings.PACKING_LOI_MOI:
        return
    with _lock:
        if _thread is None:
            _thread = threading.Thread(target=_compile, name="loi-xep-moi", daemon=True)
            _thread.start()


def wait_ready(timeout: Optional[float] = None) -> bool:
    """Chờ biên dịch xong rồi trả lõi dùng được chưa. Cho test và script đo: job không bao giờ chờ."""
    start_warm_up()
    if _thread is not None:
        _thread.join(timeout)
    return _ready


def search(lm, built, pool, chain_end: float, seeds: Sequence[int], max_evals: Optional[int] = None,
           first_sec: Optional[float] = None, min_sec: float = 0.0):
    """Tìm phương án cho bài `lm` bằng lõi mới tới mốc `chain_end` (hoặc sau `max_evals` lượt), đưa mọi phương án hợp lệ
    vào bộ giữ `pool`. `built`: LmaiBuild của M9. `first_sec`: lượt đầu chỉ chạy chừng ấy giây, phần còn lại (từ `min_sec`
    giây trở lên) là lượt thứ hai; mỗi lượt một hạt giống của `seeds`. Trả (phương án tốt nhất, số lượt) như hai chuỗi cũ,
    hoặc None khi job phải chạy chuỗi cũ. `handed` ở phần số lượt: lõi không hơn bản M9 đủ kiện, nơi gọi cho chuỗi cũ chạy nốt."""
    ready = pool.best()
    full = ready is not None and ready.complete
    split = (max_evals is None and first_sec is not None and time.monotonic() + first_sec + min_sec <= chain_end
             and (full or len(lm.packages) <= LARGE))
    end = time.monotonic() + first_sec if split else chain_end
    evals = _leg(lm, list(built.lm_results.values()), pool, end, seeds[0], max_evals)
    if evals is None:
        return None
    # Bộ giữ chỉ đổi bản tốt nhất khi có bản hơn hẳn.
    handed = split and full and pool.best() is ready
    if split and not handed and chain_end - time.monotonic() >= min_sec:
        evals += _leg(lm, [pool.best().data], pool, chain_end, seeds[1], None) or 0
    best = pool.best()
    return best.data if best is not None else None, SimpleNamespace(evaluations=evals, handed=handed)


def _leg(lm, built: list, pool, chain_end: float, seed: int, max_evals: Optional[int]) -> Optional[int]:
    """Một lượt của lõi, từ các bản dựng `built`. Trả số lượt dựng, None khi lõi không chạy được."""
    if not _ready:
        start_warm_up()     # dịch vụ khởi động không qua lifespan (script, test): lần chạy sau sẽ dùng được
        logger.warning("Lõi xếp mới chưa dùng được (%s): chạy chuỗi cũ", _reason)
        return None
    try:
        limit = None if max_evals is not None else chain_end - time.monotonic()
        res = _core().solve_core(lm, limit, seed=seed, max_evals=max_evals, pool=pool,
                                 built=built)
    except Exception as exc:  # lõi hỏng không được làm hỏng job
        logger.warning("Lõi xếp mới hỏng (%s: %s): chạy chuỗi cũ", type(exc).__name__, exc, exc_info=True)
        return None
    st = res.stats
    if st.get("input"):
        logger.warning("Lõi xếp mới không nhận dữ liệu của bài (%s): chạy chuỗi cũ", ", ".join(map(str, st["input"])))
        return None
    if st.get("rejected"):
        logger.warning("Lõi xếp mới: trọng tài từ chối %d cách xếp của lõi", st["rejected"])
    if st.get("built_rejected"):
        logger.warning("Lõi xếp mới: trọng tài từ chối %d bản dựng đưa sẵn", st["built_rejected"])
    logger.info("Lõi xếp mới: %d lượt, %.1fs (dừng vì %s), nhận %s bản dựng đưa sẵn, phương án thắng từ %s",
                res.evals, res.wall_s, st.get("stop"), st.get("built"), st.get("source"))
    return res.evals
