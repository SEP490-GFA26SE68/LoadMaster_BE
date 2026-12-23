# Chép từ LoadMaster_AI/lmai/teacher.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
""""Thầy" cho học bắt chước (Lộ trình B2): tìm phương án tốt cho từng bài bằng heuristic có tham số + nhiễu,
chạy ngay trong môi trường RL (cùng tập ứng viên với AI) nên lưu được cặp (quan sát, nước đi) để mô hình bắt chước.

Điểm mỗi ứng viên = tổng có trọng số các đặc trưng ứng viên (cùng đặc trưng mô hình nhìn thấy) + nhiễu ngẫu nhiên.
Mỗi bài thử nhiều bộ trọng số, giữ phương án hợp lệ chở nhiều hàng nhất.
"""
from __future__ import annotations

import os
from dataclasses import dataclass, replace
from typing import Dict, List, Optional, Tuple

import numpy as np

from .env import F_CONTACT, F_FLUSH, F_MZ, R3_TERMS, EnvConfig, PackingEnv
from .problem import Problem
from .result import PlanResult

# chỉ số đặc trưng trong obs["cand"] (xem env.observe)
F_X, F_Z, F_XZ0, F_XZ1, F_TOP, F_SUP, F_VOL, F_SLOT, F_CX, F_CY, F_FA, F_RA, F_OZ, F_WALL = 3, 5, 6, 7, 8, 9, 13, 14, 16, 17, 18, 19, 20, 21

# các bộ trọng số khởi đầu (điểm càng thấp càng tốt)
PRESETS: List[Dict[int, float]] = [
    {F_OZ: 10, F_XZ0: 1.0, F_Z: 1.0, F_VOL: -0.5},                         # sâu → thấp, ưu tiên kiện to (DBLF)
    {F_OZ: 10, F_CX: 0.6, F_CY: 0.6, F_Z: 0.3, F_VOL: -0.3},                # kéo trọng tâm về giữa
    {F_OZ: 10, F_TOP: 1.0, F_XZ0: 0.5, F_SUP: -0.5, F_VOL: -0.5},          # lớp thấp, đỡ chắc
    {F_OZ: 10, F_XZ0: 0.8, F_Z: 0.8, F_CY: 0.5, F_WALL: -0.3, F_VOL: -0.8},
]

# Review 3 bước 4.2 (KE-HOACH-CODE-LAI-REVIEW3 mục 10): bốn bộ trọng số cho bộ dựng không vùng (`Problem.review3`). Chọn
# bằng `presets(problem)`; công tắc `LMAI_H4_R3` ("1" bộ mới, "0" bộ cũ `PRESETS`), không đặt thì theo `H4_R3_DEFAULT`.
# Cách tìm và số đo: PROGRESS.md mục "Review 3 giai đoạn 4 (bước 4.1, 4.2)", `scripts/tim_trong_so_h4.py`.
PRESETS_R3: List[Dict[int, float]] = [
    {F_OZ: 10, F_XZ0: 8.0, F_Z: 1.0, F_VOL: -0.5},                                   # bộ 0 cũ, chiều sâu × 8
    {F_OZ: 10, F_XZ0: 4.0, F_Z: 0.8, F_CY: 0.5, F_WALL: -0.3, F_VOL: -0.8},          # bộ 3 cũ, chiều sâu × 5
    {F_OZ: 10, F_XZ0: 0.86, F_Z: 1.155, F_VOL: -0.5},                                # bộ 0 cũ ×2, tinh chỉnh
    {F_OZ: 10, F_XZ0: 5.52, F_CX: 1.059, F_CY: 0.414, F_Z: 0.249, F_VOL: -0.22},     # bộ 1 cũ + chiều sâu, tinh chỉnh
]
H4_R3_ENV = "LMAI_H4_R3"
H4_R3_DEFAULT = True

# Review 3 bước 4.3: bộ trọng số có thêm ba số hạng chấm điểm chỗ đặt (tiếp xúc F_CONTACT, bằng mặt F_FLUSH, khối lượng
# × cao F_MZ — `env.place_terms`). Chỉ dùng khi bộ PRESETS_R3 đang bật VÀ công tắc `LMAI_H4_DIEM` bật ("1"; không đặt thì
# `H4_DIEM_DEFAULT`). Cách tìm và số đo: PROGRESS.md mục "Review 3 giai đoạn 4 (bước 4.3, 4.4)".
# Tìm trên phần chỉnh (k chẵn) của rb-r3-dev (`scripts/tim_trong_so_h4.py --diem`, 73 bộ mới quanh PRESETS_R3): tổ hợp tốt
# nhất chỉ đổi bộ 1 (thêm bằng mặt −1) — 399 / 720 bài xếp đủ so với 395 của PRESETS_R3.
PRESETS_R3_DIEM: List[Dict[int, float]] = [
    dict(PRESETS_R3[0]),
    {**PRESETS_R3[1], F_FLUSH: -1.0},
    dict(PRESETS_R3[2]),
    dict(PRESETS_R3[3]),
]
H4_DIEM_ENV = "LMAI_H4_DIEM"
H4_DIEM_DEFAULT = False


def _switch(env: str, default: bool) -> bool:
    v = os.environ.get(env)
    return default if v is None or v.strip() == "" else v.strip() not in ("0", "cu", "false", "False")


def presets(problem: Optional[Problem] = None) -> List[Dict[int, float]]:
    """Bốn bộ trọng số Heuristic-4 cho bài `problem`: đường cũ (không Review 3, hoặc không có bài) luôn `PRESETS`; Review 3
    theo công tắc `LMAI_H4_R3` / `H4_R3_DEFAULT`."""
    if problem is None or not getattr(problem, "review3", False):
        return PRESETS
    if not _switch(H4_R3_ENV, H4_R3_DEFAULT):
        return PRESETS
    return PRESETS_R3_DIEM if _switch(H4_DIEM_ENV, H4_DIEM_DEFAULT) else PRESETS_R3


def _score(cand: np.ndarray, w: Dict[int, float], absf=(F_CX, F_CY), extra: Optional[np.ndarray] = None) -> np.ndarray:
    """Điểm từng ứng viên (nhỏ hơn là tốt hơn). Khoá trong `R3_TERMS` đọc cột của `extra` (`env.place_terms`, C × 3)."""
    s = np.zeros(len(cand))
    for k, v in w.items():
        if k in R3_TERMS:
            if extra is None:
                raise ValueError("bộ trọng số có số hạng bước 4.3 nhưng không có cột `place_terms`")
            f = extra[:, k - F_CONTACT]
        else:
            f = np.abs(cand[:, k]) if k in absf else cand[:, k]
        s += v * f
    return s


def needs_terms(w) -> bool:
    keys = w.keys() if isinstance(w, dict) else (k for k, _ in w)
    return any(k in R3_TERMS for k in keys)


def score_env(env: PackingEnv, obs: Dict[str, np.ndarray], w: Dict[int, float]) -> np.ndarray:
    """`_score` cho các ứng viên của bước hiện tại của `env`; chỉ tính `place_terms` khi `w` cần."""
    n = int(obs["cand_mask"].sum())
    return _score(obs["cand"][:n], w, extra=env.place_terms(n) if needs_terms(w) else None)


@dataclass
class Demo:
    obs: List[Dict[str, np.ndarray]]
    actions: List[int]
    rewards: List[float]
    result: PlanResult
    j: Optional[float] = None    # Lumo-R3: J sản phẩm theo hồ sơ của lượt (phương án hợp lệ)


def _rollout(problem: Problem, env_cfg: EnvConfig, w: Dict[int, float], noise: float, rng: np.random.Generator,
             strict: bool = False) -> Demo:
    from .heuristics import strict_retry
    env = PackingEnv(env_cfg)
    if strict:
        env.pack_cfg = replace(env.pack_cfg, strict_shift=True)
    state = rng.bit_generator.state   # lượt dựng lại (Review 3) đi lại đúng chuỗi nhiễu
    obs = env.reset(problem)
    traj_o, traj_a, traj_r = [], [], []
    res = None
    while not env.done:
        n = int(obs["cand_mask"].sum())
        s = score_env(env, obs, w) + noise * rng.standard_normal(n)
        a = int(np.argmin(s))
        traj_o.append(obs)
        traj_a.append(a)
        obs, r, d, info = env.step(a)
        traj_r.append(r)
        if d:
            res = info["result"]
    if res is None:
        res = env.result("thay")
    if not strict and strict_retry(problem, res):
        rng.bit_generator.state = state
        return _rollout(problem, env_cfg, w, noise, rng, strict=True)
    return Demo(traj_o, traj_a, traj_r, res)


from .plan_score import plan_score  # noqa: E402,F401 — một hàm chấm chung; selfimprove.py import tên này từ đây


def _product_key(r: PlanResult, profile):
    """Khoá chọn của sản phẩm theo hồ sơ `profile` (w_n của file hồ sơ): hợp lệ → số kiện → J (mục 2.9)."""
    from . import profiles as PF
    from .plan_score import score
    if not r.verdict.valid or not r.placements:
        return (False, 0, 0.0)
    return (True, len(r.placements) if PF.pack_count_first() else 0, score(r.problem, r.placements, profile).j)


def best_demo(problem: Problem, env_cfg: EnvConfig, tries: int = 16, seed: int = 0) -> Demo:
    """Thử các bộ trọng số có sẵn + biến thể ngẫu nhiên, trả về phương án tốt nhất."""
    rng = np.random.default_rng(seed)
    best: Optional[Demo] = None
    best_key = None
    # Lumo-R3: hồ sơ của lượt (lấy mẫu theo seed của bài, giống env khi train) → chọn theo khoá sản phẩm của hồ sơ đó
    profile = None
    if (env_cfg.reward_j or env_cfg.obs_v3) and not problem.review3:   # Review 3: khoá r3_plan qua plan_score
        probe = PackingEnv(env_cfg)
        probe.problem = problem
        probe._set_profile(None)
        profile = probe.profile
    base_set = presets(problem)
    for t in range(tries):
        base = base_set[t % len(base_set)]
        if t < len(base_set):
            w, noise = base, 0.0
        else:
            w = {k: v * float(np.exp(0.4 * rng.standard_normal())) for k, v in base.items()}
            w[F_OZ] = 10.0
            for k in (F_CX, F_CY, F_SUP, F_WALL):
                if rng.random() < 0.3:
                    w[k] = w.get(k, 0.0) + float(rng.normal(0, 0.4))
            noise = float(rng.uniform(0.0, 0.15))
        d = _rollout(problem, env_cfg, w, noise, rng)
        key = plan_score(d.result) if profile is None else _product_key(d.result, profile)
        if best is None or key > best_key:
            best, best_key = d, key
    if profile is not None and best is not None and best_key[0]:
        best.j = float(best_key[2])      # khoá sản phẩm (hợp lệ, số kiện, J): phần tử cuối là J
    return best
