"""
SA tối đa J trên bộ dựng lmai cho gói PRO / ULTIMATE (M10 — KE-HOACH-TOI-UU; spec R2).

Cờ OPTIMIZATION_LMAI_SA_ENABLED. Bật (và bước EP đã dựng bằng bộ dựng lmai của M9) thì thay GA + SA cũ — giải mã bằng
bộ dựng EP của service, vài giây một lần, đo M7: PRO không hơn BASIC — bằng SA của LoadMaster_AI (`app/ml/lmai/sa.py`):

  - lời giải = bộ trọng số chấm chỗ đặt kiểu Heuristic-4 (+ cột thưởng J tức thời theo hồ sơ) + nhiễu;
    giải mã = một lượt xếp lmai (cùng bộ dựng với M9);
  - cờ PLAN_SCORE_J bật: một chuỗi SA cho mỗi hồ sơ A / B / C (phương án A / B / C của job chọn theo đúng hồ sơ đó),
    xuất phát từ các cách Heuristic-4 và EP-DBLF M9 đã dựng (+ PRESET_J); tắt: một chuỗi theo cách chấm cũ của lmai
    (hàng lên xe);
  - lời giải có cả cấu hình bộ dựng (số kiện chờ, số điểm mỗi hướng): PRESET_DBLF (1 kiện, 21 điểm) cho ra đúng cách
    EP-DBLF của M9 trên bộ đo, nên SA tìm được quanh EP-DBLF — bài EP-DBLF hơn mọi Heuristic-4 thì SA vẫn vượt được;
  - phương án tốt nhất của mỗi chuỗi (khi hơn điểm xuất phát) được kiểm bằng luật của service
    (`evaluate_fixed_layout`, như M9); qua kiểm thì vào danh sách cách xếp với mã SA.

Ngân sách: min(LMAI_SA_BUDGET_SEC = 15, thời gian còn lại tới hạn − phần giữ cho bước kiểm), chia đều cho các chuỗi.
Hạn ở đây là min(hạn job, lúc bắt đầu job + LMAI_JOB_TARGET_SEC = 45) — `optimization_client.lmai_target`.
GA không chạy khi cờ bật (D2, 26/11/2026: GA không cải thiện EP; code GA giữ cho thí nghiệm R9).
Cờ OPTIMIZATION_PARALLEL_WORKERS > 0: các chuỗi chạy cùng lúc ở nhóm tiến trình dùng chung (parallel_pool), mỗi chuỗi
vẫn ngân sách / số chuỗi như trên, cùng seed — bước này ngắn từ cả ngân sách xuống ~một phần ngân sách.
"""
from __future__ import annotations

import logging
import time
from typing import Optional

from app.config.settings import settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm
from app.ml import lmai_worker
from app.service.optimize import parallel_pool, plan_score
from app.service.optimize.run_seed import chain_seed

logger = logging.getLogger(__name__)

MIN_CHAIN_SEC = 0.5        # chuỗi ngắn hơn thì không chạy
CHECK_MARGIN = 1.5         # phần giữ cho mỗi lần kiểm = CHECK_MARGIN × lần kiểm lâu nhất của M9


def _lmai_profile(code):
    """Hồ sơ của backend (app/config/plan_profiles.json) dưới dạng PlanProfile của lmai — cùng trọng số với cách chọn A/B/C."""
    from app.ml.lmai.profiles import PlanProfile as LmaiProfile

    p = plan_score.profiles()[code]
    return LmaiProfile(p.code, p.name, p.w_vol, p.w_n, tuple(p.weights), p.assumed)


def _anneal_inline(anneal, lm_problem, codes, indices, starts, per: float, chains_end: float, env_cfg,
                   max_evals: Optional[int], where: str = "") -> dict:
    """Các chuỗi `indices` lần lượt trong luồng này, mỗi chuỗi tới min(bây giờ + per, `chains_end`); seed =
    `chain_seed(seed của job, vị trí trong codes)` — job không có seed thì vị trí + 1 như trước. Cờ OPTIMIZATION_PARALLEL_WORKERS = 0 gọi với mọi chuỗi — đúng vòng lặp lần lượt trước đây.
    Trả {vị trí: (mã, phương án, SAStats, nơi chạy)}."""
    chains = {}
    for i in indices:
        code = codes[i]
        profile = _lmai_profile(code) if code else None
        if max_evals is None:
            chain_end = min(time.monotonic() + per, chains_end)
            best, _, st = anneal(lm_problem, profile, chain_end, starts=starts, seed=chain_seed(lm_problem.seed, i), env_cfg=env_cfg)
        else:   # chỉ cho test: dừng theo số lần giải mã, không theo giờ
            best, _, st = anneal(lm_problem, profile, time.monotonic() + lmai_worker.NO_DEADLINE_SEC, starts=starts,
                                 seed=chain_seed(lm_problem.seed, i), env_cfg=env_cfg, max_evals=max_evals)
        chains[i] = (code, best, st, where)
    return chains


def _anneal_parallel(anneal, lm_problem, codes, starts, per: float, chains_end: float, until: float, env_cfg,
                     max_evals: Optional[int]) -> tuple[dict, int, int]:
    """Cờ OPTIMIZATION_PARALLEL_WORKERS > 0: các chuỗi chạy cùng lúc ở nhóm tiến trình dùng chung (parallel_pool), mỗi
    chuỗi vẫn `per` giây (không quá `chains_end`); tiến trình phụ nhận số giây và tự tính hạn. Chuỗi không xin được chỗ
    chạy tại chỗ ngay, chuỗi lỗi ở tiến trình phụ chạy lại tại chỗ, chuỗi chưa xong lúc `until` bị bỏ. Cùng seed, cùng
    điểm xuất phát với chạy lần lượt. Trả (như `_anneal_inline`, số chuỗi bị bỏ vì muộn, số chuỗi xong ở tiến trình phụ)."""
    profiles = [_lmai_profile(code) if code else None for code in codes]
    if max_evals is None:
        seconds, hard = per, chains_end - time.monotonic()
    else:
        seconds = hard = lmai_worker.NO_DEADLINE_SEC
    wall = time.time()
    sent = {}
    for i in range(len(codes)):
        fut = parallel_pool.submit(lmai_worker.sa_chain, lm_problem, profiles[i], seconds, hard, wall, starts,
                                   chain_seed(lm_problem.seed, i), env_cfg, max_evals)
        if fut is None:   # hết chỗ: các chuỗi còn lại chạy tại chỗ
            break
        sent[i] = fut
    chains = _anneal_inline(anneal, lm_problem, codes, [i for i in range(len(codes)) if i not in sent], starts, per,
                            chains_end, env_cfg, max_evals, " (tại chỗ)")
    got, failed = parallel_pool.gather(sent, None if max_evals is not None else until, "SA lmai")
    for i, (best, st) in got.items():
        chains[i] = (codes[i], best, st, " (tiến trình phụ)")
    chains.update(_anneal_inline(anneal, lm_problem, codes, failed, starts, per, chains_end, env_cfg, max_evals,
                                 " (chạy lại tại chỗ)"))
    return chains, len(sent) - len(got) - len(failed), len(got)


def run_review3_chain(problem, client, built, deadline: float, max_evals: Optional[int] = None):
    """Review 3 (cờ PACKING_REVIEW3, KE-HOACH-CODE-LAI-REVIEW3 mục 9): MỘT chuỗi SA mỗi job theo khoá so sánh của
    `r3_plan` (không J, không ba chuỗi theo hồ sơ), tối đa R3_PRO_SEARCH_SEC và không quá `deadline` (trừ phần giữ cho
    bước kiểm và bước dồn nén sau chuỗi); mọi phương án gặp trên đường vào bộ giữ phương án. Xem
    `review3_plans.run_chain`."""
    from app.service.optimize.review3_plans import run_chain

    return run_chain(problem, client, built, deadline, "sa", max_evals=max_evals)


def h4_starts(built) -> list:
    """Các cách Heuristic-4 của M9 dưới dạng (lời giải sa.Sol, PlanResult), theo đúng bộ trọng số đã dựng chúng
    (`teacher.presets(bài)`: đường cũ PRESETS, Review 3 PRESETS_R3)."""
    from app.ml.lmai.sa import Sol
    from app.ml.lmai.teacher import presets

    ws = presets(built.lm_problem)
    return [(Sol.of(ws[int(name[-1])]), res) for name, res in built.lm_results.items() if name.startswith("H4-")]


def run_lmai_sa(problem, client, built, deadline: float, max_evals: Optional[int] = None):
    """`built`: LmaiBuild của M9 (lm_problem, lm_results, check_sec). Trả MetaResult (layouts mã SA, tried, evaluations).

    Cờ OPTIMIZATION_PARALLEL_WORKERS > 0: các chuỗi chạy cùng lúc ở tiến trình phụ (`_anneal_parallel`), kết quả như
    chạy lần lượt; 0: lần lượt như trước. `max_evals` (chỉ cho test): mỗi chuỗi dừng sau từng ấy lần giải mã thay vì
    theo giờ → kết quả tất định, so được hai cách chạy. Cờ PACKING_REVIEW3 bật: `run_review3_chain`."""
    from app.service.optimize.constraint_engine import ConstraintEngine
    from app.service.optimize.lmai_builder import _to_placements, signature
    from app.service.optimize.metaheuristic import MetaResult

    if ConstraintEngine.review3():
        return run_review3_chain(problem, client, built, deadline, max_evals=max_evals)
    out = MetaResult()
    if built is None or built.lm_problem is None:
        return out
    from app.ml.lmai.sa import PRESET_DBLF, PRESET_J, Sol, anneal, env_config

    starts = h4_starts(built)
    if not starts:   # bài lớn: chưa kịp dựng cách Heuristic-4 nào thì cũng không đủ giờ cho SA
        logger.info("lmai SA skipped: no Heuristic-4 start")
        return out
    # EP-DBLF đã dựng: dùng lại phương án, lời giải PRESET_DBLF (cùng cách xếp) để SA đi quanh nó; PRESET_J dựng trong SA
    dblf = built.lm_results.get("EP-DBLF")
    if dblf is not None:
        starts.append((Sol.of(PRESET_DBLF, buf=1, rot=21), dblf))
    starts.append((Sol.of(PRESET_J), None))
    codes = list(plan_score.CANDIDATE_PROFILES) if plan_score.enabled() else [None]
    reserve = len(codes) * CHECK_MARGIN * max(built.check_sec, 0.5)
    budget = min(float(settings.LMAI_SA_BUDGET_SEC), deadline - time.monotonic() - reserve)
    per = budget / len(codes)
    if per < MIN_CHAIN_SEC:
        logger.info("lmai SA skipped: budget %.1fs", budget)
        return out
    env_cfg = env_config()
    found = []
    evaluations = 0
    t_start = time.monotonic()
    late = pooled = 0
    if parallel_pool.enabled():
        until = min(deadline, deadline - reserve + parallel_pool.WAIT_GRACE_SEC)
        chains, late, pooled = _anneal_parallel(anneal, built.lm_problem, codes, starts, per, deadline - reserve, until,
                                                env_cfg, max_evals)
    else:
        chains = _anneal_inline(anneal, built.lm_problem, codes, range(len(codes)), starts, per, deadline - reserve,
                                env_cfg, max_evals)
    for i in sorted(chains):
        code, best, st, where = chains[i]
        evaluations += st.evaluations
        logger.info("lmai SA[%s]: %d lần giải mã, %d lần hơn, khoá %.2f → %.2f, %.1fs%s",
                    code or "-", st.evaluations, st.improved, st.start_key, st.best_key, st.seconds, where)
        if best is not None and best.verdict.valid and best.placements and st.best_key > st.start_key + 1e-9:
            found.append((code, best, st.seconds))
    t_search = time.monotonic() - t_start
    out.evaluations[PlanAlgorithm.SA.value] = evaluations
    if evaluations or late:   # chuỗi bị bỏ vì muộn vẫn đã chạy
        out.tried.append(PlanAlgorithm.SA.value)
    seen = set(built.signatures)
    for code, res, sec in found:
        sig = signature(res)
        if sig in seen:
            continue
        seen.add(sig)
        if time.monotonic() >= deadline:
            logger.warning("lmai SA[%s]: hết giờ trước khi kiểm", code)
            break
        layout, reason = client.evaluate_fixed_layout(
            problem, _to_placements(res), PlanAlgorithm.SA.value, started_at=time.time() - sec, deadline=deadline,
        )
        if layout is None:
            logger.warning("lmai SA[%s]: bỏ cách xếp vì luật của service từ chối (%s)", code, reason)
            continue
        out.layouts.append(layout)
    total = time.monotonic() - t_start
    logger.info("lmai SA: %d cách xếp mới qua kiểm, %d lần giải mã, %.1fs (tìm %.1fs, %d/%d chuỗi ở tiến trình phụ, "
                "%d bỏ vì muộn; kiểm %.1fs)", len(out.layouts), evaluations, total, t_search, pooled, len(codes), late,
                total - t_search)
    return out
