"""Review 2 commitment (BM04, WF-04) — F-12 (solver side): every unplaced box carries an exact physical reason.

Runs the real in-process solver OptimizationClient.solve_in_process (EP + DBLF, no network, no database).
The solver writes UnplacedData(reason, violated_constraints):
  payload    reason OVER_WEIGHT,          violated_constraints [WEIGHT_LIMIT_EXCEEDED]
  any other  reason CONSTRAINT_VIOLATED,  violated_constraints [the ConstraintEngine code], e.g.
             AXLE_LOAD_EXCEEDED, INSUFFICIENT_SUPPORT_AREA, STACK_PRESSURE_EXCEEDED (kg/m², PHYSICS_RULES_V2),
             STACKING_WEIGHT_EXCEEDED (legacy kg rule), ORIENTATION_NOT_ALLOWED.
BM04 names (OVER_WEIGHT, AXLE_OVERLOAD/AXLE_LIMIT, TOP_LOAD_KG_M2, SUPPORT_LT_70) are mapped to these codes in
docs/report5/commitment/optimize-service.md; only OVER_WEIGHT is literally the same.
"""
import pytest

from app.config.settings import settings
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, VehicleData
from app.service.optimize.optimization_client import OptimizationClient


def solve(vehicle, packages):
    problem = ProblemRequest(vehicle=vehicle, packages=packages, time_limit_sec=10)
    result = OptimizationClient(token_provider=object()).solve_in_process(problem)
    placed = [str(p.package_id) for p in result.placements]
    unplaced = {str(u.package_id): u for u in result.unplaced}
    # Every input box is either placed or unplaced, never both, never lost.
    assert sorted(placed + list(unplaced)) == sorted(str(p.id) for p in packages)
    return placed, unplaced


def column_vehicle(**kw):
    """Footprint 100 x 100 cm: a second 100 x 100 box can only go on top of the first."""
    data = dict(inner_l=100, inner_w=100, inner_h=200, door_w=100, door_h=200, max_payload_kg=1000,
                max_cog_offset_ratio=0.5, front_axle_x=0, rear_axle_x=100, front_axle_limit_kg=5000,
                rear_axle_limit_kg=5000, empty_front_axle_load_kg=0, empty_rear_axle_load_kg=0)
    data.update(kw)
    return VehicleData(**data)


def test_tc_f12_01_box_over_remaining_payload_is_unplaced_as_over_weight():
    """TC-F12-01: payload 100 kg, two boxes of 60 kg: the first fits, the second would make 120 kg."""
    v = column_vehicle(inner_l=400, inner_w=200, door_w=200, max_payload_kg=100, rear_axle_x=400)
    placed, unplaced = solve(v, [PackageData(id="A", l=50, w=50, h=50, weight=60),
                                 PackageData(id="B", l=50, w=50, h=50, weight=60)])
    assert placed == ["A"]
    assert unplaced["B"].reason == "OVER_WEIGHT"
    assert unplaced["B"].violated_constraints == ["WEIGHT_LIMIT_EXCEEDED"]


def test_tc_f12_02_box_that_overloads_an_axle_is_unplaced_with_axle_code():
    """TC-F12-02: empty axles 1,000 / 1,000 kg, limits 1,010 / 1,010 kg: a 500 kg box overloads one axle anywhere
    (front + rear cargo share = 500 kg but at most 10 + 10 kg is left), although payload 5,000 kg is fine."""
    v = VehicleData(inner_l=400, inner_w=200, inner_h=200, door_w=200, door_h=200, max_payload_kg=5000,
                    max_cog_offset_ratio=0.5, front_axle_x=50, rear_axle_x=300, front_axle_limit_kg=1010,
                    rear_axle_limit_kg=1010, empty_front_axle_load_kg=1000, empty_rear_axle_load_kg=1000)
    placed, unplaced = solve(v, [PackageData(id="A", l=100, w=100, h=100, weight=500)])
    assert placed == []
    assert unplaced["A"].reason == "CONSTRAINT_VIOLATED"
    assert unplaced["A"].violated_constraints == ["AXLE_LOAD_EXCEEDED"]


@pytest.mark.parametrize("support_w,expect_placed", [(69, False), (70, True)])
def test_tc_f12_03_box_with_support_below_70_percent_is_unplaced(support_w, expect_placed):
    """TC-F12-03: column 100 x 100 x 160 cm. A (100 x W x 100, bigger volume, packed first) takes the floor;
    B (100 x 100 x 50) can only rest on A: W = 69 → 69 % support → unplaced; W = 70 → 70 % → placed."""
    v = column_vehicle(inner_h=160, door_h=160)
    placed, unplaced = solve(v, [PackageData(id="A", l=100, w=support_w, h=100, weight=20, max_stack_weight_kg=500),
                                 PackageData(id="B", l=100, w=100, h=50, weight=10)])
    if expect_placed:
        assert sorted(placed) == ["A", "B"] and not unplaced
    else:
        assert placed == ["A"]
        assert unplaced["B"].reason == "CONSTRAINT_VIOLATED"
        assert unplaced["B"].violated_constraints == ["INSUFFICIENT_SUPPORT_AREA"]


def test_tc_f12_04_box_exceeding_top_load_kg_per_m2_is_unplaced(monkeypatch):
    """TC-F12-04 (PHYSICS_RULES_V2 on): both boxes 100 x 100 cm (1 m²) with σ = 10 kg/m²; stacking 20 kg on the
    other gives 20 kg/m² > 10 → the second box is unplaced with STACK_PRESSURE_EXCEEDED."""
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", True)
    placed, unplaced = solve(column_vehicle(), [
        PackageData(id="A", l=100, w=100, h=50, weight=20, top_load_capacity_kg_m2=10),
        PackageData(id="B", l=100, w=100, h=50, weight=20, top_load_capacity_kg_m2=10)])
    assert placed == ["A"]
    assert unplaced["B"].reason == "CONSTRAINT_VIOLATED"
    assert unplaced["B"].violated_constraints == ["STACK_PRESSURE_EXCEEDED"]


def test_tc_f12_04_default_rules_report_legacy_stacking_code():
    """TC-F12-04 (default config, PHYSICS_RULES_V2 off): a box with no declared stack capacity cannot carry the
    second box; the reason code is the legacy kg rule STACKING_WEIGHT_EXCEEDED, not a kg/m² code."""
    placed, unplaced = solve(column_vehicle(), [PackageData(id="A", l=100, w=100, h=50, weight=20),
                                                PackageData(id="B", l=100, w=100, h=50, weight=20)])
    assert placed == ["A"]
    assert unplaced["B"].violated_constraints == ["STACKING_WEIGHT_EXCEEDED"]


def test_tc_f12_05_box_larger_than_cargo_space_is_unplaced_with_orientation_code():
    """TC-F12-05: a 700 cm box in a 620 cm vehicle (only rotation 0 allowed) fits no orientation.
    The code reports ORIENTATION_NOT_ALLOWED (enum DOES_NOT_FIT_DIMENSIONS exists but is not used: see gaps)."""
    v = VehicleData(inner_l=620, inner_w=240, inner_h=250, door_w=240, door_h=250, max_payload_kg=5000,
                    max_cog_offset_ratio=0.5, front_axle_x=100, rear_axle_x=350, front_axle_limit_kg=4000,
                    rear_axle_limit_kg=6000, empty_front_axle_load_kg=1500, empty_rear_axle_load_kg=1800)
    placed, unplaced = solve(v, [PackageData(id="A", l=700, w=50, h=50, weight=60, allowed_rotations=[0])])
    assert placed == []
    assert unplaced["A"].reason == "CONSTRAINT_VIOLATED"
    assert unplaced["A"].violated_constraints == ["ORIENTATION_NOT_ALLOWED"]
