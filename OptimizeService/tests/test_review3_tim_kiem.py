"""Review 3 giai đoạn 4 ở backend, bước 4.5 (KE-HOACH-CODE-LAI-REVIEW3 mục 10): tìm kiếm với mục tiêu mới.

  - Trần thời gian của chuỗi tìm kiếm là hai mốc đã chốt bằng số đo: `R3_PRO_SEARCH_SEC` (một chuỗi SA của gói PRO) và
    `R3_ULTIMATE_SEARCH_SEC` (một chuỗi Lumo Ultimate của gói ULTIMATE) — không còn theo cỡ chuyến.
  - Phương án tốt nhất của chuỗi đi qua bước 4.4 (`r3_plan.improve_result`) SAU khi chuỗi dừng, tối đa
    `r3_plan.TIM_DON_SEC` giây (công tắc `LMAI_TIM_DON`); chuỗi chừa phần đó trước hạn; bản được cải thiện qua luật của
    service như mọi cách xếp.
"""
from __future__ import annotations

import time
from types import SimpleNamespace

import pytest

from app.config.settings import settings
from app.ml.lmai import r3_plan
from app.ml.lmai import sa as lm_sa
from app.service.optimize import lmai_builder, review3_plans
from app.service.optimize.optimization_client import OptimizationClient
from tests import review3_gd3_chup as chup
from tests.review3_bai import bai
from tests.test_review3_do_day import _cut_tail

PRO = ("pro-thieu", 21, {"algorithm": "EP_DBLF_GA"}, {}, True)   # bài 21: xếp nốt đưa được ba kiện bị bỏ lên xe


# ------------------------------------------------------------------------------------------------ hai mốc ngân sách
def test_hai_moc_ngan_sach_mac_dinh():
    # Chủ dự án chốt 22/12/2026: Basic không tìm kiếm, Pro 8 giây, Ultimate 30 giây; gợi ý xe 15 giây.
    assert (settings.R3_PRO_SEARCH_SEC, settings.R3_ULTIMATE_SEARCH_SEC) == (8.0, 30.0)
    assert settings.R3_SUGGEST_BUDGET_SEC == 15.0
    assert settings.R3_ULTIMATE_SEARCH_SEC < settings.LMAI_JOB_TARGET_SEC


@pytest.mark.parametrize("n_packages", [8, 40, 400])
def test_tran_thoi_gian_cua_chuoi_la_hai_moc_da_chot(monkeypatch, n_packages):
    monkeypatch.setattr(settings, "R3_PRO_SEARCH_SEC", 7.0)
    monkeypatch.setattr(settings, "R3_ULTIMATE_SEARCH_SEC", 13.0)
    assert review3_plans.chain_seconds("sa", n_packages) == 7.0
    assert review3_plans.chain_seconds("lumo-u", n_packages) == 13.0


# ------------------------------------------------------------------------------------------------ dồn nén sau chuỗi
@pytest.fixture
def chuoi_gia(monkeypatch):
    """Bộ dựng M9 bỏ ba kiện cuối, bước 4.4 không chạy trên bản dựng, và chuỗi SA "tìm" ra đúng bản dựng đầu (thiếu ba
    kiện): phương án đủ kiện chỉ còn có thể đến từ bước dồn nén / xếp nốt sau chuỗi. Trả danh sách hạn mà chuỗi nhận."""
    real = lmai_builder._build
    monkeypatch.setattr(lmai_builder, "_build", lambda lm, name: _cut_tail(real(lm, name), 3))
    monkeypatch.setattr(review3_plans, "improved_layouts", lambda *a, **kw: [])
    ends = []

    def anneal(problem, model, deadline, starts=None, plan_pool=None, **kw):
        ends.append(deadline)
        best = next(res for _, res in starts if res is not None)
        return best, None, SimpleNamespace(evaluations=1)

    monkeypatch.setattr(lm_sa, "anneal", anneal)
    return ends


def _job(monkeypatch):
    chup.set_case_flags(monkeypatch, PRO)
    return chup.run(PRO), len(bai(PRO[1], **PRO[2]).packages)


def test_phuong_an_cua_chuoi_qua_buoc_don_nen_xep_not(monkeypatch, chuoi_gia):
    result, total = _job(monkeypatch)
    assert chuoi_gia                              # chuỗi đã chạy
    assert len(result.placements) == total
    assert result.candidates[0].complete


def test_tat_cong_tac_thi_giu_phuong_an_cua_chuoi(monkeypatch, chuoi_gia):
    monkeypatch.setenv("LMAI_TIM_DON", "0")
    result, total = _job(monkeypatch)
    assert chuoi_gia
    assert len(result.placements) == total - 3
    assert result.candidates[0].complete is False


def test_buoc_don_nen_sau_chuoi_co_tran_thoi_gian(monkeypatch, chuoi_gia):
    left = []
    real = r3_plan.improve_result

    def spy(res, *a, deadline=None, **kw):
        left.append(deadline - time.monotonic())
        return real(res, *a, deadline=deadline, **kw)

    monkeypatch.setattr(r3_plan, "improve_result", spy)
    _job(monkeypatch)
    assert len(left) == 1
    assert 0 < left[0] <= r3_plan.TIM_DON_SEC


def _chain_end(monkeypatch, ends) -> float:
    """Hạn mà chuỗi SA nhận khi ngân sách của gói dư: chỉ còn bị chặn bởi hạn của job."""
    chup.set_case_flags(monkeypatch, PRO)
    monkeypatch.setattr(settings, "R3_PRO_SEARCH_SEC", 1000.0)
    problem = bai(PRO[1], **PRO[2])
    client = OptimizationClient(engine_url="")
    deadline = time.monotonic() + 100.0
    built = lmai_builder.build_layouts(problem, client, deadline)
    monkeypatch.setattr(built, "check_sec", 1.0)
    del ends[:]
    review3_plans.run_chain(problem, client, built, deadline, "sa")
    return deadline - ends[0]


def test_chuoi_chua_gio_cho_buoc_don_nen(monkeypatch, chuoi_gia):
    on = _chain_end(monkeypatch, chuoi_gia)
    monkeypatch.setenv("LMAI_TIM_DON", "0")
    off = _chain_end(monkeypatch, chuoi_gia)
    assert on - off == pytest.approx(r3_plan.TIM_DON_SEC, abs=1e-6)
