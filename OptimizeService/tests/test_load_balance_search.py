"""Synthetic safety regressions, NOT a reproduction of the unavailable 18-package production payload."""
import logging
import random
import time

import pytest

from app.dto.optimization.engine.engine_response import PlacementData
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData, VehicleData
from app.service.optimize.load_balance_search import LoadBalanceSearch, validate_plan
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator


def vehicle(**overrides):
    data = dict(inner_l=620, inner_w=240, inner_h=250, door_w=210, door_h=210,
                max_payload_kg=5000, max_cog_offset_ratio=0.15, front_axle_x=100, rear_axle_x=350,
                front_axle_limit_kg=2200, rear_axle_limit_kg=3300,
                empty_front_axle_load_kg=1500, empty_rear_axle_load_kg=1800)
    data.update(overrides)
    return VehicleData(**data)


def package(id, stop=1, weight=10, l=40, w=30, h=25, **overrides):
    data = dict(id=str(id), stop_index=stop, weight=weight, l=l, w=w, h=h,
                rotation_allowed=False, allowed_rotations=[0])
    data.update(overrides)
    return PackageData(**data)


def problem(packages, **kwargs):
    return ProblemRequest(vehicle=kwargs.pop("vehicle", vehicle()), packages=packages,
                          stops=[StopData(id=f"S{s}", sequence=s) for s in sorted({p.stop_index for p in packages})],
                          **kwargs)


def placement(p, x, y=100, z=0):
    return PlacementData(package_id=p.id, x=x, y=y, z=z, packed_l=p.l, packed_w=p.w, packed_h=p.h, rotation_type=0)


def assert_partition(result, request):
    packed = [str(p.package_id) for p in result.placements]
    unplaced = [str(p.package_id) for p in result.unplaced]
    expected = {str(p.id) for p in request.packages}
    assert len(packed) == len(set(packed))
    assert len(unplaced) == len(set(unplaced))
    assert not set(packed) & set(unplaced)
    assert set(packed) | set(unplaced) == expected
    assert len(packed) + len(unplaced) == len(request.packages)
    assert result.metrics.packed_count == len(packed)
    assert {u.reason for u in result.unplaced} <= {
        "OVER_WEIGHT", "OUT_OF_SPACE", "STACKING_CONFLICT", "LIFO_BLOCK", "CONSTRAINT_VIOLATED"}


def assert_safe(result, request):
    assert_partition(result, request)
    if result.placements:
        metadata = {str(p.id): p for p in request.packages}
        assert validate_plan(result.placements, request.vehicle, metadata, time.monotonic() + 5) == []
        unload = UnloadFeasibilityValidator.validate(result.placements, metadata, request.vehicle)
        assert unload.passed, unload.detail
        assert [metadata[id].stop_index for id in unload.unload_sequence] == sorted(
            metadata[str(p.package_id)].stop_index for p in result.placements)


@pytest.mark.parametrize("heavy_stop", [1, 2, 3])
def test_one_stop_holds_most_mass_and_all_stops_unload_safely(heavy_stop):
    packages = [package(f"{s}-{i}", s, 80 if s == heavy_stop else 2) for s in (1, 2, 3) for i in range(3)]
    request = problem(packages)
    result = OptimizationClient().solve_in_process(request)
    assert len(result.placements) == 9
    assert_safe(result, request)


def test_synthetic_eighteen_packages_with_uneven_mass_is_safe():
    # Only the five masses are from the report. All dimensions, other masses, stops and axle settings are synthetic.
    packages = [package(f"heavy-{i}", 1, weight) for i, weight in enumerate([9, 8, 7, 6.5, 4])]
    packages += [package(f"light-{i}", 2 if i < 6 else 3, 1) for i in range(13)]
    request = problem(packages)
    result = OptimizationClient().solve_in_process(request)
    assert len(result.placements) == 18
    assert_safe(result, request)


def test_duplicate_package_or_stop_identity_is_rejected():
    with pytest.raises(ValueError, match="Duplicate package"):
        OptimizationClient().solve_in_process(problem([package("A"), package("A")]))
    request = problem([package("A")])
    request.stops.append(StopData(id="another", sequence=1))
    with pytest.raises(ValueError, match="unique"):
        OptimizationClient().solve_in_process(request)


@pytest.mark.parametrize("seed", range(4))
def test_random_small_loads_never_duplicate_lose_or_accept_unsafe_packages(seed):
    rng = random.Random(seed)
    request = problem([package(i, i % 3 + 1, rng.uniform(1, 20), l=rng.choice([30, 50, 70]),
                               w=rng.choice([25, 40]), h=30, fragile=(i == 0)) for i in range(8)])
    assert_safe(OptimizationClient().solve_in_process(request), request)


def test_budget_is_cooperative_bounded_and_partition_survives_timeout(monkeypatch):
    class Clock:
        tick = 0.0
        def __call__(self):
            self.tick += 0.01
            return self.tick
    request = problem([package(i, i % 3 + 1) for i in range(60)], time_limit_sec=1)
    monkeypatch.setattr("app.service.optimize.optimization_client.time.monotonic", Clock())
    started = time.perf_counter()
    result = OptimizationClient().solve_in_process(request)
    assert time.perf_counter() - started < 2
    assert_partition(result, request)
    assert any("TIME_LIMIT" in code for u in result.unplaced for code in u.violated_constraints)


def test_unload_validation_checks_absolute_deadline():
    p = package("A")
    result = UnloadFeasibilityValidator.validate([placement(p, 290)], {p.id: p}, vehicle(), deadline=time.monotonic() - 1)
    assert not result.passed
    assert result.violation_code == "UNLOAD_TIME_LIMIT_REACHED"


def test_overweight_reason_is_compatible_with_existing_postgresql_enum():
    request = problem([package("A", weight=6000)])
    result = OptimizationClient().solve_in_process(request)
    assert result.placements == []
    assert result.unplaced[0].reason == "OVER_WEIGHT"
    assert_safe(result, request)


def test_full_revalidation_rejects_fragile_support_and_forged_rotation():
    base = package("base", l=100, w=100, h=50, fragile=True)
    top = package("top")
    request = problem([base, top])
    metadata = {p.id: p for p in request.packages}
    stacked = [placement(base, 260, 70), placement(top, 280, 100, 50)]
    assert "FRAGILITY_VIOLATION" in validate_plan(stacked, request.vehicle, metadata, time.monotonic() + 2)
    forged = placement(base, 260, 70).model_copy(update={"rotation_type": 1})
    assert validate_plan([forged], request.vehicle, metadata, time.monotonic() + 2) == ["ORIENTATION_NOT_ALLOWED"]


def partial_eighteen_fixture():
    """Synthetic control case: 18 invalid initial placements, safe 17-package trial."""
    packages = [package(i, 1, 1, l=20, w=20, h=20) for i in range(17)]
    packages.append(package("heavy", 1, 500, l=20, w=20, h=20))
    request = problem(packages)
    safe = [placement(p, 240 + (i % 6) * 20, 90 + (i // 6) * 20) for i, p in enumerate(packages[:17])]
    initial = [p.model_copy(deep=True) for p in safe]
    initial[0].x, initial[0].y = 0, 0
    initial[1].x, initial[1].y = 600, 0
    initial.append(placement(packages[-1], 550, 180))
    return request, initial, safe


def test_timeout_during_trial_validation_keeps_previous_incumbent(monkeypatch):
    request = problem([package("A"), package("B")])
    search = LoadBalanceSearch(request, time.monotonic() + 5)
    assert search._consider([placement(request.packages[0], 290, 105)])
    real_validate = validate_plan
    monkeypatch.setattr("app.service.optimize.load_balance_search.validate_plan",
                        lambda *args, **kwargs: ["UNLOAD_TIME_LIMIT_REACHED"])
    assert not search._consider([placement(request.packages[1], 290, 105)])
    result = search.best_plan_copy()
    assert [p.package_id for p in result] == ["A"]
    assert real_validate(result, request.vehicle, search.packages, time.monotonic() + 5) == []


def test_validated_snapshot_cannot_be_changed_by_trial_or_response_mutation():
    request = problem([package("A")])
    search = LoadBalanceSearch(request, time.monotonic() + 5)
    initial = [placement(request.packages[0], 290, 105)]
    assert search._consider(initial)
    initial[0].x = 550
    assert search.validated_copy(initial) is None
    result = search.best_plan_copy()
    result[0].x = 500
    assert search.best_plan_copy()[0].x == 290


@pytest.mark.parametrize("violation", ["collision", "stacking", "orientation", "unload"])
def test_invalid_trials_never_replace_best_validated_plan(violation):
    height = 25 if violation == "unload" else 50
    v = vehicle(inner_h=height, door_w=240, door_h=height, rear_axle_limit_kg=1850)
    packages = [package("A", 1, l=100, w=240, h=25, max_stack_weight_kg=0),
                package("B", 2, l=100, w=240, h=25), package("heavy", 2, weight=1000)]
    request = problem(packages, vehicle=v)
    search = LoadBalanceSearch(request, time.monotonic() + 5)
    safe = [placement(packages[0], 260, 0)]
    assert search._consider(safe)
    if violation == "collision":
        trial = [*safe, placement(packages[1], 270, 0)]
    elif violation == "stacking":
        trial = [*safe, placement(packages[1], 260, 0, 25)]
    elif violation == "orientation":
        trial = [safe[0].model_copy(update={"rotation_type": 1})]
    else:
        trial = [placement(packages[0], 100, 0), placement(packages[1], 300, 0)]
    assert not search._consider(trial)
    expected = {"collision": "NON_OVERLAP_VIOLATION", "stacking": "STACKING_WEIGHT_EXCEEDED",
                "orientation": "ORIENTATION_NOT_ALLOWED",
                "unload": "LIFO_BLOCKED"}
    assert expected[violation] in search.last_violations
    assert search.best_plan_copy() == safe

