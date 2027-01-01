"""
Nối lõi xếp mới (`app/ml/lmai/r3_core.py`, Python + Numba) vào chuỗi tìm kiếm của gói PRO và ULTIMATE, sau cờ
`PACKING_LOI_MOI` (mặc định bật).

`review3_plans.run_chain` gọi `search` ở đúng chỗ của chuỗi SA (PRO) / Lumo Ultimate (ULTIMATE): cùng phần giờ, cùng bộ
giữ phương án, cùng hạt giống. Lõi nhận sẵn các bản dựng M9 của job, kiểm từng bản bằng trọng tài của lmai rồi tìm
tiếp, nên kết quả không kém bản dựng nào của gói BASIC. Phần sau chuỗi (dồn nén / xếp nốt, luật của service cho từng
phương án) là phần chung ở `run_chain`, lõi mới không được miễn bước nào.

Kiên nhẫn khi còn thiếu kiện: hết phần giờ thường mà vẫn còn kiện chưa xếp thì lõi chạy tiếp tới trần riêng
(`R3_PRO_PATIENCE_SEC`, `R3_ULTIMATE_PATIENCE_SEC`), dừng ngay khi có cách xếp đủ kiện rồi làm gọn thêm `POLISH_SEC` giây.
Job đủ kiện trong phần giờ thường thì không chạy lâu hơn, job chắc chắn không xếp đủ được (quá tải, kiện quá cỡ) cũng vậy.

ULTIMATE luôn làm đúng các lượt của PRO trước (cùng hạt giống, cùng số giây, kể cả phần kiên nhẫn) rồi mới tìm tiếp từ bản
tốt nhất; bộ giữ chỉ đổi khi có bản hơn, nên gói cao không kém gói thấp (hai lần chạy dừng theo đồng hồ vẫn có thể lệch nhau
chút ít). Bản dựng M9 đã đủ kiện mà lượt đầu chưa hơn được — chuyến vài trăm kiện — thì phần giờ còn lại trả cho chuỗi Lumo
Ultimate cũ, vốn sửa từng chút từ chính bản M9.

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

LEGS = 6                # số lượt nối tiếp nhiều nhất của một job: bộ hạt giống của `search` chia đều cho chúng
POLISH_SEC = 3.0        # vừa tìm ra cách xếp đủ kiện ở phần kiên nhẫn: làm gọn thêm chừng này rồi thôi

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
           first_sec: Optional[float] = None, min_sec: float = 0.0, patient_end: Optional[float] = None,
           first_patient_sec: Optional[float] = None):
    """Tìm phương án cho bài `lm` bằng lõi mới tới mốc `chain_end` (hoặc sau `max_evals` lượt), đưa mọi phương án hợp lệ
    vào bộ giữ `pool`. `built`: LmaiBuild của M9. `patient_end`: còn kiện chưa xếp thì được chạy tiếp tới mốc này.

    `first_sec`, `first_patient_sec`: hai phần giờ của gói thấp hơn; có thì làm đúng các lượt của gói đó trước rồi tìm tiếp.
    `min_sec`: lượt ngắn hơn thì không mở. `seeds`: lượt nối tiếp thứ k dùng các hạt giống ở vị trí k, k + LEGS, k + 2·LEGS…
    (nhiều hơn một thì chạy cùng lúc). Dừng theo `max_evals` (test) thì chỉ có một lượt.

    Trả (phương án tốt nhất, số lượt) như hai chuỗi cũ, hoặc None khi job phải chạy chuỗi cũ. `handed` ở phần số lượt: lõi
    không hơn bản M9 đủ kiện, nơi gọi cho chuỗi cũ chạy nốt."""
    begin, ready = time.monotonic(), pool.best()
    split = max_evals is None and first_sec is not None and begin + first_sec + min_sec <= chain_end
    evals = _legs(lm, list(built.lm_results.values()), pool, begin + first_sec if split else chain_end, seeds[0::LEGS], max_evals)
    if evals is None:
        return None
    # Bộ giữ chỉ đổi bản tốt nhất khi có bản hơn hẳn.
    handed = split and ready is not None and ready.complete and pool.best() is ready

    def more(leg: int, end: float, until_full: bool = False) -> int:
        if end - time.monotonic() < min_sec:
            return 0
        top = pool.best()
        start = [top.data] if top is not None else list(built.lm_results.values())
        return _legs(lm, start, pool, end, seeds[leg::LEGS], None, until_full) or 0

    def patient(leg: int, end: Optional[float]) -> int:
        if end is None or _full(pool) or end - time.monotonic() < min_sec or not _may_hold_all(lm):
            return 0
        done = more(leg, end, until_full=True)
        return done + (more(leg + 1, min(end, time.monotonic() + POLISH_SEC)) if _full(pool) else 0)

    if max_evals is None and not handed:
        if split:       # phần kiên nhẫn của gói thấp hơn, rồi tới phần riêng của gói này
            low = None if first_patient_sec is None or patient_end is None else min(begin + first_patient_sec, patient_end)
            evals += patient(1, low)
            evals += patient(3, patient_end)
            evals += more(5, chain_end)
        else:
            evals += patient(1, patient_end)
    best = pool.best()
    return best.data if best is not None else None, SimpleNamespace(evaluations=evals, handed=handed)


def _full(pool) -> bool:
    best = pool.best()
    return best is not None and best.complete


def _may_hold_all(lm) -> bool:
    try:
        return _core().may_hold_all(lm)
    except Exception as exc:    # không hỏi được thì cứ như không thể: job chạy đúng phần giờ thường
        logger.warning("Lõi xếp mới không xét được sức chứa của bài: %s", exc)
        return False


def probe(lm, layout, end: float, seed: int):
    """Một lượt ngắn của lõi từ cách xếp `layout` tới mốc `end`, cho việc xếp thử một xe. Trả (lõi có chạy
    được không, phương án tốt nhất `PlanView` đã qua trọng tài của lmai hoặc None). Một luồng, không trao đổi với lượt nào khác."""
    from app.ml.lmai import r3_plan

    pool = r3_plan.PlanPool(wanted=1)       # chỉ hỏi có xếp đủ không: thiếu phương án khác thì không lấn sang giờ kiểm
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


def _legs(lm, built: list, pool, chain_end: float, seeds: Sequence[int], max_evals: Optional[int],
          until_full: bool = False) -> Optional[int]:
    """Các lượt chạy cùng lúc tới `chain_end`, mỗi lượt một hạt giống; `pool` nhận phương án của mọi lượt. Dừng theo giờ thì
    các lượt trao nhau cách dựng tốt nhất qua một `Board`. Lượt đầu chạy ở luồng của job và luôn được chạy: lỗi gì ở các lượt
    phụ cũng chỉ mất lượt phụ. Trả tổng số lượt dựng, None khi không lượt nào chạy được."""
    extra = _take_extra(len(seeds) - 1) if _ready else 0
    if extra <= 0:
        return _leg(lm, built, pool, chain_end, seeds[0], max_evals, until_full=until_full)
    given, pools, others, threads, board = [], [], [], None, None
    try:
        try:
            # Bộ giữ không an toàn luồng: mỗi lượt phụ một bộ riêng, bắt đầu từ những gì `pool` đang giữ.
            given = pool.kept()
            # Trọng tài kiểm lần lượt từng bản đưa sẵn: lượt đầu kiểm đủ, lượt phụ chỉ cần bản tốt nhất để không kiểm trùng.
            top = pool.best()
            start = [top.data] if top is not None and top.data is not None else built
            board = _board() if max_evals is None else None
            threads = ThreadPoolExecutor(extra, thread_name_prefix="loi-xep-moi-luot")
            for seed in seeds[1:extra + 1]:
                own = type(pool)()
                for view in given:
                    own.add(view)
                others.append(threads.submit(contextvars.copy_context().run, _leg, lm, start, own, chain_end, seed,
                                             max_evals, board, until_full))
                pools.append(own)
        except Exception as exc:    # hết luồng, hết bộ nhớ…: chạy với những lượt đã mở được, bỏ việc còn nằm chờ
            logger.warning("Lõi xếp mới chỉ mở thêm được %d/%d lượt (%s: %s)", len(others), extra, type(exc).__name__, exc)
            if threads is not None:
                threads.shutdown(wait=False, cancel_futures=True)
        evals = [_leg(lm, built, pool, chain_end, seeds[0], max_evals, board, until_full)]
        # Gộp theo thứ tự hạt giống, không theo lượt nào xong trước, nên dừng theo số lượt thì kết quả tất định.
        known = {id(view) for view in given}
        for own, other in zip(pools, others):
            if other.cancelled():
                continue
            try:
                evals.append(other.result())
                for view in own.kept():
                    if id(view) not in known:
                        pool.add(view)
            except Exception as exc:
                logger.warning("Lõi xếp mới bỏ kết quả của một lượt phụ (%s: %s)", type(exc).__name__, exc)
    finally:
        try:
            if threads is not None:
                threads.shutdown()      # lượt nào còn chạy cũng dừng ở `chain_end`; luồng của nó chưa trả thì chưa cấp cho job khác
        finally:
            _give_back(extra)
    ran = [n for n in evals if n is not None]
    return sum(ran) if ran else None


def _leg(lm, built: list, pool, chain_end: float, seed: int, max_evals: Optional[int], board=None,
         until_full: bool = False) -> Optional[int]:
    """Một lượt của lõi, từ các bản dựng `built`. Trả số lượt dựng, None khi lõi không chạy được."""
    if not _ready:
        start_warm_up()     # dịch vụ khởi động không qua lifespan (script, test): lần chạy sau sẽ dùng được
        logger.warning("Lõi xếp mới chưa dùng được (%s): chạy chuỗi cũ", _reason)
        return None
    try:
        limit = None if max_evals is not None else chain_end - time.monotonic()
        res = _core().solve_core(lm, limit, seed=seed, max_evals=max_evals, pool=pool,
                                 built=built, board=board, until_full=until_full)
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
