"""Review 3, giai đoạn 1 — luật cứng sau cờ PACKING_REVIEW3 (KE-HOACH-CODE-LAI-REVIEW3 mục 7).

(a) xe không khai trục vẫn tối ưu được; trọng tâm / tải trục trả trống.
(b) phương án trước đây chỉ bị từ chối vì trọng tâm (hay tải trục) nay hợp lệ và qua mô phỏng dỡ.
(c) tải chồng so kg kể cả khi PHYSICS_RULES_V2 bật; số tầng, mức dễ vỡ 0–5 không còn chặn.
(d) kiện bắt buộc không còn dựng hai lượt / chặn phương án.
(e) cờ tắt: y hệt bản chụp trước khi sửa (tests/fixtures/review3_truoc.json).
"""
from __future__ import annotations

import json
import logging
import os

import pytest

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import PlacementData
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.load_balance_search import LoadBalanceSearch, validate_plan
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator
from tests.review3_bai import CASES, bai, chay, xe

FIXTURE = os.path.join(os.path.dirname(__file__), "fixtures", "review3_truoc.json")
FAR = 10 ** 12


@pytest.fixture
def flags(monkeypatch):
    def set_flags(review3=False, v2=False, j=False):
        monkeypatch.setattr(settings, "PACKING_REVIEW3", review3)
        monkeypatch.setattr(settings, "PHYSICS_RULES_V2", v2)
        monkeypatch.setattr(settings, "PLAN_SCORE_J", j)
    set_flags()
    return set_flags


def _client():
    return OptimizationClient(engine_url="")


def _one(pkg_id="A", l=50.0, w=50.0, h=50.0, weight=40.0, stop=1, **kw):
    return PackageData(id=pkg_id, l=l, w=w, h=h, weight=weight, stop_index=stop,
                       allowed_rotations=[0], rotation_allowed=False, **kw)


def _place(pkg: PackageData, x, y, z):
    return PlacementData(package_id=pkg.id, x=x, y=y, z=z, packed_l=pkg.l, packed_w=pkg.w, packed_h=pkg.h,
                         rotation_type=0, step_sequence=1)


def _problem(packages, vehicle=None, stops=1):
    return ProblemRequest(vehicle=vehicle or xe(), packages=packages,
                          stops=[StopData(id=f"S{s}", sequence=s) for s in range(1, stops + 1)], time_limit_sec=30)


# ---------- (a) xe không khai trục ----------

@pytest.mark.parametrize("v2,j", [(False, False), (True, True)])
def test_xe_khong_truc_toi_uu_duoc_qua_solve_candidates(flags, v2, j):
    flags(review3=True, v2=v2, j=j)
    problem = bai(17, axles=False)
    res = _client().solve_candidates(problem)
    codes = {c for u in res.unplaced for c in u.violated_constraints}
    assert "AXLE_CONFIG_MISSING" not in codes
    assert len(res.placements) == len(problem.packages)
    for r in [res] + [c.result for c in res.candidates]:
        m = r.metrics
        assert (m.cog_x, m.cog_y, m.cog_z, m.front_axle_load, m.rear_axle_load) == (None,) * 5


@pytest.mark.parametrize("v2", [False, True])
def test_xe_khong_truc_toi_uu_duoc_qua_solve_in_process(flags, v2):
    flags(review3=True, v2=v2)
    problem = bai(17, axles=False)
    res = _client().solve_in_process(problem)
    assert len(res.placements) == len(problem.packages)
    assert not any("AXLE_CONFIG_MISSING" in u.violated_constraints for u in res.unplaced)
    assert res.metrics.front_axle_load is None and res.metrics.cog_x is None


def test_xe_khong_truc_co_tat_van_bi_chan(flags):
    res = _client().solve_candidates(bai(17, axles=False))
    assert not res.placements
    assert all("AXLE_CONFIG_MISSING" in u.violated_constraints for u in res.unplaced)


def test_xe_co_truc_van_tra_trong_tam_va_tai_truc(flags):
    flags(review3=True)
    res = _client().solve_candidates(bai(11))
    m = res.metrics
    assert res.placements and None not in (m.cog_x, m.cog_y, m.front_axle_load, m.rear_axle_load)


# ---------- (b) trọng tâm / tải trục không còn là luật cứng ----------

def _cog_case():
    pkg = _one()                      # 40 kg dồn vào góc vách trước bên trái: lệch ngang 0,375 > 0,15
    return _problem([pkg]), [_place(pkg, 0.0, 0.0, 0.0)]


def _axle_case():
    pkg = _one(weight=800.0)          # nằm giữa thùng (trọng tâm đúng tâm) nhưng trục sau vượt: 4.000 + 576 > 4.400
    return _problem([pkg], vehicle=xe(empty_rear_axle_load_kg=4000.0)), [_place(pkg, 185.0, 75.0, 0.0)]


@pytest.mark.parametrize("case,code", [(_cog_case, "CENTER_OF_GRAVITY_OUT_OF_RANGE"),
                                       (_axle_case, "AXLE_LOAD_EXCEEDED")])
@pytest.mark.parametrize("v2", [False, True])
def test_phuong_an_chi_hong_vi_can_bang_nay_hop_le(flags, case, code, v2):
    problem, placements = case()
    pmap = {p.id: p for p in problem.packages}
    flags(review3=False, v2=v2)
    plan, reason = _client().evaluate_fixed_layout(problem, placements, "TEST")
    assert plan is None and reason == code
    assert code in validate_plan(placements, problem.vehicle, pmap, FAR)

    flags(review3=True, v2=v2)
    plan, reason = _client().evaluate_fixed_layout(problem, placements, "TEST")
    assert reason is None and plan is not None and len(plan.placements) == 1
    assert plan.metrics.cog_x is not None and plan.metrics.front_axle_load is not None   # vẫn trả số
    assert validate_plan(placements, problem.vehicle, pmap, FAR) == []
    assert UnloadFeasibilityValidator.validate(list(plan.placements), pmap, problem.vehicle).passed


def test_load_balance_search_bo_kiem_truc_dau_vao(flags):
    problem = _problem([_one()], vehicle=xe(axles=False))
    assert LoadBalanceSearch(problem, FAR).input_violations() == ["AXLE_CONFIG_MISSING"]
    flags(review3=True)
    assert ConstraintEngine.balance_rules() is False
    assert LoadBalanceSearch(problem, FAR).input_violations() == []


# ---------- (c) tải chồng theo kg ----------

def _stack(bottom: PackageData, top: PackageData):
    b, t = _place(bottom, 0.0, 0.0, 0.0), _place(top, 0.0, 0.0, bottom.h)
    return ConstraintEngine.check_stacking(t, [b], {bottom.id: bottom, top.id: top})


def test_tai_chong_so_kg_khi_v2_bat(flags):
    flags(review3=True, v2=True)
    bottom = _one("B", max_stack_weight_kg=50.0, top_load_capacity_kg_m2=10.0)
    ok = _stack(bottom, _one("T", weight=40.0))       # 160 kg/m² > σ 10 nhưng 40 kg ≤ 50 kg → đạt
    assert ok.passed
    over = _stack(bottom, _one("T", weight=60.0))     # 60 kg > 50 kg
    assert not over.passed and over.violation_code == "STACKING_WEIGHT_EXCEEDED"
    flags(review3=False, v2=True)                     # cờ tắt: vẫn là luật áp lực
    assert not _stack(bottom, _one("T", weight=40.0)).passed


def test_khong_khai_tai_chong_thi_khong_nhan_gi_va_de_vo_khong_nhan_tai(flags):
    flags(review3=True, v2=True)
    assert _stack(_one("B"), _one("T", weight=5.0)).violation_code == "STACKING_WEIGHT_EXCEEDED"
    bottom = _one("B", max_stack_weight_kg=500.0, fragile=True)
    top = _one("T", weight=5.0)
    b, t = _place(bottom, 0.0, 0.0, 0.0), _place(top, 0.0, 0.0, 50.0)
    codes = [v.violation_code for v in ConstraintEngine.check_all(
        t, {"vehicle": xe(), "packages_map": {"B": bottom, "T": top}, "existing_placements": [b]})]
    assert "FRAGILITY_VIOLATION" in codes


def test_so_tang_va_muc_de_vo_khong_con_chan(flags):
    bottom = _one("B", max_stack_weight_kg=500.0, max_layers=1, fragility_level=5, top_load_capacity_kg_m2=1e6)
    mid = _one("M", weight=5.0, max_stack_weight_kg=500.0, top_load_capacity_kg_m2=1e6)
    top = _one("T", weight=5.0, max_stack_weight_kg=500.0, top_load_capacity_kg_m2=1e6)
    pmap = {"B": bottom, "M": mid, "T": top}
    pls = [_place(bottom, 0.0, 0.0, 0.0), _place(mid, 0.0, 0.0, 50.0), _place(top, 0.0, 0.0, 100.0)]
    flags(review3=False, v2=True)
    assert ConstraintEngine.check_stacking(pls[2], pls[:2], pmap).violation_code == "MAX_LAYERS_EXCEEDED"
    flags(review3=True, v2=True)
    assert ConstraintEngine.check_stacking(pls[2], pls[:2], pmap).passed
    assert ConstraintEngine.check_all(pls[2], {"vehicle": xe(), "packages_map": pmap,
                                              "existing_placements": pls[:2]}) == []


# ---------- (d) kiện bắt buộc ----------

def test_kien_bat_buoc_khong_con_chan_va_khong_dung_hai_luot(flags, caplog):
    packages = [_one(f"P{i}", weight=20.0, max_stack_weight_kg=100.0) for i in range(6)]
    packages.append(_one("BIG", h=250.0, must_load=True))     # cao hơn thùng: không bao giờ xếp được
    problem = _problem(packages)
    flags(review3=False, v2=True)
    res = _client().solve_in_process(problem)
    assert not res.placements and any("MUST_LOAD_UNPLACED" in u.violated_constraints for u in res.unplaced)

    flags(review3=True, v2=True)
    caplog.set_level(logging.INFO)
    res = _client().solve_in_process(problem)
    assert len(res.placements) == 6
    assert not any("MUST_LOAD_UNPLACED" in u.violated_constraints for u in res.unplaced)
    assert "[H13]" not in caplog.text


# ---------- (e) cờ tắt: y như trước ----------

@pytest.mark.parametrize("case", CASES, ids=[c[0] for c in CASES])
def test_co_tat_y_nhu_ban_chup_truoc(flags, monkeypatch, case):
    with open(FIXTURE, encoding="utf-8") as fh:
        before = json.load(fh)
    for k, v in case[3].items():
        monkeypatch.setattr(settings, k, v)
    got = json.loads(json.dumps(chay(case)))
    assert got == before[case[0]]
