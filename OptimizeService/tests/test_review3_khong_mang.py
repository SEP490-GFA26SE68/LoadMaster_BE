"""Review 3 bước 4.6 (KE-HOACH-CODE-LAI-REVIEW3 mục 10): cờ PACKING_REVIEW3 bật thì hai mạng Lumo-R1, Lumo-R1.1 và bản
Lumo-R2 thử nghiệm không nằm trên đường chạy của gói nào — không có trong danh sách thuật toán, job không gọi mô hình tự
xếp, bộ dựng EP không dùng mạng chấm chỗ đặt. File mô hình và code của chúng còn nguyên cho đường cờ tắt.
"""
from __future__ import annotations

import pytest

from app.config.settings import settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm as P
from app.ml import lumo_models, lumo_scorer
from app.service.optimize import optimization_client
from app.service.optimize.algorithm_tier_service import AlgorithmTierService
from tests import review3_gd3_chup as chup
from tests.test_review3_so_sanh import CASE, _hop

NETWORK_CODES = {P.LUMO_R1.value, P.LUMO_R1_1.value, P.LUMO_R2.value, P.EP_LUMO_R1_1.value}
TIER_NAMES = ["EP_DBLF", "EP_DBLF_GA", "EP_DBLF_GA_AI"]


def _boom(*args, **kwargs):
    raise AssertionError("mạng Lumo-R1 / R1.1 / R2 bị gọi khi PACKING_REVIEW3 bật")


@pytest.fixture
def no_networks(monkeypatch):
    """Mọi lối vào hai mạng và bản R2 thành lỗi: bị gọi là test đỏ."""
    monkeypatch.setattr(lumo_models, "run_lumo_models", _boom)
    monkeypatch.setattr(lumo_scorer, "get_lumo_scorer", _boom)
    monkeypatch.setattr(optimization_client, "get_lumo_scorer", _boom)


@pytest.mark.parametrize("legacy", [False, True])
@pytest.mark.parametrize("name", TIER_NAMES)
def test_co_bat_danh_sach_thuat_toan_khong_co_mang(monkeypatch, name, legacy):
    monkeypatch.setattr(settings, "PACKING_REVIEW3", True)
    monkeypatch.setattr(settings, "TIER_LEGACY_ALGORITHMS_ENABLED", legacy)
    codes = AlgorithmTierService.plan_algorithms_for(name)
    assert not NETWORK_CODES & set(codes)
    assert P.GA.value not in codes


@pytest.mark.parametrize("case", ["basic-v1", "pro-v1", "ultimate-j", "pro-ep-du-phong"])
def test_co_bat_job_khong_goi_mang(monkeypatch, no_networks, case):
    chup.patch_search(monkeypatch)
    chup.set_case_flags(monkeypatch, CASE[case], review3=True)
    result = chup.run(CASE[case])
    assert result.placements
    assert not NETWORK_CODES & {c.result.algorithm_name for c in result.candidates}


@pytest.mark.parametrize("use_lumo_scorer", [None, True])
def test_co_bat_bo_dung_ep_khong_dung_mang_cham_cho_dat(monkeypatch, no_networks, use_lumo_scorer):
    chup.set_case_flags(monkeypatch, CASE["ultimate-j"], review3=True)
    client = optimization_client.OptimizationClient(engine_url="")
    layout = client.solve_in_process(_hop("EP_DBLF_GA_AI", n=1), use_lumo_scorer=use_lumo_scorer)
    assert len(layout.placements) == 1
