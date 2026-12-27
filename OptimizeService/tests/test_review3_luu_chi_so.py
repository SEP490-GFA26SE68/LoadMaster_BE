"""Review 3 giai đoạn 6: lưu chỉ số của phương án vào load_plans.plan_score, điểm giao của kiện, chặn duyệt phương án
thiếu kiện (hợp đồng đầu ra: Java đọc đúng JSON này)."""
from __future__ import annotations

import json

import pytest

from app.dto.optimization.engine.engine_response import (
    CandidatePlanData,
    EngineOptimizationResponse,
    MetricsData,
    PlacementData,
    UnplacedData,
)
from app.entity.optimization.load_plan import LoadPlan
from app.entity.optimization.package_placement import PackagePlacement
from app.entity.trip_model import Trip
from app.exception.app_exception import AppException
from app.ml.lmai import r3_plan
from app.service.optimize import review3_plans
from app.service.optimize.load_plan_service import LoadPlanService
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.optimization_result_persistence_service import OptimizationResultPersistenceService
from tests import review3_gd3_chup as chup
from tests.review3_bai import bai
from tests.test_optimization_result_persistence import db_session, sample_job  # noqa: F401 (fixture)

CASE = {c[0]: c for c in chup.CASES}


def _kien(package_id, x, step, **kw):
    return PlacementData(package_id=package_id, x=x, y=0, z=0, packed_l=50, packed_w=40, packed_h=30,
                         rotation_type=0, step_sequence=step, **kw)


def _ket_qua(name=None, metrics=None, unfit=None, unplaced=()):
    return EngineOptimizationResponse(
        placements=[_kien("1", 0, 1, stop_id="1")],
        unplaced=[UnplacedData(package_id=u, reason="OUT_OF_SPACE") for u in unplaced],
        metrics=MetricsData(volume_utilization=0.1, weight_utilization=0.1, packed_count=1, computation_ms=5),
        plan_name=name, plan_metrics=metrics, unfit=unfit)


@pytest.fixture(scope="module")
def phuong_an_that():
    """Phương án thật của bộ tối ưu (kèm chỉ số và phân loại) để lưu."""
    mp = pytest.MonkeyPatch()
    try:
        chup.patch_search(mp)
        chup.set_case_flags(mp, CASE["basic-v1"])
        yield OptimizationClient(engine_url="").solve_candidates(bai(31))
    finally:
        mp.undo()


def _luu(db, job, result):
    OptimizationResultPersistenceService().save(job.job_uuid, result, db)
    return db.query(LoadPlan).filter(LoadPlan.job_id == job.id).order_by(LoadPlan.id).all()


# ------------------------------------------------------------------------------------------------ lưu chỉ số
@pytest.mark.parametrize("count", [1, 2, 3])
def test_moi_phuong_an_luu_json_r3(db_session, sample_job, phuong_an_that, count):  # noqa: F811
    metrics = phuong_an_that.candidates[0].result.plan_metrics
    names = list(r3_plan.PLAN_NAMES)[:count]
    cands = [CandidatePlanData(label="ABC"[i], objective=n, plan_name=n, complete=True, result=_ket_qua(n, metrics))
             for i, n in enumerate(names)]
    rows = _luu(db_session, sample_job, cands[0].result.model_copy(update={"candidates": cands}))

    assert [r.plan_score["plan_name"] for r in rows] == names
    for r in rows:
        assert set(r.plan_score) == {"schema", "plan_name", "complete", "plan_metrics", "unfit"}
        assert r.plan_score["schema"] == "r3" and r.plan_score["complete"] is True and r.plan_score["unfit"] is None
        assert r.plan_score["plan_metrics"] == json.loads(metrics.model_dump_json())
        assert r.rehandling_count is None and r.candidate_profile is None and r.duplicate_of is None


def test_cach_xep_ke_tiep_luu_kem_co(db_session, sample_job, phuong_an_that):  # noqa: F811
    metrics = phuong_an_that.candidates[0].result.plan_metrics
    cands = [CandidatePlanData(label="ABC"[i], objective=n, plan_name=n, complete=True, alternative=alt,
                               result=_ket_qua(n, metrics))
             for i, (n, alt) in enumerate(zip(r3_plan.PLAN_NAMES, (None, True, None)))]
    rows = _luu(db_session, sample_job, cands[0].result.model_copy(update={"candidates": cands}))

    assert [r.plan_score.get("alternative") for r in rows] == [None, True, None]
    assert ["alternative" in c.model_dump() for c in cands] == [False, True, False]


def test_phuong_an_thieu_kien_luu_complete_false_kem_phan_loai(db_session, sample_job, phuong_an_that):  # noqa: F811
    from app.dto.optimization.engine.engine_response import R3UnfitData, R3UnfitReasonData

    unfit = R3UnfitData(kind=review3_plans.CANNOT_FIT, unplaced_package_ids=["2"],
                        reasons=[R3UnfitReasonData(code=r3_plan.UNFIT_WEIGHT, package_ids=[])])
    result = _ket_qua(r3_plan.GON_NHAT, phuong_an_that.candidates[0].result.plan_metrics, unfit, unplaced=["2"])
    cand = CandidatePlanData(label="A", objective=r3_plan.GON_NHAT, plan_name=r3_plan.GON_NHAT, complete=False,
                             result=result)
    row = _luu(db_session, sample_job, result.model_copy(update={"candidates": [cand]}))[0]
    assert row.plan_score["complete"] is False
    assert row.plan_score["unfit"] == {
        "kind": "CANNOT_FIT", "reasons": [{"code": "TOTAL_WEIGHT_EXCEEDS_PAYLOAD", "package_ids": []}],
        "unplaced_package_ids": ["2"]}


def test_khong_xep_duoc_kien_nao_van_luu_phan_loai(db_session, sample_job, phuong_an_that):  # noqa: F811
    from app.dto.optimization.engine.engine_response import R3UnfitData

    unfit = R3UnfitData(kind=review3_plans.NOT_FOUND_IN_TIME, unplaced_package_ids=["1", "2"])
    result = _ket_qua(r3_plan.GON_NHAT, phuong_an_that.candidates[0].result.plan_metrics, unfit, unplaced=["1", "2"])
    result = result.model_copy(update={"placements": []})
    cand = CandidatePlanData(label="A", objective=r3_plan.GON_NHAT, plan_name=r3_plan.GON_NHAT, complete=False,
                             result=result)
    rows = _luu(db_session, sample_job, result.model_copy(update={"candidates": [cand]}))
    assert len(rows) == 1 and rows[0].candidate_label is None
    assert rows[0].plan_score["complete"] is False and rows[0].plan_score["unfit"]["kind"] == "NOT_FOUND_IN_TIME"


def test_ket_qua_khong_co_ten_phuong_an_thi_cot_trong(db_session, sample_job):  # noqa: F811
    assert _luu(db_session, sample_job, _ket_qua())[0].plan_score is None


# ------------------------------------------------------------------------------------------------ điểm giao của kiện
def test_moi_nhanh_ghi_diem_giao_cua_kien(phuong_an_that):
    problem = bai(31)
    expected = {str(p.id): f"S{p.stop_index}" for p in problem.packages}
    for c in phuong_an_that.candidates:
        assert {str(p.package_id): p.stop_id for p in c.result.placements} == expected
    ep = OptimizationClient(engine_url="").solve_in_process(problem)
    assert ep.placements
    for p in ep.placements:
        assert p.stop_id == expected[str(p.package_id)]


def test_luu_diem_giao_vao_cot_stop_zone_id(db_session, sample_job):  # noqa: F811
    _luu(db_session, sample_job, _ket_qua())
    assert db_session.query(PackagePlacement).one().stop_zone_id == 1


def test_chi_so_diem_giao_mang_ma_diem(phuong_an_that):
    stops = phuong_an_that.candidates[0].result.plan_metrics.stops
    assert [(s.stop_index, s.stop_id) for s in stops] == [(1, "S1"), (2, "S2"), (3, "S3")]


def test_chay_lai_tra_ma_diem_giao_khong_dem_do_xep_lai():
    from app.controller.optimization.rerun_router import to_rerun_result

    out = to_rerun_result(EngineOptimizationResponse(
        placements=[_kien("1", 0, 1, stop_id="7"), _kien("2", 50, 2, stop_id="default-stop"), _kien("3", 100, 3)]))
    assert [p["stopId"] for p in out["placements"]] == [7, None, None]
    assert not [k for k in out if "rehandling" in k.lower()]


# ------------------------------------------------------------------------------------------------ chặn duyệt
def _duyet(db, row):
    trip = db.query(Trip).first()
    trip.status = "PLANNED"
    db.commit()
    return LoadPlanService().approve_plan(row.id, 5, db)


def test_duyet_phuong_an_con_kien_chua_xep_bi_tu_choi(db_session, sample_job):  # noqa: F811
    row = _luu(db_session, sample_job, _ket_qua(unplaced=["2"]))[0]
    with pytest.raises(AppException) as exc:
        _duyet(db_session, row)
    assert exc.value.error_code.code == "PLAN_INCOMPLETE" and exc.value.error_code.http_status == 409
    db_session.refresh(row)
    assert row.approved is False


def test_duyet_phuong_an_complete_false_bi_tu_choi(db_session, sample_job):  # noqa: F811
    row = _luu(db_session, sample_job, _ket_qua())[0]
    row.plan_score = {"schema": "r3", "plan_name": "GON_NHAT", "complete": False, "plan_metrics": None, "unfit": None}
    db_session.commit()
    with pytest.raises(AppException) as exc:
        _duyet(db_session, row)
    assert exc.value.error_code.code == "PLAN_INCOMPLETE"


def test_duyet_phuong_an_du_kien_van_duoc(db_session, sample_job):  # noqa: F811
    assert _duyet(db_session, _luu(db_session, sample_job, _ket_qua())[0]).approved is True


def test_phuong_an_cu_du_kien_van_duyet_duoc(db_session, sample_job):  # noqa: F811
    """JSON điểm cũ (không có schema r3) không quyết đủ / thiếu kiện."""
    row = _luu(db_session, sample_job, _ket_qua())[0]
    row.plan_score = {"profile": "A", "j": 71.2, "complete": False}
    db_session.commit()
    assert _duyet(db_session, row).approved is True
