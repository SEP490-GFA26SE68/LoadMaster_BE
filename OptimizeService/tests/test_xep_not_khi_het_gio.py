"""
Xếp nốt kiện bị bỏ vì hết giờ (07/12/2026).

Lỗi thật: chuyến 500 kiện giống nhau (38 × 25 × 13 cm, 1 kg), xe 620 × 215 × 210 cm, gói ULTIMATE, 60 s — cả ba phương
án chỉ 136 kiện, 364 kiện còn lại mang mã OPTIMIZATION_TIME_LIMIT_REACHED dù thùng còn 94 % thể tích. Nguyên nhân: bước
kiểm phương án chậm (check_stacking O(n²) mỗi chỗ đặt, tìm trình tự dỡ duyệt mọi kiện cho mỗi lần kiểm chỗ đỡ) nên phương
án 500 / 500 kiện của bộ dựng lmai bị bỏ vì hết giờ kiểm, bộ dựng cũ chạy với chút thời gian còn lại.
"""
import random
import time

import pytest

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse, MetricsData, PlacementData, UnplacedData
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData, VehicleData
from app.service.optimize import constraint_engine as CE
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.fill_remaining import fill_remaining
from app.service.optimize.load_balance_search import validate_plan
from app.service.optimize.optimization_client import OptimizationClient, lmai_target

TIME_CODE = "OPTIMIZATION_TIME_LIMIT_REACHED"


@pytest.fixture(autouse=True)
def physics_v2(monkeypatch):
    """Cấu hình của chuyến lỗi: luật vật lý mới + điểm J."""
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", True)
    monkeypatch.setattr(settings, "PLAN_SCORE_J", True)


def vehicle(**update) -> VehicleData:
    data = dict(inner_l=620, inner_w=215, inner_h=210, max_payload_kg=4950, door_w=205, door_h=200,
                front_axle_x=-110, rear_axle_x=430, front_axle_limit_kg=3100, rear_axle_limit_kg=6400,
                empty_front_axle_load_kg=2150, empty_rear_axle_load_kg=1850, max_cog_offset_ratio=0.15,
                max_cog_offset_ratio_y=0.10, floor_load_capacity_kg_m2=500)
    data.update(update)
    return VehicleData(**data)


def boxes(n: int, stops: int, **update) -> ProblemRequest:
    packages = [PackageData(id=f"p{i:04d}", l=38, w=25, h=13, weight=1, allowed_rotations=[0, 1, 2, 3, 4, 5],
                            stop_index=1 + i % stops, max_stack_weight_kg=45, rotation_allowed=True,
                            top_load_capacity_kg_m2=470) for i in range(n)]
    return ProblemRequest(vehicle=update.pop("vehicle", vehicle()), packages=packages,
                          stops=[StopData(id=s + 1, sequence=s + 1) for s in range(stops)],
                          algorithm_name="EP_DBLF_GA_AI", seed=1, **update)


def timed_out(problem: ProblemRequest, placements=()) -> EngineOptimizationResponse:
    placed = {str(p.package_id) for p in placements}
    return EngineOptimizationResponse(
        placements=list(placements),
        unplaced=[UnplacedData(package_id=p.id, reason="CONSTRAINT_VIOLATED", violated_constraints=[TIME_CODE])
                  for p in problem.packages if str(p.id) not in placed],
        metrics=MetricsData(packed_count=len(placements), volume_utilization=0, weight_utilization=0,
                            computation_ms=0),
        algorithm_name="EP_DBLF",
    )


@pytest.mark.parametrize("stops", [1, 4])
def test_fill_places_every_time_limited_package(stops):
    """Mọi kiện bị bỏ vì hết giờ được xếp nốt; cả phương án qua lần kiểm đầy đủ (validate_plan) độc lập."""
    problem = boxes(150, stops)
    t0 = time.monotonic()
    filled = fill_remaining(problem, timed_out(problem), OptimizationClient(), time.monotonic() + 60)
    assert filled is not None
    assert len(filled.placements) == 150 and not filled.unplaced
    assert time.monotonic() - t0 < 20
    packages = {str(p.id): p for p in problem.packages}
    assert validate_plan(filled.placements, problem.vehicle, packages, time.monotonic() + 120) == []
    assert [p.step_sequence for p in filled.placements] == list(range(1, 151))


def test_fill_keeps_existing_placements_and_other_reasons():
    """Chỗ đặt đã có giữ nguyên; kiện bị bỏ vì lý do khác (không phải hết giờ) không bị xét lại."""
    problem = boxes(40, 2)
    first = fill_remaining(problem, timed_out(problem, []), OptimizationClient(), time.monotonic() + 60)
    kept = first.placements[:10]
    other = str(problem.packages[-1].id)
    start = timed_out(problem, kept)
    start = start.model_copy(update={"unplaced": [
        u.model_copy(update={"violated_constraints": ["PACKAGE_CANNOT_PASS_DOOR"]}) if str(u.package_id) == other else u
        for u in start.unplaced]})
    filled = fill_remaining(problem, start, OptimizationClient(), time.monotonic() + 60)
    assert filled.placements[:10] == kept
    assert [(str(u.package_id), u.violated_constraints) for u in filled.unplaced] == [(other, ["PACKAGE_CANNOT_PASS_DOOR"])]


def test_fill_stops_at_payload():
    """Tải trọng xe chỉ đủ 30 kiện: xếp nốt đúng 30, phần còn lại mang lý do thật (vượt tải), không còn mã hết giờ."""
    problem = boxes(50, 1, vehicle=vehicle(max_payload_kg=30))
    filled = fill_remaining(problem, timed_out(problem), OptimizationClient(), time.monotonic() + 60)
    assert len(filled.placements) == 30
    assert {tuple(u.violated_constraints) for u in filled.unplaced} == {("WEIGHT_LIMIT_EXCEEDED",)}


def test_fill_nothing_to_do():
    problem = boxes(5, 1)
    done = fill_remaining(problem, timed_out(problem), OptimizationClient(), time.monotonic() + 60)
    assert fill_remaining(problem, done, OptimizationClient(), time.monotonic() + 60) is None
    assert fill_remaining(problem, timed_out(problem), OptimizationClient(), time.monotonic() - 1) is None


def test_job_out_of_time_still_places_remaining_packages(monkeypatch):
    """Đường chạy thật của gói ULTIMATE với giới hạn 10 s cho 200 kiện, bộ dựng chỉ được 1 s (phần giữ cho bước kiểm
    lớn): bộ dựng hết giờ, kiện còn lại được xếp nốt (không còn mã hết giờ khi thùng còn chỗ), job vượt giới hạn không
    quá phần xếp nốt (min(180 s, 60 % giới hạn) → 6 s) cộng dung sai máy chậm."""
    monkeypatch.setattr(settings, "OPTIMIZATION_LMAI_BUILDER_ENABLED", False)
    monkeypatch.setattr(settings, "OPTIMIZATION_CHECK_RESERVE_RATIO", 0.9)
    problem = boxes(200, 4, time_limit_sec=10)
    t0 = time.monotonic()
    result = OptimizationClient().solve_candidates(problem)
    elapsed = time.monotonic() - t0
    assert elapsed < 10 + 6.0 + 1.0
    for candidate in result.candidates:
        assert len(candidate.result.placements) == 200
        assert not candidate.result.unplaced


def test_fill_can_be_turned_off(monkeypatch):
    monkeypatch.setattr(settings, "OPTIMIZATION_FILL_GRACE_SEC", 0.0)
    layouts = [timed_out(boxes(5, 1))]
    assert OptimizationClient()._fill_time_limited(boxes(5, 1), layouts, time.monotonic() + 10) is layouts


def test_stacking_index_matches_full_scan(monkeypatch):
    """check_stacking với chỉ mục mặt trên cho đúng kết quả (cả câu chi tiết) như vòng duyệt mọi kiện trước đây."""
    rng = random.Random(7)
    packages = {}
    for trial in range(60):
        placements = []
        for i in range(rng.randint(2, 25)):
            key = f"t{trial}-{i}"
            packages[key] = PackageData(id=key, l=40, w=30, h=20, weight=rng.choice([1, 5, 20, 60]),
                                        top_load_capacity_kg_m2=rng.choice([None, 0, 100, 470, 3000]),
                                        max_stack_weight_kg=rng.choice([None, 10, 45]))
            x, y = rng.choice([0, 20, 40, 80]), rng.choice([0, 15, 30])
            z = rng.choice([0, 20, 40, 60, 20.00005])
            placements.append(PlacementData(package_id=key, x=x, y=y, z=z, packed_l=40, packed_w=30, packed_h=20,
                                            rotation_type=0, step_sequence=i + 1))
        for v2 in (False, True):
            monkeypatch.setattr(settings, "PHYSICS_RULES_V2", v2)
            new = ConstraintEngine.check_stacking(placements[-1], placements[:-1], packages,
                                                  floor_load_capacity_kg_m2=500 if v2 else None)
            with monkeypatch.context() as m:
                m.setattr(CE._TopFaceIndex, "near", lambda self, z, x0, x1, n=len(placements): list(range(n)))
                old = ConstraintEngine.check_stacking(placements[-1], placements[:-1], packages,
                                                      floor_load_capacity_kg_m2=500 if v2 else None)
            assert (new.passed, new.violation_code, new.detail) == (old.passed, old.violation_code, old.detail)


@pytest.mark.parametrize("limit, target", [(60, 45.0), (120, 90.0), (180, 135.0), (30, 30.0)])
def test_lmai_target_follows_time_limit(limit, target):
    """Các bước Lumo dùng được phần thời gian thêm khi job dài hơn 60 s (LoadMasterService cho giới hạn tăng theo số
    kiện); 60 s giữ nguyên 45 s như trước."""
    assert lmai_target(100.0, 100.0 + limit) == pytest.approx(100.0 + target)
