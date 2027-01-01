"""Review 3, giai đoạn 1 — luật cứng Review 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 7; từ giai đoạn 7 là đường duy nhất).

(a) xe không khai trục vẫn tối ưu được; trọng tâm / tải trục trả trống.
(b) phương án trước đây chỉ bị từ chối vì trọng tâm (hay tải trục) nay hợp lệ và qua mô phỏng dỡ.
(c) tải chồng so kg; số tầng, mức dễ vỡ 0–5 không còn chặn.
(d) kiện bắt buộc không còn dựng hai lượt / chặn phương án.
Các ca so với đường cũ (cờ tắt, PHYSICS_RULES_V2) đã bỏ cùng hai cờ đó.
"""
from __future__ import annotations

import logging

import pytest

from app.dto.optimization.engine.engine_response import PlacementData
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.load_balance_search import LoadBalanceSearch, validate_plan
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator
from tests.review3_bai import bai, xe

FAR = 10 ** 12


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

def test_xe_khong_truc_toi_uu_duoc_qua_solve_candidates():
    problem = bai(17, axles=False)
    res = _client().solve_candidates(problem)
    codes = {c for u in res.unplaced for c in u.violated_constraints}
    assert "AXLE_CONFIG_MISSING" not in codes
    assert len(res.placements) == len(problem.packages)
    for r in [res] + [c.result for c in res.candidates]:
        m = r.metrics
        assert (m.cog_x, m.cog_y, m.cog_z, m.front_axle_load, m.rear_axle_load) == (None,) * 5


def test_xe_khong_truc_toi_uu_duoc_qua_solve_in_process():
    problem = bai(17, axles=False)
    res = _client().solve_in_process(problem)
    assert len(res.placements) == len(problem.packages)
    assert not any("AXLE_CONFIG_MISSING" in u.violated_constraints for u in res.unplaced)
    assert res.metrics.front_axle_load is None and res.metrics.cog_x is None


def test_xe_co_truc_van_tra_trong_tam_va_tai_truc():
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
def test_phuong_an_chi_hong_vi_can_bang_nay_hop_le(case, code):
    """`code`: mã luật cũ đã từng chặn phương án này (trọng tâm / tải trục) — nay không còn ai trả."""
    problem, placements = case()
    pmap = {p.id: p for p in problem.packages}
    plan, reason = _client().evaluate_fixed_layout(problem, placements, "TEST")
    assert reason is None and plan is not None and len(plan.placements) == 1
    assert plan.metrics.cog_x is not None and plan.metrics.front_axle_load is not None   # vẫn trả số
    assert validate_plan(placements, problem.vehicle, pmap, FAR) == []
    assert UnloadFeasibilityValidator.validate(list(plan.placements), pmap, problem.vehicle).passed


def test_load_balance_search_bo_kiem_truc_dau_vao():
    problem = _problem([_one()], vehicle=xe(axles=False))
    assert LoadBalanceSearch(problem, FAR).input_violations() == []


# ---------- (c) tải chồng theo kg ----------

def _stack(bottom: PackageData, top: PackageData):
    b, t = _place(bottom, 0.0, 0.0, 0.0), _place(top, 0.0, 0.0, bottom.h)
    return ConstraintEngine.check_stacking(t, [b], {bottom.id: bottom, top.id: top})


def test_tai_chong_so_kg():
    bottom = _one("B", max_stack_weight_kg=50.0, top_load_capacity_kg_m2=10.0)
    ok = _stack(bottom, _one("T", weight=40.0))       # 160 kg/m² > σ 10 nhưng 40 kg ≤ 50 kg → đạt
    assert ok.passed
    over = _stack(bottom, _one("T", weight=60.0))     # 60 kg > 50 kg
    assert not over.passed and over.violation_code == "STACKING_WEIGHT_EXCEEDED"


def test_khong_khai_tai_chong_thi_khong_gioi_han_va_de_vo_khong_nhan_tai():
    assert _stack(_one("B"), _one("T", weight=900.0)).passed          # ô trống = không giới hạn (chốt 22/12)
    assert _stack(_one("B", stackable=False), _one("T", weight=5.0)).violation_code == "PACKAGE_NOT_STACKABLE"
    bottom = _one("B", max_stack_weight_kg=500.0, fragile=True)
    top = _one("T", weight=5.0)
    b, t = _place(bottom, 0.0, 0.0, 0.0), _place(top, 0.0, 0.0, 50.0)
    codes = [v.violation_code for v in ConstraintEngine.check_all(
        t, {"vehicle": xe(), "packages_map": {"B": bottom, "T": top}, "existing_placements": [b]})]
    assert "FRAGILITY_VIOLATION" in codes


def test_so_tang_khong_con_chan():
    bottom = _one("B", max_stack_weight_kg=500.0, max_layers=1, top_load_capacity_kg_m2=1e6)
    mid = _one("M", weight=5.0, max_stack_weight_kg=500.0, top_load_capacity_kg_m2=1e6)
    top = _one("T", weight=5.0, max_stack_weight_kg=500.0, top_load_capacity_kg_m2=1e6)
    pmap = {"B": bottom, "M": mid, "T": top}
    pls = [_place(bottom, 0.0, 0.0, 0.0), _place(mid, 0.0, 0.0, 50.0), _place(top, 0.0, 0.0, 100.0)]
    assert ConstraintEngine.check_stacking(pls[2], pls[:2], pmap).passed
    assert ConstraintEngine.check_all(pls[2], {"vehicle": xe(), "packages_map": pmap,
                                              "existing_placements": pls[:2]}) == []


# ---------- (d) kiện bắt buộc ----------

def test_kien_bat_buoc_khong_con_chan_va_khong_dung_hai_luot(caplog):
    packages = [_one(f"P{i}", weight=20.0, max_stack_weight_kg=100.0) for i in range(6)]
    packages.append(_one("BIG", h=250.0, must_load=True))     # cao hơn thùng: không bao giờ xếp được
    problem = _problem(packages)
    caplog.set_level(logging.INFO)
    res = _client().solve_in_process(problem)
    assert len(res.placements) == 6
    assert not any("MUST_LOAD_UNPLACED" in u.violated_constraints for u in res.unplaced)
    assert "[H13]" not in caplog.text
