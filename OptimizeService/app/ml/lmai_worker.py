"""
Việc chạy trong tiến trình phụ của nhóm OPTIMIZATION_PARALLEL_WORKERS (app/service/optimize/parallel_pool.py): một chuỗi
Lumo Ultimate, một chuỗi SA lmai, một lượt dựng M9. Cùng các hàm này cũng được gọi tại chỗ (lmai_builder._build).

Mô-đun chỉ import gói lmai (numpy) và thư viện chuẩn, không import app.service / app.config: tiến trình phụ không nạp
FastAPI, SQLAlchemy, settings hay torch nên khởi động nhanh và nhẹ (đo 04/12/2026 trên máy dev: 0,16 s, 29 MB so với 0,9 s,
80 MB khi đi qua gói app.service.optimize — chưa kể torch nếu có cài). Hệ quả: mọi thứ một việc cần (bài lmai, hồ sơ, điểm
xuất phát, kho Lumo Ultimate, số lượt tối đa) đi trong tham số của việc — tiến trình phụ không thấy settings hay monkeypatch
của tiến trình cha.

Hạn chót đi dưới dạng số giây còn lại, không phải time.monotonic() của tiến trình cha (`chain_deadline`).
"""
from __future__ import annotations

from app.ml.lmai.deadline import budget

import os
import sys
import time
from typing import Optional

# Chế độ max_evals (test): chuỗi dừng theo số lượt, không theo giờ — hạn rất xa như LumoUltimate.solve, nhiệt độ của SA
# (theo phần thời gian đã trôi trên cả hạn) gần như không đổi nên kết quả không phụ thuộc máy nhanh hay chậm.
NO_DEADLINE_SEC = 1e9


def init_worker() -> None:
    """initializer của nhóm: nạp sẵn các mô-đun lmai một lần cho mỗi tiến trình phụ; torch (nếu đã nạp) chạy một luồng."""
    from app.ml.lmai import heuristics, lumo_ultimate, sa, teacher, u_lns  # noqa: F401

    torch = sys.modules.get("torch")
    if torch is not None:
        torch.set_num_threads(1)


def ping(hold_sec: float = 0.0) -> int:
    """Việc rỗng để khởi động sẵn tiến trình phụ (parallel_pool.warm_up): giữ tiến trình `hold_sec` giây, trả pid."""
    if hold_sec > 0:
        time.sleep(hold_sec)
    return os.getpid()


def chain_deadline(seconds: float, hard_seconds: float, submitted_wall: float,
                   now_mono: Optional[float] = None, now_wall: Optional[float] = None) -> float:
    """Hạn (time.monotonic của tiến trình này) cho một việc: `seconds` kể từ lúc việc thật sự bắt đầu, nhưng không quá
    `hard_seconds` kể từ lúc tiến trình cha gửi — phần chờ khởi động tiến trình / trong hàng (đo bằng time.time(), đồng hồ
    chung của máy) trừ vào phần trần đó. Đồng hồ lùi hay nhảy quá xa thì kẹp phần chờ về [0, hard_seconds]."""
    now = time.monotonic() if now_mono is None else now_mono
    wall = time.time() if now_wall is None else now_wall
    waited = min(max(0.0, wall - submitted_wall), max(0.0, hard_seconds))
    return now + max(0.0, min(seconds, hard_seconds - waited))


def build(lm_problem, name: str):
    """Một lượt dựng M9 theo nhãn của lmai_builder.BUILDS."""
    import numpy as np

    from app.ml.lmai.env import EnvConfig
    from app.ml.lmai.heuristics import ep_center, ep_dblf
    from app.ml.lmai.teacher import _rollout, presets

    if name == "EP-DBLF":
        return ep_dblf(lm_problem)
    if name == "EP-trong-tam":
        return ep_center(lm_problem)
    # presets(bài): đường cũ PRESETS; Review 3 là PRESETS_R3 (bước 4.2).
    return _rollout(lm_problem, EnvConfig(), presets(lm_problem)[int(name[-1])], 0.0, np.random.default_rng(0)).result


def build_timed(lm_problem, name: str, seconds: Optional[float] = None, submitted_wall: Optional[float] = None):
    """`build` ở tiến trình phụ: trả (PlanResult, giây dựng)."""
    t0 = time.monotonic()
    end = None if seconds is None else chain_deadline(seconds, seconds, submitted_wall if submitted_wall is not None else time.time())
    with budget(end):
        res = build(lm_problem, name)
    return res, time.monotonic() - t0


def ultimate_chain(model, lm_problem, profile, seconds: float, hard_seconds: float, submitted_wall: float, starts,
                   seed: int, max_evals: Optional[int] = None):
    """Một chuỗi Lumo Ultimate (như một vòng của lmai_ultimate.run_lumo_ultimate). Trả (PlanResult | None, số lượt, giây)."""
    t0 = time.monotonic()
    deadline = chain_deadline(seconds, hard_seconds, submitted_wall)
    if max_evals is None:
        best, st = model.search(lm_problem, profile, deadline, starts, seed=seed)
    else:
        best, st = model.search(lm_problem, profile, deadline, starts, seed=seed, max_evals=max_evals)
    return best, st.evaluations, time.monotonic() - t0


def sa_chain(lm_problem, profile, seconds: float, hard_seconds: float, submitted_wall: float, starts, seed: int, env_cfg,
             max_evals: Optional[int] = None):
    """Một chuỗi SA lmai (như một vòng của lmai_sa.run_lmai_sa). Trả (PlanResult | None, SAStats)."""
    from app.ml.lmai.sa import anneal

    deadline = chain_deadline(seconds, hard_seconds, submitted_wall)
    best, _, st = anneal(lm_problem, profile, deadline, starts=starts, seed=seed, env_cfg=env_cfg, max_evals=max_evals)
    return best, st
