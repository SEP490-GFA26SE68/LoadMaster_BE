"""Review 3 bước 4.6 (KE-HOACH-CODE-LAI-REVIEW3 mục 10): hai mạng Lumo-R1, Lumo-R1.1 và bản Lumo-R2 thử nghiệm không nằm
trên đường chạy của gói nào — không có trong danh sách thuật toán, job không ra cách xếp mang mã của chúng. Từ giai đoạn 7
(mục 13 bước 5) code nạp và chạy chúng đã chuyển vào _to_delete/ (file mô hình trong app/ml/models còn nguyên).
"""
from __future__ import annotations

import importlib.util

import pytest

from app.constant.optimization.plan_algorithm import PlanAlgorithm as P
from app.service.optimize.algorithm_tier_service import AlgorithmTierService
from tests import review3_gd3_chup as chup
from tests.test_review3_so_sanh import CASE

NETWORK_CODES = {P.LUMO_R1.value, P.LUMO_R1_1.value, P.LUMO_R2.value, P.EP_LUMO_R1_1.value}
TIER_NAMES = ["EP_DBLF", "EP_DBLF_GA", "EP_DBLF_GA_AI"]


@pytest.mark.parametrize("name", TIER_NAMES)
def test_danh_sach_thuat_toan_khong_co_mang(name):
    codes = AlgorithmTierService.plan_algorithms_for(name)
    assert not NETWORK_CODES & set(codes)
    assert P.GA.value not in codes


@pytest.mark.parametrize("module", ["app.ml.lumo_models", "app.ml.lumo_scorer", "app.ml.lumo_features",
                                    "app.ml.pct_policy"])
def test_code_mang_khong_con_trong_service(module):
    assert importlib.util.find_spec(module) is None


@pytest.mark.parametrize("case", ["basic-v1", "pro-v1", "ultimate-j", "pro-ep-du-phong"])
def test_job_khong_ra_cach_xep_cua_mang(monkeypatch, case):
    chup.patch_search(monkeypatch)
    chup.set_case_flags(monkeypatch, CASE[case])
    result = chup.run(CASE[case])
    assert result.placements
    assert not NETWORK_CODES & {c.result.algorithm_name for c in result.candidates}
