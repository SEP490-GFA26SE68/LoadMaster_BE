"""Hồ sơ xếp hàng riêng của kiện > loại kiện > mặc định cũ. Dữ liệu giả, SQLite trong bộ nhớ, không HTTP."""
from types import SimpleNamespace as NS

import pytest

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
    (None, True, True),
    (None, False, False),
    (2, True, True),
    (3, False, False),
    (5, False, False),
    (0, True, True),
])
def test_profile_fragility_preserves_type_hard_constraint(
    level, type_fragile, expected
):
    assert rules.resolve_fragile(
        type_fragile,
        profile(fragility_level=level)
    ) is expected


@pytest.mark.parametrize("prof, type_stack, expected", [
    (None, 40, 40.0),
    (profile(), None, None),
    (profile(), 40, 40.0),
    (profile(stackable=False, max_top_load_kg=99), 40, 0.0),
    (profile(stackable=True, max_top_load_kg=15), 40, 15.0),
    (profile(max_top_load_kg=0), None, 0.0),
    (profile(max_layers=3), 40, 40.0),
    (profile(max_layers=5), 25, 25.0),
    (profile(max_layers=1), 40, 40.0),
    (profile(max_layers=3), None, None),
])
def test_max_stack_precedence_and_layers(
    prof, type_stack, expected
):
    assert rules.resolve_max_stack(
        type_stack, prof, 10
    ) == expected


@pytest.mark.parametrize("prof, type_sigma, expected", [
    (None, 500, 500.0),
    (profile(), None, None),
    (profile(), 500, 500.0),
    (profile(top_load_capacity_kg_m2=800), 500, 800.0),
    (profile(top_load_capacity_kg_m2=800, stackable=False), 500, 0.0),
    (profile(stackable=False), 500, 0.0),
    (profile(fragility_level=4, max_top_load_kg=20), 500, 500.0),
    (profile(fragility_level=1), 500, 500.0),
    (profile(max_top_load_kg=20), 500, 500.0),
    (profile(max_layers=2), 500, 500.0),
    (profile(max_layers=2), None, None),
])
def test_sigma_precedence_and_layers(
    prof, type_sigma, expected
):
    value = rules.resolve_sigma(
        type_sigma, prof, 50, 40, 10
    )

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

