"""Review 3 giai đoạn 5 — gợi ý xe (E:/SEP490/_fix/r3/gd5/thiet-ke.md mục 6).

Lớp 2 (`POST /api/v2/optimization/vehicle-suggestions`, `vehicle_suggestions`): xếp hạng loại xe trên bài dựng tay có đáp
án biết trước (điểm 1), "chắc chắn không vừa" khác "chưa tìm ra" (điểm 4), lượt 2 theo gói của công ty (Basic: M9; Pro,
Ultimate: lõi mới). Lớp 3 (`smaller_vehicle`): một bài mà xe nhỏ
hơn chỉ xếp đủ khi có tìm kiếm, tất định theo số lượt (`max_evals`, điểm 5); kết quả chính của job Ultimate không đổi khi có
`smaller_vehicle_id` (điểm 6, V1 và V2). Mọi hạt giống ở đây nhỏ (≤ 206), không thuộc dải của bộ kiểm cuối.
"""
from __future__ import annotations

import asyncio
import json
import time
from decimal import Decimal
from unittest.mock import Mock, patch

import pytest
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import StaticPool
from starlette.testclient import TestClient

from app.config.settings import settings
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData, VehicleData
from app.entity.trip_model import (
    Base,
    CargoPackage,
    DeliveryRequirement,
    DeliveryRequirementDestination,
    DeliveryRequirementPackage,
    DeliveryStop,
    TransportOrder,
    Trip,
    Vehicle,
    VehicleType,
)
from app.exception.app_exception import AppException
from app.service.optimize import smaller_vehicle, vehicle_suggestions
from app.service.optimize.optimization_client import OptimizationClient
from tests.optimization_legacy_fixtures import make_offline_runner, service_token, spring_reserved_job  # noqa: F401
from tests.review3_bai import bai, xe
from tests.review3_gd3_chup import patch_search

# Bài lớp 3: hạt giống 206, 14 kiện, một điểm giao. Xe của chuyến dài 420 cm (xếp đủ dễ dàng); xe nhỏ hơn dài 139 cm:
# M9 (+ bước 4.4) chỉ xếp 13/14, chuỗi Lumo Ultimate 40 lượt xếp đủ 14/14 (đo 22/12/2026, chạy lại cho cùng số).
L3_SEED, L3_N, L3_SMALL_L, L3_EVALS = 206, 14, 139.0, 40


@pytest.fixture
def review3(monkeypatch):
    monkeypatch.setattr(settings, "PACKING_REVIEW3", True)
    monkeypatch.setattr(settings, "OPTIMIZATION_PARALLEL_WORKERS", 0)
    monkeypatch.setattr(settings, "OPTIMIZATION_ENGINE_URL", "")


def _client() -> OptimizationClient:
    return OptimizationClient(engine_url="")


# ------------------------------------------------------------------------------------------- bài dựng tay (điểm 1, 4)
def _cubes(n: int = 6) -> list[PackageData]:
    """n khối 100 cm, 50 kg, không xoay được: đáp án đếm tay được."""
    return [PackageData(id=f"C{i}", l=100, w=100, h=100, weight=50, stop_index=1, allowed_rotations=[0])
            for i in range(n)]


def _van(l, w, h, door=True) -> VehicleData:
    extra = dict(door_w=float(w), door_h=float(h)) if door else {}
    return VehicleData(inner_l=float(l), inner_w=float(w), inner_h=float(h), max_payload_kg=3000.0, **extra)


# A: 150³ — thể tích 3,4 m³ < 6 m³ của hàng → chắc chắn không vừa (r3_plan.unfit_reasons).
# B: 250 × 250 × 105 — thể tích 6,56 m³ ≥ 6 m³ nhưng chỉ đặt được 2 × 2 = 4 khối một tầng → thiếu.
# C: 300 × 200 × 110 — 3 × 2 = 6 khối: xe nhỏ nhất xếp đủ. D: 400 × 200 × 200 — đủ, lớn hơn.
TYPES = {"A": (150, 150, 150), "B": (250, 250, 105), "C": (300, 200, 110), "D": (400, 200, 200)}


def _trials(types=TYPES, door=True):
    stops = [StopData(id="S1", sequence=1)]
    trials = [vehicle_suggestions.TypeTrial(key, ProblemRequest(vehicle=_van(*dims, door=door), packages=_cubes(),
                                                                stops=stops))
              for key, dims in types.items()]
    return sorted(trials, key=lambda t: vehicle_suggestions.order_key(t.problem.vehicle, t.key))


def test_hand_built_case_ranks_the_smallest_vehicle_that_fits(review3):
    trials = vehicle_suggestions.try_vehicle_types(_trials(), _client(), time.monotonic() + 300)
    got = {t.key: (t.result, t.placed) for t in trials}

    assert got == {"A": ("CANNOT_FIT", 0), "B": ("SHORT", 4), "C": ("FULL", 6), "D": ("FULL", 6)}
    assert [t.key for t in trials] == ["A", "B", "C", "D"]          # thể tích tăng dần (G12)
    full = [t.key for t in trials if t.result == "FULL"]
    assert full[0] == "C"                                           # xe đứng đầu: nhỏ nhất còn vừa
    assert {t.key: t.build for t in trials}["C"] == "BASIC1"
    assert {t.key: t.build for t in trials}["B"] == "M9"            # Basic-1 thiếu nên có thêm lượt M9


def test_cannot_fit_is_certain_and_not_found_is_only_short(review3):
    # Chỉ còn A (chắc chắn không vừa) và B (thiếu sau mọi lượt đã chạy): hai kết luận khác nhau cho Java.
    trials = vehicle_suggestions.try_vehicle_types(
        _trials({"A": TYPES["A"], "B": TYPES["B"]}), _client(), time.monotonic() + 300)

    assert [(t.key, t.result, t.placed) for t in trials] == [("A", "CANNOT_FIT", 0), ("B", "SHORT", 4)]


def test_out_of_budget_is_not_tried_never_short(review3):
    trials = vehicle_suggestions.try_vehicle_types(_trials(), _client(), time.monotonic() - 1)

    assert {t.result for t in trials} == {"NOT_TRIED"}
    assert all(t.placed is None for t in trials)


def test_lap_cut_by_the_budget_is_not_tried_never_short(review3, monkeypatch):
    # Hết ngân sách giữa bước 4.4 của Basic-1: lượt chưa trọn, không được nói "thiếu" (B thiếu thật cũng vậy).
    from app.ml.lmai import r3_plan
    from app.ml.lmai.deadline import BudgetExpired

    def cut(res, deadline=None):
        raise BudgetExpired()

    monkeypatch.setattr(r3_plan, "improve_result", cut)
    monkeypatch.setattr(vehicle_suggestions, "_m9", lambda trial, client, end: None)   # thật: hết giờ, M9 không chạy
    trials = vehicle_suggestions.try_vehicle_types(_trials({"B": TYPES["B"]}), _client(), time.monotonic() + 300)

    assert (trials[0].result, trials[0].placed) == ("NOT_TRIED", None)


def test_vehicle_type_without_door_is_not_tried(review3):
    trials = vehicle_suggestions.try_vehicle_types(_trials({"C": TYPES["C"]}, door=False), _client(),
                                                   time.monotonic() + 300)

    assert (trials[0].result, trials[0].placed) == ("NOT_TRIED", None)


# ------------------------------------------------------------------------------------------ lượt 2 bằng lõi xếp mới
class _Clock:
    """Đồng hồ giả: chỉ trôi khi lõi giả chạy."""

    def __init__(self):
        self.now = 1000.0

    def monotonic(self):
        return self.now


@pytest.fixture
def core(review3, monkeypatch):
    """Lõi giả: `full_after[xe]` là tổng số giây tìm để xe đó đủ kiện. Ghi (xe, số giây) của từng lát vào `calls`."""
    clock, calls, spent, full_after = _Clock(), [], {}, {}
    monkeypatch.setattr(settings, "PACKING_LOI_MOI", True)
    monkeypatch.setattr(vehicle_suggestions, "time", clock)

    def basic1(trial, client, end):
        trial.lm, trial.layout = trial.key, []
        trial.result, trial.placed, trial.build = ("FULL", 6, "BASIC1") if trial.key == "D" else ("SHORT", 3, "BASIC1")

    def probe(lm, layout, end, seed):
        took = end - clock.now
        clock.now = end
        calls.append((lm, round(took, 3)))
        spent[lm] = spent.get(lm, 0.0) + took
        full = spent[lm] >= full_after.get(lm, 1e9)
        return True, Mock(complete=full, data=Mock(placements=[0] * (6 if full else 5)))

    monkeypatch.setattr(vehicle_suggestions, "_basic1", basic1)
    monkeypatch.setattr(vehicle_suggestions, "_service_accepts", lambda *a: True)
    monkeypatch.setattr(vehicle_suggestions, "_m9", Mock(side_effect=AssertionError("không được chạy M9")))
    monkeypatch.setattr(vehicle_suggestions.review3_core, "probe", probe)
    return Mock(clock=clock, calls=calls, full_after=full_after, probe=probe)


def _run(core, types=("B", "C", "D"), seconds=15.0, algorithm="EP_DBLF_GA"):
    trials = vehicle_suggestions.try_vehicle_types(_trials({k: TYPES[k] for k in types}), Mock(), core.clock.now + seconds,
                                                   algorithm)
    return {t.key: (t.result, t.placed, t.build) for t in trials}


def test_core_lap_takes_turns_and_drops_what_is_already_full(core):
    core.full_after["C"] = 1.0
    got = _run(core)

    assert got == {"B": ("SHORT", 5, "LOI_MOI"), "C": ("FULL", 6, "LOI_MOI"), "D": ("FULL", 6, "BASIC1")}
    assert core.calls[:4] == [("B", 0.5), ("C", 0.5), ("B", 1.0), ("C", 1.0)]
    assert {k for k, _ in core.calls[4:]} == {"B"}                  # C đủ rồi: giờ còn lại dồn cho xe nhỏ hơn
    assert sum(s for _, s in core.calls) <= 15.0 - vehicle_suggestions.CORE_CHECK_SEC


def test_core_lap_leaves_types_above_the_smallest_full_one_for_last(core):
    core.full_after["B"] = 0.5
    got = _run(core)

    assert core.calls[0] == ("B", 0.5) and got["B"][0] == "FULL"
    assert core.calls[1][0] == "C"                                  # chỉ tìm cho C khi không còn xe nhỏ hơn nào cần tìm


def test_core_lap_never_claims_a_plan_the_service_did_not_accept(core, monkeypatch):
    core.full_after["B"] = 0.5
    monkeypatch.setattr(vehicle_suggestions, "_service_accepts", lambda *a: None)

    assert _run(core, ("B", "D"))["B"][:2] == ("NOT_TRIED", None)
    assert core.calls == [("B", 0.5)]


@pytest.mark.parametrize("flag", [True, False])
def test_m9_lap_when_the_core_is_off_or_cannot_run(core, monkeypatch, flag):
    ran = []
    monkeypatch.setattr(settings, "PACKING_LOI_MOI", flag)
    monkeypatch.setattr(vehicle_suggestions.review3_core, "probe", lambda *a: (False, None))
    monkeypatch.setattr(vehicle_suggestions, "_m9", lambda trial, client, end: ran.append(trial.key))
    _run(core)

    assert ran == ["B", "C"]


@pytest.mark.parametrize("algorithm, uses_core", [
    ("EP_DBLF", False), (None, False), ("", False), ("GOI_LA", False), ("EP_DBLF_GA", True), ("EP_DBLF_GA_AI", True)])
def test_only_pro_and_ultimate_search_with_the_core(core, monkeypatch, algorithm, uses_core):
    # Lần chạy thật của Basic không có lõi mới; không gửi gói hoặc gói lạ = Basic.
    ran = []
    monkeypatch.setattr(vehicle_suggestions, "_m9", lambda trial, client, end: ran.append(trial.key))
    _run(core, algorithm=algorithm)

    assert (bool(core.calls), ran) == ((True, []) if uses_core else (False, ["B", "C"]))


@pytest.mark.parametrize("algorithm, expected", [
    ("EP_DBLF", ("SHORT", 13, "M9")), (None, ("SHORT", 13, "M9")), ("GOI_LA", ("SHORT", 13, "M9")),
    ("EP_DBLF_GA", ("FULL", 14, "LOI_MOI")), ("EP_DBLF_GA_AI", ("FULL", 14, "LOI_MOI"))])
def test_smaller_vehicle_basic_misses_is_full_only_for_pro_and_ultimate(review3, monkeypatch, algorithm, expected):
    # Bài lớp 3 bên dưới (14 kiện): xe dài 139 cm, M9 (+ bước 4.4) chỉ xếp 13/14, lõi mới xếp đủ.
    pytest.importorskip("numba")
    monkeypatch.setattr(settings, "PACKING_LOI_MOI", True)
    assert vehicle_suggestions.review3_core.wait_ready(600)
    small = _l3_problem().model_copy(update={"vehicle": _l3_smaller().vehicle})
    client = _client()
    trial, = vehicle_suggestions.try_vehicle_types([vehicle_suggestions.TypeTrial("S", small)], client,
                                                   time.monotonic() + 60, algorithm)

    assert trial.total == L3_N == 14
    assert (trial.result, trial.placed, trial.build) == expected


# ----------------------------------------------------------------------------------------- dựng bài từ DB và endpoint
@pytest.fixture
def db():
    engine = create_engine("sqlite:///:memory:", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    session = sessionmaker(bind=engine)()
    for vid, (key, (l, w, h)) in enumerate(TYPES.items(), start=1):
        session.add(VehicleType(id=vid, name=f"Loại {key}", inner_length=l, inner_width=w, inner_height=h,
                                door_width=w, door_height=h, max_payload_kg=3000, max_cog_offset_ratio=0.15))
    session.flush()
    # 11, 12 cùng loại C; 13 loại A; 14 loại B; 15 loại D (xe của chuyến 101); 21 thuộc công ty khác.
    for vid, type_id, company in ((11, 3, 1), (12, 3, 1), (13, 1, 1), (14, 2, 1), (15, 4, 1), (21, 3, 2)):
        session.add(Vehicle(id=vid, license_plate=f"51C-{vid}", vehicle_type_id=type_id, company_id=company))
    session.add(Trip(id=101, company_id=1, vehicle_id=15, status="DRAFT"))
    session.add(Trip(id=102, company_id=1, vehicle_id=15, status="DRAFT"))
    session.add(DeliveryRequirement(id=1, trip_id=101, company_id=1))
    session.add(DeliveryStop(id=1, trip_id=101, stop_sequence=1, delivery_requirement_id=1))
    # Yêu cầu 3 (chuyến 102) có hai địa chỉ, nhập theo thứ tự ngược: Java tạo điểm giao theo sequence_no.
    session.add(DeliveryRequirement(id=3, trip_id=102, company_id=1))
    session.add(DeliveryRequirementDestination(id=31, delivery_requirement_id=3, sequence_no=2))
    session.add(DeliveryRequirementDestination(id=30, delivery_requirement_id=3, sequence_no=1))
    session.add(DeliveryStop(id=5, trip_id=102, stop_sequence=1, delivery_requirement_id=3, requirement_destination_id=30))
    session.add(DeliveryStop(id=6, trip_id=102, stop_sequence=2, delivery_requirement_id=3, requirement_destination_id=31))
    session.add(DeliveryRequirement(id=9, company_id=2))                  # công ty khác
    session.add(TransportOrder(id=1, delivery_stop_id=1, order_code="ORD-01"))   # cột bắt buộc của bảng kiện (SQLite)
    session.flush()
    for pid in range(1, 7):                                               # 6 khối của yêu cầu 1
        session.add(CargoPackage(id=pid, actual_length=100, actual_width=100, actual_height=100, actual_weight_kg=50,
                                 order_id=1))
        session.add(DeliveryRequirementPackage(delivery_requirement_id=1, package_id=pid))
    for pid, dest, size in ((41, 31, 60), (42, 30, 50), (43, 31, 40), (44, 30, 30)):
        session.add(CargoPackage(id=pid, actual_length=size, actual_width=size, actual_height=size,
                                 actual_weight_kg=Decimal("10.5"), requirement_destination_id=dest, order_id=1))
        session.add(DeliveryRequirementPackage(delivery_requirement_id=3, package_id=pid))
    session.commit()
    try:
        yield session
    finally:
        session.close()
        engine.dispose()


def test_requirement_cargo_is_the_trip_cargo_java_would_build(db):
    runner = make_offline_runner()
    trip_stops, trip_packages, trip_warnings = runner.trip_cargo(102, db)
    req_stops, req_packages, req_warnings = runner.requirement_cargo([3], 1, db)

    assert [s.sequence for s in req_stops] == [s.sequence for s in trip_stops] == [1, 2]
    assert [s.id for s in req_stops] == ["R3-D30", "R3-D31"]
    assert [p.model_dump() for p in req_packages] == [p.model_dump() for p in trip_packages]
    assert [(p.id, p.stop_index) for p in req_packages] == [("42", 1), ("44", 1), ("41", 2), ("43", 2)]
    assert [w.model_dump() for w in req_warnings] == [w.model_dump() for w in trip_warnings]


def test_requirement_of_another_company_is_not_found(db):
    with pytest.raises(AppException) as error:
        make_offline_runner().requirement_cargo([3, 9], 1, db)
    assert error.value.error_code.code == "DELIVERY_REQUIREMENT_NOT_FOUND"


@pytest.fixture
def api(db, service_token):
    from app.config.database import get_db
    from app.controller.optimization.optimization_router import get_async_runner
    from app.main import app
    from tests.optimization_legacy_fixtures import restored_overrides

    runner = make_offline_runner(optimization_client=_client())
    with restored_overrides(app, {get_db: lambda: db, get_async_runner: lambda: runner}):
        client = TestClient(app)
        headers = {"Authorization": f"Bearer {service_token()}"}
        yield lambda body: client.post("/api/v2/optimization/vehicle-suggestions", json=body, headers=headers)


def test_endpoint_answers_one_row_per_vehicle_in_request_order(api, review3):
    response = api({"company_id": 1, "trip_id": 101, "vehicle_ids": [15, 13, 11, 14, 12], "time_budget_sec": 60})

    assert response.status_code == 200, response.text
    data = response.json()["data"]
    assert data["packing_checked"] is True
    rows = [(r["vehicle_id"], r["result"], r["placed"], r["total"]) for r in data["results"]]
    assert rows == [(15, "FULL", 6, 6), (13, "CANNOT_FIT", 0, 6), (11, "FULL", 6, 6), (14, "SHORT", 4, 6),
                    (12, "FULL", 6, 6)]
    by_id = {r["vehicle_id"]: r for r in data["results"]}
    assert by_id[11]["build"] == by_id[12]["build"] == "BASIC1"     # cùng loại: một lần xếp, cùng kết quả
    assert by_id[13]["build"] is None


def test_endpoint_from_requirements_builds_the_same_problem(api, review3):
    response = api({"company_id": 1, "requirement_ids": [1], "vehicle_ids": [11, 14], "time_budget_sec": 60})

    assert response.status_code == 200, response.text
    assert [(r["result"], r["placed"]) for r in response.json()["data"]["results"]] == [("FULL", 6), ("SHORT", 4)]


@pytest.mark.parametrize("source", [{"trip_id": 101}, {"requirement_ids": [1]}])
@pytest.mark.parametrize("sent, used", [({"algorithm_name": "EP_DBLF_GA_AI"}, "EP_DBLF_GA_AI"), ({}, None)])
def test_endpoint_passes_the_company_package_on(api, review3, monkeypatch, source, sent, used):
    seen = []
    monkeypatch.setattr(vehicle_suggestions, "try_vehicle_types",
                        lambda trials, client, end, algorithm_name=None: seen.append(algorithm_name) or trials)
    response = api({"company_id": 1, "vehicle_ids": [11], **source, **sent})

    assert response.status_code == 200, response.text
    assert seen == [used]


@pytest.mark.parametrize("body, status, code", [
    ({"company_id": 1, "trip_id": 101, "vehicle_ids": [21]}, 404, "VEHICLE_NOT_FOUND"),
    ({"company_id": 2, "trip_id": 101, "vehicle_ids": [21]}, 404, "TRIP_NOT_FOUND"),
    ({"company_id": 1, "requirement_ids": [9], "vehicle_ids": [11]}, 404, "DELIVERY_REQUIREMENT_NOT_FOUND"),
    ({"company_id": 1, "trip_id": 101, "requirement_ids": [1], "vehicle_ids": [11]}, 400, "INVALID_INPUT"),
    ({"company_id": 1, "vehicle_ids": [11]}, 400, "INVALID_INPUT"),
    ({"company_id": 1, "trip_id": 101, "vehicle_ids": [11, 11]}, 400, "INVALID_INPUT"),
])
def test_endpoint_rejects_foreign_or_malformed_input(api, review3, body, status, code):
    response = api(body)
    assert response.status_code == status, response.text
    assert response.json()["code"] == code


# --------------------------------------------------------------------------------------------- lớp 3 (điểm 5, 6)
def _l3_problem(time_limit: int = 30) -> ProblemRequest:
    return bai(L3_SEED, n=L3_N, stops=1, axles=False, algorithm="EP_DBLF_GA_AI", time_limit=time_limit)


def _l3_smaller() -> smaller_vehicle.SmallerVehicleData:
    return smaller_vehicle.SmallerVehicleData(vehicle_id="2", vehicle=xe(axles=False, inner_l=L3_SMALL_L))


def test_smaller_vehicle_fits_only_with_search(review3):
    problem, smaller, client = _l3_problem(), _l3_smaller(), _client()
    far = time.monotonic() + 600

    without_search = smaller_vehicle.try_smaller(problem, smaller, client, far, max_evals=0)
    with_search = smaller_vehicle.try_smaller(problem, smaller, client, far, max_evals=L3_EVALS)
    again = smaller_vehicle.try_smaller(problem, smaller, client, far, max_evals=L3_EVALS)

    assert (without_search["placed"], without_search["fits"]) == (L3_N - 1, False)   # M9 + bước 4.4: thiếu 1 kiện
    assert with_search == again == {"vehicle_id": "2", "placed": L3_N, "total": L3_N, "fits": True}


def test_check_writes_the_entry_only_for_ultimate_with_enough_time(review3, monkeypatch):
    monkeypatch.setattr(smaller_vehicle, "MAX_EVALS", L3_EVALS)
    monkeypatch.setattr(settings, "R3_ULTIMATE_SMALLER_SEC", 120.0)
    client, smaller = _client(), _l3_smaller()

    entry = smaller_vehicle.check(_l3_problem(time_limit=300), smaller, client, time.monotonic(), "job-1")
    assert entry == {"code": "SMALLER_VEHICLE_FITS", "package_ids": [], "vehicle_id": "2", "placed": L3_N,
                     "total": L3_N}
    # Còn ít giờ hơn ngân sách lớp 3: bỏ qua, không thử.
    with patch.object(smaller_vehicle, "try_smaller") as tried:
        assert smaller_vehicle.check(_l3_problem(time_limit=60), smaller, client, time.monotonic(), "job-1") is None
        pro = _l3_problem(time_limit=300).model_copy(update={"algorithm_name": "EP_DBLF_GA"})
        assert smaller_vehicle.check(pro, smaller, client, time.monotonic(), "job-1") is None
        tried.assert_not_called()


def test_snapshot_round_trip_keeps_the_main_problem_plain():
    problem, smaller = _l3_problem(), _l3_smaller()
    attached = smaller_vehicle.attach(problem, smaller)
    snapshot = attached.model_dump_json()

    plain, got = smaller_vehicle.split(attached)
    assert type(plain) is ProblemRequest and got == smaller
    assert plain.model_dump() == problem.model_dump()
    assert ProblemRequest.model_validate_json(snapshot).model_dump() == problem.model_dump()
    assert smaller_vehicle.from_json(snapshot) == smaller
    assert smaller_vehicle.from_json(problem.model_dump_json()) is None
    assert smaller_vehicle.from_json('{"smaller_vehicle": {"vehicle_id": 1}}') is None     # hỏng: bỏ qua, không ném
    assert smaller_vehicle.attach(problem, None) is problem


def _dump(result) -> dict:
    out = json.loads(result.model_dump_json())
    out.get("metrics", {}).pop("computation_ms", None)
    return out


@pytest.fixture
def job_db():
    engine = create_engine("sqlite:///:memory:", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    session = sessionmaker(bind=engine)()
    session.add(VehicleType(id=1, name="Tải 420", inner_length=420, inner_width=200, inner_height=200,
                            door_width=200, door_height=200, max_payload_kg=3500, max_cog_offset_ratio=0.15))
    session.add(Vehicle(id=1, license_plate="51C-1", vehicle_type_id=1, company_id=1))
    session.add(Trip(id=101, company_id=1, vehicle_id=1, status="PLANNED"))
    session.commit()
    try:
        yield session
    finally:
        session.close()
        engine.dispose()


def test_main_ultimate_result_is_unchanged_with_a_smaller_vehicle_v1(review3, monkeypatch, job_db):
    from app.service.optimize.optimization_job_service import OptimizationJobService

    patch_search(monkeypatch)
    monkeypatch.setattr(smaller_vehicle, "MAX_EVALS", L3_EVALS)
    monkeypatch.setattr(settings, "R3_ULTIMATE_SMALLER_SEC", 120.0)
    trip = job_db.query(Trip).first()
    saved = {}

    def run(problem):
        job = spring_reserved_job(job_db, trip, tier="ULTIMATE", time_limit_sec=300)
        persistence = Mock()
        persistence.save.side_effect = lambda uuid, result, db: saved.__setitem__(uuid, result)
        runner = make_offline_runner(job_service=OptimizationJobService(), optimization_client=_client(),
                                     persistence_service=persistence)
        asyncio.run(runner.run(job.job_uuid, problem=problem, db=job_db))
        job_db.refresh(job)
        return job, saved[job.job_uuid]

    plain_job, plain = run(_l3_problem(time_limit=300))
    with_job, with_smaller = run(smaller_vehicle.attach(_l3_problem(time_limit=300), _l3_smaller()))

    assert _dump(with_smaller) == _dump(plain)
    assert len(plain.placements) == L3_N
    entries = [w for w in (with_job.data_warnings or []) if w.get("code") == "SMALLER_VEHICLE_FITS"]
    assert entries == [{"code": "SMALLER_VEHICLE_FITS", "package_ids": [], "vehicle_id": "2", "placed": L3_N,
                        "total": L3_N}]
    assert not [w for w in (plain_job.data_warnings or []) if w.get("code") == "SMALLER_VEHICLE_FITS"]
    assert with_job.status == plain_job.status


def test_main_ultimate_result_is_unchanged_with_a_smaller_vehicle_v2(review3, monkeypatch):
    """V2: xe nhỏ hơn nằm trong bản chụp; bộ giải của phần chính nhận đúng bài thuần như khi không có nó."""
    from app.service.optimize.async_optimization_runner import AsyncOptimizationRunner

    patch_search(monkeypatch)
    monkeypatch.setattr(smaller_vehicle, "MAX_EVALS", L3_EVALS)
    monkeypatch.setattr(settings, "R3_ULTIMATE_SMALLER_SEC", 120.0)

    class Recording(OptimizationClient):
        def __init__(self):
            super().__init__(engine_url="")
            self.seen = []

        async def solve(self, problem):
            self.seen.append(problem)
            return await super().solve(problem)

    def execute(problem_json):
        runner = AsyncOptimizationRunner.__new__(AsyncOptimizationRunner)
        runner.optimization_client = Recording()
        runner.persistence_service = Mock()
        runner.engine_exception_handler = Mock()
        runner.engine_exception_handler.classify_result.return_value = "COMPLETED"
        protocol = Mock(heartbeat_seconds=60)
        protocol.begin.return_value = True
        runner._execute_owned(protocol, "job-v2", 1, problem_json)
        protocol.finalize.assert_called_once()
        assert protocol.finalize.call_args.args[2] == "COMPLETED"
        db = Mock()
        protocol.finalize.call_args.kwargs["write_result"](db)
        saved = runner.persistence_service.save.call_args.args[1]
        written = db.query.return_value.filter.return_value.update.call_args
        warnings = list(written.args[0].values())[0] if written else []
        return runner.optimization_client.seen, saved, warnings

    plain_json = _l3_problem(time_limit=300).model_dump_json()
    with_json = smaller_vehicle.attach(_l3_problem(time_limit=300), _l3_smaller()).model_dump_json()
    seen_plain, plain, plain_warnings = execute(plain_json)
    seen_with, with_smaller, warnings = execute(with_json)

    assert [type(p) for p in seen_with] == [ProblemRequest]
    assert seen_with[0].model_dump() == seen_plain[0].model_dump()
    assert _dump(with_smaller) == _dump(plain)
    assert [w for w in warnings if w["code"] == "SMALLER_VEHICLE_FITS"] == [
        {"code": "SMALLER_VEHICLE_FITS", "package_ids": [], "vehicle_id": "2", "placed": L3_N, "total": L3_N}]
    assert not [w for w in plain_warnings if w["code"] == "SMALLER_VEHICLE_FITS"]
