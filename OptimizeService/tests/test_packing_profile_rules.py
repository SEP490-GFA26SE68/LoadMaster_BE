"""Hồ sơ xếp hàng riêng của kiện > loại kiện > mặc định cũ. Dữ liệu giả, SQLite trong bộ nhớ, không HTTP."""
from types import SimpleNamespace as NS

import pytest

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import PlacementData
from app.service.optimize import packing_profile_rules as rules
from app.service.optimize.async_optimization_runner import AsyncOptimizationRunner as Runner
from app.service.optimize.constraint_engine import ConstraintEngine

ALL = [0, 1, 2, 3, 4, 5]


def profile(**fields):
    base = dict(orientation=None, upright_only=None, fragility_level=None, stackable=None, max_top_load_kg=None,
                max_layers=None, top_load_capacity_kg_m2=None)
    base.update(fields)
    return NS(**base)


# ---------------------------------------------------------------- hướng xoay
@pytest.mark.parametrize("prof", [None, profile(), profile(orientation=""), profile(orientation="  ")])
def test_no_type_without_profile_orientation_keeps_original_only(prof):
    assert rules.rotations_without_type(prof) == ([0], False)


@pytest.mark.parametrize("value, upright, expected", [
    ("0,2", False, [0, 1]),          # mã hồ sơ 2 = WLH = mã bộ giải 1
    ("LWH,HWL", False, [0, 5]),
    ("0,1,2,3,4,5", False, ALL),
    ("0,1,2,3,4,5", True, [0, 1]),   # upright_only thu hẹp tiếp
    ("1", False, [2]),               # đúng một hướng khác 0: công tắc tổng vẫn phải bật
])
def test_no_type_profile_orientation_gives_solver_rotations(value, upright, expected):
    allowed, rotation_allowed = rules.rotations_without_type(profile(orientation=value, upright_only=upright))
    assert allowed == expected
    assert rotation_allowed is any(code != 0 for code in expected)


def test_typed_package_profile_only_narrows():
    assert rules.restrict_rotations([0, 1], profile(orientation="0,1,2,3,4,5")) == [0, 1]
    assert rules.restrict_rotations(ALL, profile(orientation="LWH,HWL")) == [0, 5]
    assert rules.restrict_rotations([2, 4], None) == [2, 4]


# ---------------------------------------------------------------- dễ vỡ, tải chồng, σ
@pytest.mark.parametrize("level, type_fragile, expected", [
    (None, True, True), (None, False, False), (2, True, False), (3, False, True), (5, False, True), (0, True, False)])
def test_fragile_profile_level_wins_over_type(level, type_fragile, expected):
    assert rules.resolve_fragile(type_fragile, profile(fragility_level=level)) is expected


@pytest.mark.parametrize("prof, type_stack, expected", [
    (None, 40, 40.0), (profile(), None, None), (profile(), 40, 40.0),
    (profile(stackable=False, max_top_load_kg=99), 40, 0.0),
    (profile(stackable=True, max_top_load_kg=15), 40, 15.0),
    (profile(max_top_load_kg=0), None, 0.0),
    # max_layers: xấp xỉ bảo thủ (max_layers − 1) × khối lượng của chính kiện (10 kg)
    (profile(max_layers=3), 40, 20.0),
    (profile(max_layers=5), 25, 25.0),
    (profile(max_layers=1), 40, 0.0),
    (profile(max_layers=3), None, None),   # chưa khai tải chồng vẫn là không nhận tải
])
def test_max_stack_precedence_and_layers(prof, type_stack, expected):
    assert rules.resolve_max_stack(type_stack, prof, 10) == expected


@pytest.mark.parametrize("prof, type_sigma, expected", [
    (None, 500, 500.0), (profile(), None, None), (profile(), 500, 500.0),
    (profile(top_load_capacity_kg_m2=800, stackable=False), 500, 800.0),
    (profile(stackable=False), 500, 0.0),
    (profile(fragility_level=4, max_top_load_kg=20), 500, 0.0),
    (profile(fragility_level=1), 500, 500.0),
    (profile(max_top_load_kg=20), 500, 20 / (0.5 * 0.4)),         # K / A_top, A_top = 50 × 40 cm
    (profile(max_layers=2), 500, min(500.0, 10 / (0.5 * 0.4))),  # 1 tầng × 10 kg trên 0,2 m²
    (profile(max_layers=2), None, None),
])
def test_sigma_precedence_and_layers(prof, type_sigma, expected):
    value = rules.resolve_sigma(type_sigma, prof, 50, 40, 10)
    if expected is None:
        assert value is None
    else:
        assert value == pytest.approx(expected)


# ---------------------------------------------------------------- dựng bài từ DB
@pytest.fixture
def trip_db():
    from sqlalchemy import create_engine
    from sqlalchemy.orm import Session
    from app.config.database import Base
    from app.entity.trip_model import (VehicleType, Vehicle, Trip, DeliveryStop, TransportOrder, PackageType,
                                       CargoPackage, DeliveryRequirement, DeliveryRequirementPackage,
                                       CargoPackagePackingProfile)
    engine = create_engine("sqlite:///:memory:")
    Base.metadata.create_all(engine)
    with Session(engine) as db:
        db.add_all([
            VehicleType(id=1, inner_length=620, inner_width=240, inner_height=250, door_width=210, door_height=210,
                        max_payload_kg=5000, max_cog_offset_ratio=0.15),
            Vehicle(id=1, vehicle_type_id=1, license_plate="SYNTHETIC"), Trip(id=12, vehicle_id=1),
            DeliveryRequirement(id=1, trip_id=12),
            DeliveryStop(id=1, trip_id=12, delivery_requirement_id=1, stop_sequence=1),
            TransportOrder(id=1, delivery_stop_id=1),
            PackageType(id=1, length=40, width=30, height=25, rotation_allowed=True, allow_rotate_x=True,
                        allow_rotate_y=True, allow_rotate_z=True, is_fragile=True, max_stack_weight_kg=30,
                        top_load_capacity_kg_m2=400),
        ])
        db.commit()
        runner = Runner.__new__(Runner)

        def add(pid, type_id, prof):
            db.add(CargoPackage(id=pid, order_id=1, package_type_id=type_id, actual_weight_kg=10,
                                actual_length=50, actual_width=40, actual_height=30))
            db.add(DeliveryRequirementPackage(delivery_requirement_id=1, package_id=pid))
            if prof is not None:
                db.add(CargoPackagePackingProfile(id=pid, package_id=pid, **prof))
            db.commit()

        def build(full=False):
            request = runner.build_problem_request_for_trip(12, "MAX_VOLUME", 60, db, algorithm_name="EP_DBLF")
            return request if full else {p.id: p for p in request.packages}

        yield add, build
    engine.dispose()


def test_regression_packages_without_profile_or_with_empty_profile(trip_db):
    """Kiện cũ: không hồ sơ, hoặc hồ sơ mọi ô trống — PackageData y như trước khi đọc thêm hồ sơ."""
    add, build = trip_db
    add(1, None, None)
    add(2, None, {})
    add(3, 1, None)
    add(4, 1, {})
    packages = build()
    for pid in ("1", "2"):
        p = packages[pid]
        assert (p.allowed_rotations, p.rotation_allowed, p.fragile, p.max_stack_weight_kg,
                p.top_load_capacity_kg_m2) == ([0], False, False, None, None)
    for pid in ("3", "4"):
        p = packages[pid]
        assert (p.allowed_rotations, p.rotation_allowed, p.fragile, p.max_stack_weight_kg,
                p.top_load_capacity_kg_m2) == (ALL, True, True, 30.0, 400.0)


def test_profile_fields_reach_the_solver(trip_db):
    add, build = trip_db
    add(1, None, dict(orientation="0,2", upright_only=True, fragility_level=4))
    add(2, None, dict(orientation="LWH,HWL", stackable=False))
    add(3, 1, dict(fragility_level=1, max_top_load_kg=12, max_layers=2))
    packages = build()
    one, two, three = packages["1"], packages["2"], packages["3"]
    assert (one.allowed_rotations, one.rotation_allowed, one.fragile) == ([0, 1], True, True)
    assert one.top_load_capacity_kg_m2 == 0.0
    assert (two.allowed_rotations, two.rotation_allowed) == ([0, 5], True)
    assert (two.max_stack_weight_kg, two.top_load_capacity_kg_m2) == (0.0, 0.0)
    assert three.fragile is False
    assert three.max_stack_weight_kg == 10.0                       # min(12, (2 − 1) × 10)
    assert three.top_load_capacity_kg_m2 == pytest.approx(10 / 0.2)  # min(12 / 0,2, 10 / 0,2)


def test_type_missing_warning_skips_packages_that_rotate_by_profile(trip_db):
    add, build = trip_db
    add(1, None, None)
    add(2, None, dict(orientation="0,1"))
    add(3, None, dict(stackable=False))
    warnings = {w.code: w.package_ids for w in build(full=True).data_warnings}
    assert warnings["PACKAGE_TYPE_MISSING"] == ["1", "3"]
    assert warnings["TOP_LOAD_CAPACITY_MISSING"] == ["1", "2"]  # "không cho chồng" là σ = 0, không thiếu


@pytest.mark.parametrize("physics_v2", [False, True])
def test_max_layers_one_blocks_any_box_on_top(monkeypatch, physics_v2):
    """max_layers = 1 nghĩa là không gì được đặt lên — qua đúng bộ kiểm của mọi bộ giải."""
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", physics_v2)
    from app.dto.optimization.engine.problem_request import PackageData
    prof = profile(max_layers=1)
    bottom = PackageData(id="B", l=50, w=40, h=30, weight=10,
                         max_stack_weight_kg=rules.resolve_max_stack(100, prof, 10),
                         top_load_capacity_kg_m2=rules.resolve_sigma(5000, prof, 50, 40, 10))
    top = PackageData(id="T", l=50, w=40, h=30, weight=1)
    packages = {"B": bottom, "T": top}
    below = PlacementData(package_id="B", x=0, y=0, z=0, packed_l=50, packed_w=40, packed_h=30)
    above = PlacementData(package_id="T", x=0, y=0, z=30, packed_l=50, packed_w=40, packed_h=30)
    assert not ConstraintEngine.check_stacking(above, [below], packages).passed
    # Không có max_layers: cùng chỗ đặt được.
    free = bottom.model_copy(update=dict(max_stack_weight_kg=100.0, top_load_capacity_kg_m2=5000.0))
    assert ConstraintEngine.check_stacking(above, [below], {"B": free, "T": top}).passed
