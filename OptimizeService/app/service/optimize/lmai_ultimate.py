"""
Lumo Ultimate cho gói ULTIMATE (LoadMaster_AI `models/Lumo-Ultimate`, tên nghiên cứu Lumo-U; bản chép
`app/ml/lmai/lumo_ultimate.py`, `u_lns.py`, `u_search.py`).

Cờ OPTIMIZATION_LUMO_ULTIMATE_ENABLED, chỉ chạy khi PHYSICS_RULES_V2 và PLAN_SCORE_J cùng bật (điều kiện đã đo) và bước EP
đã dựng bằng bộ dựng lmai (M9). Mỗi hồ sơ A / B / C một chuỗi tìm kiếm dựng lại phần đuôi trên bộ dựng lmai:

  - điểm xuất phát: cách xếp M9 tốt nhất theo hồ sơ (Heuristic-4 / EP-DBLF đã dựng) + 5 lời giải đầu của kho 72 lời giải
    học từ dữ liệu chuyên gia (`LUMO_ULTIMATE_PATH`, JSON — không cần torch); 30 % lượt thử lấy lời giải từ kho;
  - LUMO_ULTIMATE_SEC_PER_PROFILE giây mỗi chuỗi (chuyến ≤ SMALL_TRIP_PACKAGES kiện: SMALL_TRIP_SEC giây —
    `seconds_per_profile`), trong hạn min(hạn job, job_start + LMAI_JOB_TARGET_SEC) trừ phần giữ cho bước kiểm;
  - phương án tốt nhất của chuỗi, khi hơn cách xếp M9 tốt nhất của hồ sơ đó, được kiểm bằng luật của service
    (`evaluate_fixed_layout`, như M9 / M10); qua kiểm thì vào danh sách cách xếp với mã LUMO_ULTIMATE.

Có cách xếp qua kiểm → `_advanced_layouts` bỏ Lumo-R1 / R1.1 và SA lmai (cấu hình đã đo ở U8 là M9 + Lumo Ultimate).
Không có (lỗi, hết giờ, mọi chuỗi không hơn M9) → các bước đó chạy như cũ.

Cờ OPTIMIZATION_PARALLEL_WORKERS > 0: ba chuỗi chạy cùng lúc ở nhóm tiến trình dùng chung (parallel_pool), mỗi chuỗi
vẫn LUMO_ULTIMATE_SEC_PER_PROFILE giây, cùng seed — bước này ngắn từ ~3 × lên ~1 × thời gian một chuỗi.
"""
from __future__ import annotations

import logging
import threading
import time
from pathlib import Path
from typing import Optional

from app.config.settings import settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm
from app.ml import lmai_worker
from app.service.optimize import parallel_pool, plan_score
from app.service.optimize.run_seed import chain_seed

logger = logging.getLogger(__name__)

MIN_CHAIN_SEC = 0.5        # chuỗi ngắn hơn thì không chạy
CHECK_MARGIN = 1.5         # phần giữ cho mỗi lần kiểm = CHECK_MARGIN × lần kiểm lâu nhất của M9
# Chuyến nhỏ không cần đủ LUMO_ULTIMATE_SEC_PER_PROFILE mỗi hồ sơ. Đo 04/12/2026 trên bài dev của LoadMaster_AI (seed
# 6.960.000+, cùng seed, so với 10 s): ≤ 12 kiện chạy 4 s giữ 93–96 % phần J hơn M9, J kém 0,3–0,4 (dưới độ lệch giữa
# hai seed cùng chạy 10 s: 1,3–1,7) và không xếp thiếu kiện nào; 3 s có ca kém 11,7 J. 13–20 kiện chạy 4 s chỉ giữ 71 %
# và có ca xếp thiếu kiện nên giữ đủ thời gian. Lumo Ultimate hơn M9 ở gần mọi bài nhỏ nên không bỏ bước này.
SMALL_TRIP_PACKAGES = 12
SMALL_TRIP_SEC = 4.0


def seconds_per_profile(n_packages: int, cap: float) -> float:
    """Thời gian mỗi chuỗi theo số kiện của chuyến: chuyến nhỏ SMALL_TRIP_SEC, không bao giờ quá `cap`."""
    if n_packages <= SMALL_TRIP_PACKAGES:
        return min(cap, SMALL_TRIP_SEC)
    return cap

_lock = threading.Lock()
_model = None


def get_model():
    """Nạp kho một lần cho cả tiến trình (vài chục KB JSON)."""
    global _model
    with _lock:
        if _model is None:
            from app.ml.lmai.lumo_ultimate import LumoUltimate

            path = Path(settings.LUMO_ULTIMATE_PATH)
            _model = LumoUltimate.load(str(path), {"seconds": float(settings.LUMO_ULTIMATE_SEC_PER_PROFILE)})
            logger.info("Lumo Ultimate: nạp %d lời giải từ %s", len(_model.kho), path)
        return _model


def _starts(built):
    """Cách xếp M9 đã dựng dưới dạng (lời giải sa.Sol, PlanResult) — như lmai_sa."""
    from app.ml.lmai.sa import PRESET_DBLF, Sol
    from app.ml.lmai.teacher import presets

    ws = presets(built.lm_problem)   # đúng bộ trọng số đã dựng các cách H4 này (Review 3: PRESETS_R3, bước 4.2)
    out = [(Sol.of(ws[int(name[-1])]), res) for name, res in built.lm_results.items() if name.startswith("H4-")]
    dblf = built.lm_results.get("EP-DBLF")
    if dblf is not None:
        out.append((Sol.of(PRESET_DBLF, buf=1, rot=21), dblf))
    return out


def _search_one(model, lm_problem, profile, deadline: float, starts, seed: int, max_evals: Optional[int]):
    """Một chuỗi tại chỗ. Trả (PlanResult | None, số lượt)."""
    if max_evals is None:
        best, st = model.search(lm_problem, profile, deadline, starts, seed=seed)
    else:   # chỉ cho test: dừng theo số lượt, không theo giờ (như LumoUltimate.solve)
        best, st = model.search(lm_problem, profile, time.monotonic() + lmai_worker.NO_DEADLINE_SEC, starts, seed=seed,
                                max_evals=max_evals)
    return best, st.evaluations


def _search_inline(model, lm_problem, codes, indices, starts, chains_end: float, per_cap: float,
                   max_evals: Optional[int], where: str = "") -> dict:
    """Các chuỗi `indices` lần lượt trong luồng này: chuỗi thứ k được min(per_cap, phần còn lại tới `chains_end` / số
    chuỗi còn lại), ngắn hơn MIN_CHAIN_SEC thì bỏ; seed = `chain_seed(seed của job, vị trí trong codes)` (job không
    có seed: vị trí + 1 như trước). Cờ OPTIMIZATION_PARALLEL_WORKERS = 0 gọi với mọi chuỗi — đúng vòng lặp lần lượt trước đây. Trả {vị trí: (mã, hồ sơ, phương án, số lượt, giây, nơi chạy)}."""
    from app.service.optimize.lmai_sa import _lmai_profile

    chains = {}
    for k, i in enumerate(indices):
        code = codes[i]
        left = chains_end - time.monotonic()
        per = min(per_cap, left / (len(indices) - k))
        if per < MIN_CHAIN_SEC:
            logger.info("Lumo Ultimate[%s] skipped: %.1fs left", code, left)
            continue
        profile = _lmai_profile(code)
        t0 = time.monotonic()
        best, evaluations = _search_one(model, lm_problem, profile, t0 + per, starts,
                                        chain_seed(lm_problem.seed, i), max_evals)
        chains[i] = (code, profile, best, evaluations, time.monotonic() - t0, where)
    return chains


def _search_parallel(model, lm_problem, codes, starts, chains_end: float, per_cap: float, until: float,
                     max_evals: Optional[int]) -> tuple[dict, int, int]:
    """Cờ OPTIMIZATION_PARALLEL_WORKERS > 0: mọi chuỗi bắt đầu cùng lúc ở nhóm tiến trình dùng chung (parallel_pool) nên
    mỗi chuỗi được min(per_cap, phần còn lại) — cùng ngân sách mỗi chuỗi như chạy lần lượt (phần còn lại không phải chia
    cho số chuỗi); tiến trình phụ nhận số giây, tự tính hạn. Chuỗi không xin được chỗ chạy tại chỗ ngay (`_search_inline`
    trên các chuỗi đó), chuỗi lỗi ở tiến trình phụ chạy lại tại chỗ, chuỗi chưa xong lúc `until` bị bỏ. Cùng seed, cùng
    điểm xuất phát với chạy lần lượt. Trả (như `_search_inline`, số chuỗi bị bỏ vì muộn, số chuỗi xong ở tiến trình phụ)."""
    from app.service.optimize.lmai_sa import _lmai_profile

    profiles = [_lmai_profile(code) for code in codes]
    left = chains_end - time.monotonic()
    sent = {}
    if min(per_cap, left) >= MIN_CHAIN_SEC:
        seconds, hard = (min(per_cap, left), left) if max_evals is None else (lmai_worker.NO_DEADLINE_SEC,) * 2
        wall = time.time()
        for i in range(len(codes)):
            fut = parallel_pool.submit(lmai_worker.ultimate_chain, model, lm_problem, profiles[i], seconds, hard, wall,
                                       starts, chain_seed(lm_problem.seed, i), max_evals)
            if fut is None:   # hết chỗ: các chuỗi còn lại chạy tại chỗ
                break
            sent[i] = fut
    chains = _search_inline(model, lm_problem, codes, [i for i in range(len(codes)) if i not in sent], starts,
                            chains_end, per_cap, max_evals, " (tại chỗ)")
    got, failed = parallel_pool.gather(sent, None if max_evals is not None else until, "Lumo Ultimate")
    for i, (best, evaluations, sec) in got.items():
        chains[i] = (codes[i], profiles[i], best, evaluations, sec, " (tiến trình phụ)")
    chains.update(_search_inline(model, lm_problem, codes, failed, starts, chains_end, per_cap, max_evals,
                                 " (chạy lại tại chỗ)"))
    return chains, len(sent) - len(got) - len(failed), len(got)


def run_review3_chain(problem, client, built, deadline: float, max_evals: Optional[int] = None):
    """Review 3 (cờ PACKING_REVIEW3, KE-HOACH-CODE-LAI-REVIEW3 mục 4, 9): MỘT chuỗi Lumo Ultimate mỗi job theo khoá so
    sánh của `r3_plan`, KHÔNG nạp kho lời giải (`LumoUltimate([], [])`, bộ xuất phát mặc định), tối đa
    R3_ULTIMATE_SEARCH_SEC và không quá `deadline` (trừ phần giữ cho bước kiểm và bước dồn nén sau chuỗi). Xem
    `review3_plans.run_chain`."""
    from app.service.optimize.review3_plans import run_chain

    return run_chain(problem, client, built, deadline, "lumo-u", max_evals=max_evals)


def run_lumo_ultimate(problem, client, built, deadline: float, max_evals: Optional[int] = None):
    """`built`: LmaiBuild của M9. Trả MetaResult (layouts mã LUMO_ULTIMATE, tried, evaluations).

    Cờ OPTIMIZATION_PARALLEL_WORKERS > 0: các chuỗi chạy cùng lúc ở tiến trình phụ (`_search_parallel`), kết quả như
    chạy lần lượt; 0: lần lượt như trước. `max_evals` (chỉ cho test): mỗi chuỗi dừng sau từng ấy lượt thay vì theo giờ →
    kết quả tất định, so được hai cách chạy. Cờ PACKING_REVIEW3 bật: `run_review3_chain`."""
    from app.ml.lmai.sa import key_of
    from app.service.optimize.constraint_engine import ConstraintEngine
    from app.service.optimize.lmai_builder import _to_placements, signature
    from app.service.optimize.metaheuristic import MetaResult

    if ConstraintEngine.review3():
        return run_review3_chain(problem, client, built, deadline, max_evals=max_evals)
    out = MetaResult()
    if built is None or built.lm_problem is None or not plan_score.enabled():
        return out
    starts = _starts(built)
    if not starts:   # bài lớn: chưa kịp dựng cách nào của M9 thì cũng không đủ giờ để tìm kiếm
        logger.info("Lumo Ultimate skipped: no M9 start")
        return out
    model = get_model()
    codes = list(plan_score.CANDIDATE_PROFILES)
    reserve = len(codes) * CHECK_MARGIN * max(built.check_sec, 0.5)
    per_cap = seconds_per_profile(len(built.lm_problem.packages), float(settings.LUMO_ULTIMATE_SEC_PER_PROFILE))
    found = []
    evaluations = 0
    t_start = time.monotonic()
    late = pooled = 0
    if parallel_pool.enabled():
        until = min(deadline, deadline - reserve + parallel_pool.WAIT_GRACE_SEC)
        chains, late, pooled = _search_parallel(model, built.lm_problem, codes, starts, deadline - reserve, per_cap,
                                                until, max_evals)
    else:
        chains = _search_inline(model, built.lm_problem, codes, range(len(codes)), starts, deadline - reserve, per_cap,
                                max_evals)
    for i in sorted(chains):
        code, profile, best, n_eval, sec, where = chains[i]
        evaluations += n_eval
        base = max(key_of(res, profile) for _, res in starts)
        mine = key_of(best, profile) if best is not None else None
        logger.info("Lumo Ultimate[%s]: %d lượt, khoá M9 %s → %s, %.1fs%s", code, n_eval, base, mine, sec, where)
        if best is not None and best.verdict.valid and best.placements and mine > base:
            found.append((code, best, sec))
    t_search = time.monotonic() - t_start
    out.evaluations[PlanAlgorithm.LUMO_ULTIMATE.value] = evaluations
    if evaluations or late:   # chuỗi bị bỏ vì muộn vẫn đã chạy
        out.tried.append(PlanAlgorithm.LUMO_ULTIMATE.value)
    seen = set(built.signatures)
    for code, res, sec in found:
        sig = signature(res)
        if sig in seen:
            continue
        seen.add(sig)
        if time.monotonic() >= deadline:
            logger.warning("Lumo Ultimate[%s]: hết giờ trước khi kiểm", code)
            break
        layout, reason = client.evaluate_fixed_layout(
            problem, _to_placements(res), PlanAlgorithm.LUMO_ULTIMATE.value, started_at=time.time() - sec,
            deadline=deadline,
        )
        if layout is None:
            logger.warning("Lumo Ultimate[%s]: bỏ cách xếp vì luật của service từ chối (%s)", code, reason)
            continue
        out.layouts.append(layout)
    total = time.monotonic() - t_start
    logger.info("Lumo Ultimate: %d cách xếp mới qua kiểm, %d lượt, %.1fs (tìm %.1fs, %d/%d chuỗi ở tiến trình phụ, "
                "%d bỏ vì muộn; kiểm %.1fs)", len(out.layouts), evaluations, total, t_search, pooled, len(codes), late,
                total - t_search)
    return out
