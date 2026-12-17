"""Review 3 giai đoạn 4 ở backend (KE-HOACH-CODE-LAI-REVIEW3 mục 10): bước 4.2 — Heuristic-4 của bộ dựng và điểm xuất
phát của chuỗi tìm kiếm đọc `teacher.presets(bài)` (dưới cờ là `PRESETS_R3`); bước 4.4 — dồn nén và xếp nốt các bản dựng
(`r3_plan.improve_result`), bản được cải thiện qua luật của service rồi thành một cách xếp của job.
Cờ tắt: không đổi gì (ảnh chụp ở test_review3_so_sanh).
"""
from __future__ import annotations

import numpy as np
import pytest

from app.ml import lmai_worker
from app.ml.lmai import teacher
from app.ml.lmai.env import EnvConfig
from app.ml.lmai.problem import Problem
from app.ml.lmai.result import PlanResult
from app.ml.lmai.sa import Sol
from app.ml.lmai.validate import final_checks
from app.service.optimize import lmai_builder, lmai_sa, lmai_ultimate, review3_plans
from app.service.optimize.optimization_client import OptimizationClient
from tests import review3_gd3_chup as chup
from tests.review3_bai import bai
from tests.test_review3_so_sanh import CASE

SEED_H4 = 31    # bài mà bộ trọng số cũ và PRESETS_R3 cho hai cách xếp khác nhau (kiểm ngay trong test)


def _sig(placements) -> tuple:
    return tuple(sorted((str(p.package_id), round(p.x, 2), round(p.y, 2), round(p.z, 2)) for p in placements))


def _lm(seed: int, review3: bool, **kw) -> Problem:
    return Problem.from_request(bai(seed, **kw).model_dump(mode="json"), physics_v2=False, review3=review3)


def _rollout(lm, weights):
    return teacher._rollout(lm, EnvConfig(), weights, 0.0, np.random.default_rng(0)).result


# ------------------------------------------------------------------------------------------------ bước 4.2
def test_h4_cua_bo_dung_dung_trong_so_review3():
    lm = _lm(SEED_H4, True, n=30)
    old, new = _rollout(lm, teacher.PRESETS[0]), _rollout(lm, teacher.PRESETS_R3[0])
    assert _sig(old.placements) != _sig(new.placements)          # bài phân biệt được hai bộ trọng số
    assert _sig(lmai_worker.build(lm, "H4-0").placements) == _sig(new.placements)


def test_h4_cua_bo_dung_co_tat_giu_trong_so_cu():
    lm = _lm(SEED_H4, False, n=30)
    assert _sig(lmai_worker.build(lm, "H4-0").placements) == _sig(_rollout(lm, teacher.PRESETS[0]).placements)


class _Built:
    def __init__(self, lm):
        self.lm_problem = lm
        self.lm_results = {f"H4-{k}": object() for k in range(4)}


@pytest.mark.parametrize("starts_of", [
    lambda b: review3_plans._starts(b.lm_results, "sa", b.lm_problem),
    lambda b: review3_plans._starts(b.lm_results, "lumo-u", b.lm_problem),
    lambda b: lmai_ultimate._starts(b),
    lambda b: lmai_sa.h4_starts(b),
])
def test_diem_xuat_phat_cua_chuoi_dung_trong_so_review3(starts_of):
    built = _Built(_lm(SEED_H4, True))
    sols = [s for s, _ in starts_of(built)]
    assert sols[:4] == [Sol.of(w) for w in teacher.PRESETS_R3]


# ------------------------------------------------------------------------------------------------ bước 4.4
def _cut_tail(res, drop: int):
    """Bỏ `drop` kiện xếp sau cùng của một phương án lmai (vẫn hợp lệ: không kiện nào còn lại tựa lên chúng)."""
    keep = sorted(res.placements, key=lambda p: p.step_sequence)[:-drop]
    placed = {p.package_id for p in keep}
    return PlanResult(res.algorithm, res.problem, keep, [p.id for p in res.problem.packages if p.id not in placed],
                      final_checks(res.problem, keep), res.seconds)


@pytest.fixture
def thieu_kien(monkeypatch):
    """Mọi lượt dựng M9 bỏ ba kiện cuối: phương án hợp lệ nhưng thiếu kiện, còn chỗ để xếp nốt."""
    real = lmai_builder._build
    monkeypatch.setattr(lmai_builder, "_build", lambda lm, name: _cut_tail(real(lm, name), 3))


def _basic(monkeypatch):
    case = CASE["basic-v1"]
    chup.set_case_flags(monkeypatch, case, review3=True)
    return chup.run(case), len(bai(case[1], **case[2]).packages)


def test_xep_not_dua_kien_con_thieu_len_xe(monkeypatch, thieu_kien):
    result, total = _basic(monkeypatch)
    assert len(result.placements) == total
    assert result.candidates[0].complete


def test_tat_hai_cong_tac_thi_giu_ban_dung(monkeypatch, thieu_kien):
    monkeypatch.setenv("LMAI_DON_NEN", "0")
    monkeypatch.setenv("LMAI_XEP_NOT", "0")
    result, total = _basic(monkeypatch)
    assert len(result.placements) == total - 3
    assert result.candidates[0].complete is False


def test_ban_cai_thien_qua_luat_cua_service(monkeypatch, thieu_kien):
    """Bản xếp nốt đi qua `evaluate_fixed_layout` như mọi cách xếp: service từ chối thì job giữ bản dựng."""
    real = OptimizationClient.evaluate_fixed_layout
    calls = []

    def spy(self, problem, placements, *a, **kw):
        calls.append(len(placements))
        if len(placements) == len(problem.packages):
            return None, "TEST_REJECT"
        return real(self, problem, placements, *a, **kw)

    monkeypatch.setattr(OptimizationClient, "evaluate_fixed_layout", spy)
    result, total = _basic(monkeypatch)
    assert total in calls                       # bản đủ kiện đã được đưa cho service kiểm
    assert len(result.placements) == total - 3  # bị từ chối → giữ bản dựng
