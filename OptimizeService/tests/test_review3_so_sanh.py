"""Review 3 giai đoạn 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 4, 9): một hàm so sánh phương án, tối đa ba phương án Gọn nhất ·
Gom theo điểm giao · Vững nhất, chỉ số của phương án, phân loại khi không xếp đủ, lưu 1–3 phương án.

Tìm kiếm chạy theo số lượt (`max_evals`) để tất định. (Hai test "cờ tắt y như ảnh chụp trước" của giai đoạn 3 đã chuyển
vào _to_delete/ cùng đường trước Review 3.)
"""
from __future__ import annotations

import json

import pytest

from app.dto.optimization.engine.engine_response import (
    CandidatePlanData,
    EngineOptimizationResponse,
    MetricsData,
    PlacementData,
)
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData
from app.ml.lmai import r3_plan
from app.service.optimize import review3_plans
from tests import review3_gd3_chup as chup
from tests.review3_bai import bai, xe
from tests.test_optimization_result_persistence import db_session, sample_job  # noqa: F401 (fixture)

CASE = {c[0]: c for c in chup.CASES}


def _sig(result) -> tuple:
    return tuple(sorted((str(p.package_id), round(p.x, 3), round(p.y, 3), round(p.z, 3), int(p.rotation_type))
                        for p in result.placements))


@pytest.fixture
def r3(monkeypatch):
    """Tìm kiếm theo số lượt."""
    chup.patch_search(monkeypatch)

    def flags(case):
        chup.set_case_flags(monkeypatch, case)

    return flags


def _run(r3, name):
    case = CASE[name]
    r3(case)
    return chup.run(case)


# ------------------------------------------------------------------------------------------------ chọn phương án
def test_rong_rai_ra_hai_ba_phuong_an_khac_nhau(r3):
    result = _run(r3, "pro-j")
    cands = result.candidates
    assert 2 <= len(cands) <= 3
    names = [c.plan_name for c in cands]
    assert names[0] == r3_plan.GON_NHAT
    assert names == [n for n in r3_plan.PLAN_NAMES if n in names]          # đúng thứ tự mục 9
    assert [c.label for c in cands] == ["A", "B", "C"][:len(cands)]       # nhãn chỉ là vị trí
    assert all(c.objective == c.plan_name and c.complete for c in cands)
    assert len({_sig(c.result) for c in cands}) == len(cands)             # không trùng vị trí
    assert result.plan_name == r3_plan.GON_NHAT and _sig(result) == _sig(cands[0].result)


def test_trung_cach_xep_thi_lay_cach_ke_tiep_kem_co():
    # Một khối 40 cm, ba cách đặt trên sàn: cách sát vách trước tốt nhất theo cả ba tiêu chí.
    problem = ProblemRequest(
        vehicle=xe(axles=False, inner_l=200.0, inner_w=100.0, inner_h=100.0, door_w=100.0, door_h=100.0),
        packages=[PackageData(id="K1", l=40.0, w=40.0, h=40.0, weight=10.0, stop_index=1, allowed_rotations=[0, 1],
                              rotation_allowed=True)],
        stops=[StopData(id="S1", sequence=1)], time_limit_sec=20)
    layouts = [EngineOptimizationResponse(placements=[PlacementData(
        package_id="K1", x=x, y=0.0, z=0.0, packed_l=40.0, packed_w=40.0, packed_h=40.0, stop_id="S1")]) for x in (0.0, 10.0, 30.0)]

    cands = review3_plans.candidates(problem, layouts)
    assert [c.plan_name for c in cands] == list(r3_plan.PLAN_NAMES)
    assert [c.result.placements[0].x for c in cands] == [0.0, 10.0, 30.0]
    assert [c.alternative for c in cands] == [None, True, True]

    assert [c.alternative for c in review3_plans.candidates(problem, layouts[:1])] == [None]     # chỉ có một cách
    assert len(review3_plans.candidates(problem, layouts, single=True)) == 1                      # gói một phương án


def _hop(algorithm=None, n=3, cube=60.0, weight=10.0, payload=3500.0):
    """Thùng 100 × 100 × 100 cm, n khối lập phương cạnh `cube`."""
    return ProblemRequest(
        vehicle=xe(axles=False, inner_l=100.0, inner_w=100.0, inner_h=100.0, door_w=100.0, door_h=100.0,
                   max_payload_kg=payload),
        packages=[PackageData(id=f"K{i}", l=cube, w=cube, h=cube, weight=weight, stop_index=1,
                              allowed_rotations=[0, 1], rotation_allowed=True) for i in range(n)],
        stops=[StopData(id="S1", sequence=1)], time_limit_sec=20, algorithm_name=algorithm)


def _solve(problem):
    from app.service.optimize.optimization_client import OptimizationClient

    return OptimizationClient(engine_url="").solve_candidates(problem)


def test_chat_chi_ra_mot_phuong_an_chua_du(r3):
    r3(CASE["pro-v1"])
    result = _solve(_hop("EP_DBLF_GA"))
    assert len(result.candidates) == 1
    c = result.candidates[0]
    assert c.plan_name == r3_plan.GON_NHAT and c.complete is False
    assert len(c.result.placements) == 1


def test_goi_basic_dung_mot_phuong_an(r3):
    result = _run(r3, "basic-v1")
    assert len(result.candidates) == 1
    assert result.candidates[0].plan_name == r3_plan.GON_NHAT and result.candidates[0].complete


# ------------------------------------------------------------------------------------------------ một hàm so sánh
class _Nguoc:
    """Khoá so sánh đảo chiều: phương án "tốt nhất" thành tệ nhất."""

    __slots__ = ("k",)

    def __init__(self, k):
        self.k = k

    def __lt__(self, o): return self.k > o.k
    def __gt__(self, o): return self.k < o.k
    def __le__(self, o): return self.k >= o.k
    def __ge__(self, o): return self.k <= o.k
    def __eq__(self, o): return isinstance(o, _Nguoc) and self.k == o.k
    def __hash__(self): return hash(self.k)


@pytest.mark.parametrize("name, changes", [("basic-v1", True), ("pro-j", True), ("ultimate-j", True),
                                           ("pro-ep-du-phong", True), ("ep-du-phong-j", False)])
def test_bon_thuat_toan_dung_chung_ham_so_sanh(r3, monkeypatch, name, changes):
    """EP-DBLF / Heuristic-4 (basic), SA (pro), Lumo Ultimate (ultimate), nhánh EP dự phòng (GA / SA cũ giải mã bằng EP,
    sửa cân bằng): đảo `r3_plan.compare_key` thì phương án Gọn nhất đổi — mọi chỗ chọn đều đi qua đúng hàm đó.
    Nhánh EP dự phòng của gói Basic: các lượt EP ra cùng một cách xếp nên không có gì để đổi — chỉ kiểm có gọi hàm."""
    calls = {"n": 0}
    original = r3_plan.compare_key

    def spy(plan, *a, **kw):
        calls["n"] += 1
        return original(plan, *a, **kw)

    monkeypatch.setattr(r3_plan, "compare_key", spy)
    before = _run(r3, name)
    assert calls["n"] > 0
    monkeypatch.setattr(r3_plan, "compare_key", lambda plan, *a, **kw: _Nguoc(original(plan, *a, **kw)))
    after = chup.run(CASE[name])
    if changes:
        assert _sig(after.candidates[0].result) != _sig(before.candidates[0].result)


def test_ly_do_dat_khong_mang_ma_truoc_review3(r3):
    result = _run(r3, "pro-j")
    for c in result.candidates:
        codes = [code for p in c.result.placements for code in (p.reason_codes or [])]
        assert not [code for code in codes if code.startswith("ZONE_STOP_") or code == "OUT_OF_ZONE_NO_SPACE"]
        assert all(p.stack_pressure_kg_m2 is None and p.top_load_capacity_kg_m2 is None for p in c.result.placements)


# ------------------------------------------------------------------------------------------------ chỉ số
def test_chi_so_cua_phuong_an(r3):
    r3(CASE["basic-v1"])
    problem = bai(31, axles=False)
    for i, p in enumerate(problem.packages):
        p.package_type_id = "T1" if i % 2 else "T2"
    result = _solve(problem)
    m = result.candidates[0].result.plan_metrics
    assert m is not None and m.packed_count == m.total_count == 16
    assert 0 < m.used_length_cm <= 420 and 0 < m.used_length_ratio <= 1
    assert [s.stop_index for s in m.stops] == [1, 2, 3]
    assert sum(s.package_count for s in m.stops) == 16
    assert sorted(t.package_type_id for t in m.package_types) == ["T1", "T2"]
    assert sum(t.package_count for t in m.package_types) == 16
    assert m.reference.front_axle_kg is None and m.reference.rear_axle_kg is None   # xe không khai trục
    js = json.loads(result.model_dump_json())
    assert js["plan_name"] == r3_plan.GON_NHAT and "unfit" not in js
    assert set(js["plan_metrics"]) >= {"used_length_cm", "stops", "package_types", "reference"}


def test_chi_so_tham_khao_truc_khi_xe_khai_truc(r3):
    result = _run(r3, "basic-v1")
    ref = result.plan_metrics.reference
    assert ref.front_axle_kg is not None and ref.rear_axle_kg is not None and ref.cog_x_cm is not None


# ------------------------------------------------------------------------------------------------ không xếp đủ
def test_khong_du_chac_chan_khong_vua(r3):
    r3(CASE["basic-v1"])
    result = _solve(_hop(n=3, cube=40.0, weight=50.0, payload=100.0))
    unfit = result.unfit
    assert unfit is not None and unfit.kind == review3_plans.CANNOT_FIT
    assert [r.code for r in unfit.reasons] == [r3_plan.UNFIT_WEIGHT]
    assert len(unfit.unplaced_package_ids) == 3 - len(result.placements) >= 1
    assert json.loads(result.model_dump_json())["unfit"]["kind"] == "CANNOT_FIT"


def test_khong_du_chua_tim_ra_trong_thoi_gian(r3):
    r3(CASE["basic-v1"])
    result = _solve(_hop(n=3, cube=60.0))     # mỗi khối lọt thùng, tổng thể tích / tải đủ — nhưng chỉ xếp được một
    unfit = result.unfit
    assert unfit is not None and unfit.kind == review3_plans.NOT_FOUND_IN_TIME and unfit.reasons == []
    assert len(unfit.unplaced_package_ids) == 2


def test_trang_thai_job_mot_phuong_an_chua_du_la_partial(r3):
    from app.constant.optimization.job_status import OptimizationJobStatus
    from app.service.optimize.candidate_plans import job_status_of

    r3(CASE["basic-v1"])
    assert job_status_of(_solve(_hop(n=3, cube=60.0)).candidates) == OptimizationJobStatus.PARTIAL.value
    assert job_status_of(_run(r3, "basic-v1").candidates) == OptimizationJobStatus.COMPLETED.value


# ------------------------------------------------------------------------------------------------ lưu và đọc lại
@pytest.mark.parametrize("count", [1, 2, 3])
def test_luu_va_doc_lai_job_co_1_2_3_phuong_an(db_session, sample_job, count):  # noqa: F811
    from app.entity.optimization.load_plan import LoadPlan
    from app.service.optimize.load_plan_service import LoadPlanService
    from app.service.optimize.optimization_result_persistence_service import OptimizationResultPersistenceService

    def plan(x):
        return EngineOptimizationResponse(
            placements=[PlacementData(package_id="1", x=x, y=0, z=0, packed_l=50, packed_w=40, packed_h=30,
                                      rotation_type=0, step_sequence=1),
                        PlacementData(package_id="2", x=x + 50, y=0, z=0, packed_l=50, packed_w=40, packed_h=30,
                                      rotation_type=0, step_sequence=2)],
            unplaced=[],
            metrics=MetricsData(volume_utilization=0.1, weight_utilization=0.1, packed_count=2, computation_ms=5))

    names = list(r3_plan.PLAN_NAMES)[:count]
    cands = [CandidatePlanData(label="ABC"[i], objective=n, plan_name=n, complete=True,
                               result=plan(10.0 * i).model_copy(update={"plan_name": n}))
             for i, n in enumerate(names)]
    head = cands[0].result.model_copy(update={"candidates": cands})
    OptimizationResultPersistenceService().save(sample_job.job_uuid, head, db_session)

    rows = db_session.query(LoadPlan).filter(LoadPlan.job_id == sample_job.id).order_by(LoadPlan.id).all()
    assert [r.objective for r in rows] == names
    assert [r.candidate_label for r in rows] == list("ABC"[:count])
    assert [(r.plan_score["schema"], r.plan_score["plan_name"], r.plan_score["complete"]) for r in rows] == [
        ("r3", n, True) for n in names]
    read = LoadPlanService().get_plans_for_job(sample_job.job_uuid, db_session)
    assert len(read) == count and all(len(p.placements) == 2 for p in read)


# --------------------------------------------------------------------------- kiện dễ đổ, dễ trượt (cảnh báo, 22/12)
def _hai_kien():
    """Hai kiện đứng giữa thùng, tựa vách trước: K1 cao và hẹp, K2 thấp và rộng."""
    packages = [PackageData(id="K1", l=60.0, w=30.0, h=100.0, weight=20.0, stop_index=1, allowed_rotations=[0]),
                PackageData(id="K2", l=60.0, w=80.0, h=40.0, weight=20.0, stop_index=1, allowed_rotations=[0])]
    problem = ProblemRequest(vehicle=xe(False), packages=packages, stops=[StopData(id="S1", sequence=1)])
    layout = EngineOptimizationResponse(placements=[
        PlacementData(package_id="K1", x=0, y=40, z=0, packed_l=60, packed_w=30, packed_h=100, rotation_type=0,
                      step_sequence=1),
        PlacementData(package_id="K2", x=100, y=60, z=0, packed_l=60, packed_w=80, packed_h=40, rotation_type=0,
                      step_sequence=2)])
    return problem, layout


def test_chi_so_keu_ten_kien_de_do_de_truot():
    """K1 tựa vách trước nên phanh không sao; vào cua thì đổ (30/100 < 0,5) và trượt (0,5 > ma sát 0,3).
    K2 cách K1 40 cm: phanh và vào cua đều trượt, không đổ (60/40 và 80/40 đều lớn hơn gia tốc)."""
    r = review3_plans.metrics_of(*_hai_kien()).restraint
    assert (r.loose_count, r.tip_count, r.slide_count) == (2, 1, 2)
    assert [(p.package_id, p.tips_when, p.slides_when) for p in r.packages] == [
        ("K1", ["CORNERING"], ["CORNERING"]), ("K2", [], ["BRAKING", "CORNERING"])]
    assert (r.braking_g, r.cornering_g, r.friction, r.max_gap_cm, r.friction_assumed) == (0.8, 0.5, 0.3, 15.0, True)


def test_kien_vung_khong_nam_trong_danh_sach_canh_bao():
    problem = ProblemRequest(
        vehicle=xe(False), stops=[StopData(id="S1", sequence=1)],
        packages=[PackageData(id="K1", l=60.0, w=200.0, h=50.0, weight=20.0, stop_index=1, allowed_rotations=[0])])
    layout = EngineOptimizationResponse(placements=[
        PlacementData(package_id="K1", x=0, y=0, z=0, packed_l=60, packed_w=200, packed_h=50, rotation_type=0,
                      step_sequence=1)])
    r = review3_plans.metrics_of(problem, layout).restraint
    assert (r.loose_count, r.packages) == (0, [])
