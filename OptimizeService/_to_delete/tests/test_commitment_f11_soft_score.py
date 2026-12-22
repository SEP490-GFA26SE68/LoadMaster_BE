"""Review 2 commitment (BM04, WF-04) — F-11: weighted soft constraints and plan score.

Real code: app/service/optimize/plan_score.py with weights from app/config/plan_profiles.json.
The code's formula (spec section 6) is

    J = 100 · ( w_vol·U_vol + w_n·U_n − Σₖ wₖ·Vₖ )

i.e. "utilization minus weighted violations" as committed, plus a packed-count term w_n·U_n.
S1 = rehandling_count / N is the LIFO rehandling penalty (boxes whose X centre lies in another stop's zone).

Hand example used below (vehicle 400 x 200 x 200 cm = 16·10⁶ cm³, no axle data → S3 not computed = 0):
  two boxes 100 x 100 x 100 cm, 50 kg each, both at y = 50 (centre y = 100 = W/2 → S2 = 0), z = 0 (z̄ = 50 → S4 = 0.25).
  U_vol = 2·10⁶ / 16·10⁶ = 0.125, U_n = 2/2 = 1.
  Default weights: w_vol 1.0, w_n 0.5, S1 0.5, S4 0.05.
"""
import pytest

from app.dto.optimization.engine.engine_response import PlacementData
from app.dto.optimization.engine.problem_request import (
    PackageData, PlanProfileRequest, ProblemRequest, StopData, VehicleData,
)
from app.service.optimize import plan_score as PS


def vehicle():
    return VehicleData(inner_l=400, inner_w=200, inner_h=200, door_w=200, door_h=200, max_payload_kg=3000,
                       max_cog_offset_ratio=0.15)


def pkg(id, stop):
    return PackageData(id=id, l=100, w=100, h=100, weight=50, stop_index=stop, rotation_allowed=False,
                       allowed_rotations=[0])


def at(p, x):
    return PlacementData(package_id=p.id, x=x, y=50, z=0, packed_l=100, packed_w=100, packed_h=100,
                         rotation_type=0, step_sequence=1)


def two_stop_problem(profile=None):
    """A → stop 1 (first delivery, must sit near the door); B → stop 2 (last delivery, deepest)."""
    a, b = pkg("A", 1), pkg("B", 2)
    problem = ProblemRequest(vehicle=vehicle(), packages=[a, b],
                             stops=[StopData(id="S1", sequence=1), StopData(id="S2", sequence=2)],
                             plan_profile=profile)
    return problem, a, b


def test_tc_f11_01_score_is_utilization_minus_weighted_violations():
    """TC-F11-01: single stop, two adjacent boxes.

    S1 = 0 (one stop), S2 = 0, S3 = 0 (not computed), S4 = 50/200 = 0.25, S5 = 0 (one cluster), S6 = 0.
    J = 100·(1.0·0.125 + 0.5·1 − 0.05·0.25) = 100·(0.625 − 0.0125) = 61.25
    """
    a, b = pkg("A", 1), pkg("B", 1)
    problem = ProblemRequest(vehicle=vehicle(), packages=[a, b], stops=[StopData(id="S1", sequence=1)])
    s = PS.score(problem, [at(a, 0), at(b, 100)], PS.profiles()["default"])
    assert s.u_vol == pytest.approx(0.125)
    assert s.u_n == pytest.approx(1.0)
    assert s.values == pytest.approx({"S1": 0, "S2": 0, "S3": 0, "S4": 0.25, "S5": 0, "S6": 0, "S7": 0, "S8": 0})
    assert s.computed["S3"] is False
    assert s.j == pytest.approx(61.25)
    assert s.contribution("S4") == pytest.approx(-1.25)


def test_tc_f11_02_lifo_rehandling_is_counted_and_penalised():
    """TC-F11-02: same boxes, two stops. Zones by volume share: stop 2 → X [0; 195], stop 1 → X [205; 400].

    Good layout: B (stop 2) at x 0 (centre 50), A (stop 1) at x 300 (centre 350) → R = 0, J = 61.25.
    Swapped layout: A deep, B at the door → both centres in the other stop's zone → R = 2, S1 = 2/2 = 1.
    J = 100·(0.625 − 0.5·1 − 0.05·0.25) = 11.25 (the 50-point drop is exactly 100·w_S1·S1).
    """
    problem, a, b = two_stop_problem()
    good = [at(b, 0), at(a, 300)]
    swapped = [at(a, 0), at(b, 300)]
    assert PS.rehandling_count(problem, good) == 0
    assert PS.rehandling_count(problem, swapped) == 2
    default = PS.profiles()["default"]
    j_good = PS.score(problem, good, default).j
    j_swapped = PS.score(problem, swapped, default)
    assert j_good == pytest.approx(61.25)
    assert j_swapped.values["S1"] == pytest.approx(1.0)
    assert j_swapped.j == pytest.approx(11.25)
    assert PS.selection_key(problem, good, default) > PS.selection_key(problem, swapped, default)


def test_tc_f11_02_lifo_rehandling_has_the_heaviest_weight_in_every_profile():
    """TC-F11-02: the committed "heaviest LIFO rehandling penalty": w_S1 >= every other soft weight in each profile."""
    for code, profile in PS.profiles().items():
        w = dict(zip(PS.COMPONENTS, profile.weights))
        assert w["S1"] > 0, code
        assert all(w["S1"] >= v for v in w.values()), (code, w)


def test_tc_f11_03_weights_are_configurable_per_run():
    """TC-F11-03: a run can override weights (PlanProfileRequest). With w_S4 = 2.0 on the swapped layout (S1 is 0
    since stop zones were removed — Review 3, 16/12/2026):

    J = 100·(0.625 − 2.0·0.25) = 12.5. Unknown component codes are refused.
    """
    problem, a, b = two_stop_problem(PlanProfileRequest(code="default", weights={"S4": 2.0}))
    profile = PS.resolve_profile(problem.plan_profile)
    assert dict(zip(PS.COMPONENTS, profile.weights))["S4"] == 2.0
    assert PS.score(problem, [at(a, 0), at(b, 300)]).j == pytest.approx(12.5)
    with pytest.raises(ValueError):
        PS.resolve_profile(PlanProfileRequest(code="default", weights={"S9": 1.0}))


def test_tc_f11_03_empty_plan_has_no_score_and_ranks_last():
    """TC-F11-03: a plan that places nothing (hard-constraint failure) gets J = 0 and the lowest selection rank."""
    problem, a, b = two_stop_problem()
    assert PS.score(problem, []).j == 0.0
    assert PS.selection_scalar(problem, []) == PS.NO_SCORE
    assert PS.selection_key(problem, []) < PS.selection_key(problem, [at(a, 0), at(b, 300)])
