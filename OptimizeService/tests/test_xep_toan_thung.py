"""Luật xếp từ thay đổi 14/12/2026 (hướng Review 3): kiện của điểm giao sau xếp trước;
bộ đọc dữ liệu chuyến không đưa các cờ đã bỏ của hồ sơ kiện vào bộ giải."""
import pytest

from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData, VehicleData
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_packing_profile_rules import trip_db  # noqa: F401 - fixture dùng chung


def _solve(packages, stops):
    vehicle = VehicleData(
        inner_l=400, inner_w=200, inner_h=200, max_payload_kg=5000, door_w=200, door_h=200,
        front_axle_x=-100, rear_axle_x=300, front_axle_limit_kg=6000, rear_axle_limit_kg=10000,
        empty_front_axle_load_kg=2000, empty_rear_axle_load_kg=2000,
    )
    problem = ProblemRequest(vehicle=vehicle, packages=packages, stops=stops,
                             objective="MAX_VOLUME_UTIL", time_limit_sec=60)
    return OptimizationClient(token_provider=object()).solve_in_process(problem)


def _box(package_id, stop_index, l=100, w=200, h=100):
    return PackageData(id=package_id, l=l, w=w, h=h, weight=50, stop_index=stop_index, allowed_rotations=[0])


def test_later_stop_is_loaded_first_even_when_its_boxes_are_smaller():
    """Thứ tự xếp theo điểm giao trước, thể tích sau: kiện nhỏ của điểm cuối vẫn lên xe trước kiện lớn của điểm đầu."""
    result = _solve(
        [_box("diem-1", 1, h=150), _box("diem-2", 2, h=50)],
        [StopData(id=1, sequence=1), StopData(id=2, sequence=2)],
    )
    step = {str(p.package_id): p.step_sequence for p in result.placements}
    assert result.unplaced == []
    assert step["diem-2"] < step["diem-1"]


def test_dropped_profile_fields_do_not_reach_the_solver(trip_db):  # noqa: F811
    add, build = trip_db
    add(1, 1, dict(max_layers=2, min_support_ratio=0.95, must_load=True, priority=1, packing_group="A",
                   top_load_capacity_kg_m2=100))
    package = build()["1"]
    assert (package.max_layers, package.min_support_ratio, package.priority, package.packing_group) == (None,) * 4
    assert package.must_load is False
    assert package.top_load_capacity_kg_m2 is None


@pytest.mark.parametrize("declared, expected", [(12, 12.0), (None, 30.0)])
def test_declared_top_load_still_beats_the_package_type(trip_db, declared, expected):  # noqa: F811
    add, build = trip_db
    add(1, 1, dict(max_top_load_kg=declared))
    assert build()["1"].max_stack_weight_kg == expected
