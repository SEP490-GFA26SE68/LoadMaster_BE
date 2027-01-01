"""
Nối lõi xếp mới (`app/ml/lmai/r3_core.py`, Python + Numba) vào chuỗi tìm kiếm của gói PRO và ULTIMATE, sau cờ
`PACKING_LOI_MOI` (mặc định bật).

`review3_plans.run_chain` gọi `search` ở đúng chỗ của chuỗi SA (PRO) / Lumo Ultimate (ULTIMATE): cùng phần giờ, cùng bộ
giữ phương án, cùng hạt giống. Lõi nhận sẵn các bản dựng M9 của job, kiểm từng bản bằng trọng tài của lmai rồi tìm
tiếp, nên kết quả không kém bản dựng nào của gói BASIC. Phần sau chuỗi (dồn nén / xếp nốt, luật của service cho từng
phương án) là phần chung ở `run_chain`, lõi mới không được miễn bước nào.

ULTIMATE chia phần giờ của mình (`first_sec`) khi bản dựng M9 đã đủ kiện: lượt đầu cùng hạt giống và cùng số giây với
lượt của PRO, nên gói cao hiếm khi kém gói thấp (một mạch 30 giây đi đường khác hẳn mạch 8 giây, không phải là đi tiếp;
hai lần chạy dừng theo đồng hồ vẫn có thể lệch nhau). Lượt đầu chưa hơn được bản M9 — chuyến vài trăm kiện — thì phần giờ
còn lại trả cho chuỗi Lumo Ultimate cũ, vốn sửa từng chút từ chính bản M9; không thì chạy thêm một lượt từ hạt giống khác.
M9 còn để kiện ở ngoài thì không chia: một lượt dài xếp thêm được nhiều kiện hơn (đo 26/12 trên 144 bài và hai đề 500 kiện).

`PACKING_LOI_MOI_SO_LUOT` lớn hơn 1: mỗi lượt nói trên là chừng ấy lượt chạy cùng lúc trong cùng số giây, mỗi lượt một hạt
giống và một bộ giữ riêng, rồi gộp lại lấy bản tốt nhất. Hạt nhân đã biên dịch nhả GIL nên các luồng của một tiến trình chạy
thật song song. Lượt đầu là đúng lượt duy nhất khi đặt 1. Các job chạy chồng nhau chia nhau số luồng phụ đó, job nào cũng được
ít nhất một lượt, không chờ.

Lõi mới không bao giờ làm hỏng job: thiếu numba, chưa biên dịch xong, bài quá lớn, dữ liệu trọng tài không nhận hay lỗi
bất kỳ thì `search` ghi cảnh báo và trả None, job chạy chuỗi cũ.

Lần chạy đầu của lõi phải biên dịch một đến hai phút (sau đó đọc bản đã biên dịch ở thư mục cache, dưới một giây) nên
`start_warm_up` biên dịch ở luồng nền ngay khi dịch vụ khởi động. Mỗi tiến trình uvicorn tự làm việc này: job chạy ở luồng
của chính tiến trình đó, các tiến trình phụ của `parallel_pool` không chạy lõi.
"""
from __future__ import annotations

import contextvars
import logging
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace
from typing import Optional, Sequence

from app.config.settings import settings

logger = logging.getLogger("uvicorn.error")     # logger duy nhất hiện mức INFO khi chạy bằng uvicorn, như config/diagnostics.py

_lock = threading.Lock()
_thread: Optional[threading.Thread] = None
_ready = False
_reason = "chưa biên dịch xong"     # vì sao chưa dùng được, cho dòng cảnh báo của job
_extra_busy = 0     # số luồng phụ mọi job của tiến trình đang dùng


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
    giây trở lên) là lượt thứ hai. `seeds`: hạt giống của lượt đầu ở vị trí chẵn, của lượt thứ hai ở vị trí lẻ; nhiều hơn hai
    hạt giống thì mỗi lượt chạy song song chừng ấy hạt giống của nó. Trả (phương án tốt nhất, số lượt) như hai chuỗi cũ,
    hoặc None khi job phải chạy chuỗi cũ. `handed` ở phần số lượt: lõi không hơn bản M9 đủ kiện, nơi gọi cho chuỗi cũ chạy nốt."""
    ready = pool.best()
    split = (max_evals is None and first_sec is not None and time.monotonic() + first_sec + min_sec <= chain_end
             and ready is not None and ready.complete)
    end = time.monotonic() + first_sec if split else chain_end
    evals = _legs(lm, list(built.lm_results.values()), pool, end, seeds[::2], max_evals)
    if evals is None:
        return None
    # Bộ giữ chỉ đổi bản tốt nhất khi có bản hơn hẳn.
    handed = split and pool.best() is ready
    if split and not handed and chain_end - time.monotonic() >= min_sec:
        evals += _legs(lm, [pool.best().data], pool, chain_end, seeds[1::2], None) or 0
    best = pool.best()
    return best.data if best is not None else None, SimpleNamespace(evaluations=evals, handed=handed)


def probe(lm, layout, end: float, seed: int):
    """Một lượt ngắn của lõi từ cách xếp `layout` tới mốc `end`, cho việc xếp thử một xe. Trả (lõi có chạy
    được không, phương án tốt nhất `PlanView` đã qua trọng tài của lmai hoặc None). Một luồng, không trao đổi với lượt nào khác."""
    from app.ml.lmai import r3_plan

    pool = r3_plan.PlanPool()
    evals = _leg(lm, [layout] if layout else [], pool, end, seed, None)
    return evals is not None, pool.best()


def _take_extra(wanted: int) -> int:
    """Xin `wanted` luồng phụ, trả số được cấp (không chờ). Mọi job cộng lại không quá PACKING_LOI_MOI_SO_LUOT − 1."""
    global _extra_busy
    with _lock:
        got = max(0, min(wanted, settings.PACKING_LOI_MOI_SO_LUOT - 1 - _extra_busy))
        _extra_busy += got
        return got


def _give_back(count: int) -> None:
    global _extra_busy
    with _lock:
        _extra_busy -= count


def _board():
    """Bảng để các lượt trao nhau cách dựng tốt nhất; không tạo được thì None, mỗi lượt tự tìm."""
    try:
        return _core().Board()
    except Exception as exc:
        logger.warning("Lõi xếp mới chạy không có bảng trao đổi: %s", exc)
        return None


def _legs(lm, built: list, pool, chain_end: float, seeds: Sequence[int], max_evals: Optional[int]) -> Optional[int]:
    """Các lượt chạy cùng lúc tới `chain_end`, mỗi lượt một hạt giống; `pool` nhận phương án của mọi lượt. Dừng theo giờ thì
    các lượt trao nhau cách dựng tốt nhất qua một `Board`. Lượt đầu chạy ở luồng của job. Trả tổng số lượt dựng, None khi không lượt nào chạy được."""
    extra = _take_extra(len(seeds) - 1) if _ready else 0
    if extra <= 0:
        return _leg(lm, built, pool, chain_end, seeds[0], max_evals)
    try:
        # Bộ giữ không an toàn luồng: mỗi lượt phụ một bộ riêng, bắt đầu từ những gì `pool` đang giữ.
        given = pool.kept()
        # Trọng tài kiểm lần lượt từng bản đưa sẵn: lượt đầu kiểm đủ, lượt phụ chỉ cần bản tốt nhất để không kiểm trùng.
        top = pool.best()
        start = [top.data] if top is not None and top.data is not None else built
        board = _board() if max_evals is None else None
        pools = []
        for _ in range(extra):
            own = type(pool)()
            for view in given:
                own.add(view)
            pools.append(own)
        with ThreadPoolExecutor(extra, thread_name_prefix="loi-xep-moi-luot") as threads:
            others = []
            try:
                for own, seed in zip(pools, seeds[1:]):
                    others.append(threads.submit(contextvars.copy_context().run, _leg, lm, start, own, chain_end, seed,
                                                 max_evals, board))
            except RuntimeError as exc:     # máy hết luồng: chạy với những lượt đã mở được, bỏ việc còn nằm chờ
                logger.warning("Lõi xếp mới chỉ mở thêm được %d/%d lượt: %s", len(others), extra, exc)
                threads.shutdown(wait=False, cancel_futures=True)
            evals = [_leg(lm, built, pool, chain_end, seeds[0], max_evals, board)]
            evals += [f.result() for f in others if not f.cancelled()]
    finally:
        _give_back(extra)
    # Gộp theo thứ tự hạt giống, không theo lượt nào xong trước, nên dừng theo số lượt thì kết quả tất định.
    known = {id(view) for view in given}
    for own in pools:
        for view in own.kept():
            if id(view) not in known:
                pool.add(view)
    ran = [n for n in evals if n is not None]
    return sum(ran) if ran else None


def _leg(lm, built: list, pool, chain_end: float, seed: int, max_evals: Optional[int], board=None) -> Optional[int]:
    """Một lượt của lõi, từ các bản dựng `built`. Trả số lượt dựng, None khi lõi không chạy được."""
    if not _ready:
        start_warm_up()     # dịch vụ khởi động không qua lifespan (script, test): lần chạy sau sẽ dùng được
        logger.warning("Lõi xếp mới chưa dùng được (%s): chạy chuỗi cũ", _reason)
        return None
    try:
        limit = None if max_evals is not None else chain_end - time.monotonic()
        res = _core().solve_core(lm, limit, seed=seed, max_evals=max_evals, pool=pool,
                                 built=built, board=board)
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
    if st.get("lost"):
        logger.warning("Lõi xếp mới: hết giờ trước khi kiểm xong cách xếp tốt nhất của lõi, trả bản đã kiểm trước đó")
    logger.info("Lõi xếp mới: %d lượt, %.1fs (dừng vì %s), %d/%d kiện, nhận %s bản dựng đưa sẵn, phương án thắng từ %s",
                res.evals, res.wall_s, st.get("stop"), len(res.placements), len(lm.packages), st.get("built"), st.get("source"))
    return res.evals
