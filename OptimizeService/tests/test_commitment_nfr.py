"""Review 2 commitment (BM01 section 7) — NFR-01 solver latency and NFR-02 hard-constraint accuracy / 0 % seed variance.

Real entry point: OptimizationClient.solve_candidates (the job path: builder + EP/DBLF strategies + A/B/C selection),
BASIC tier (algorithm_name EP_DBLF). Instance: 36 boxes of 5 sizes, 3 stops, 620 x 240 x 250 cm truck, seed 42.
The solver is run twice on the same input; both runs are shared by the tests below (module fixture) to keep CPU low.

Not covered here: the PRO tier (EP_DBLF_GA → SA) spends its whole time budget by design (~15 s for 20 boxes with
time_limit_sec 20), so the 5,000 ms target is only measured for EP_DBLF. No 150-box / Bischoff & Ratcliff benchmark.
"""
import time

import pytest

from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData, VehicleData
from app.service.optimize.constraint_engine import ConstraintEngine as CE
from app.service.optimize.load_balance_search import validate_plan
from app.service.optimize.optimization_client import OptimizationClient

NFR01_LIMIT_MS = 5000
SIZES = [(60, 40, 40), (50, 50, 40), (80, 60, 50), (40, 30, 30), (100, 60, 60)]


def instance():
    vehicle = VehicleData(inner_l=620, inner_w=240, inner_h=250, door_w=240, door_h=250, max_payload_kg=5000,
                          max_cog_offset_ratio=0.15, front_axle_x=100, rear_axle_x=350, front_axle_limit_kg=4000,
                          rear_axle_limit_kg=6000, empty_front_axle_load_kg=1500, empty_rear_axle_load_kg=1800)
    packages = [PackageData(id=f"P{i:02d}", l=SIZES[i % 5][0], w=SIZES[i % 5][1], h=SIZES[i % 5][2],
                            weight=10 + (i * 7) % 30, stop_index=1 + i % 3, allowed_rotations=[0, 1],
                            max_stack_weight_kg=200)
                for i in range(36)]
    return ProblemRequest(vehicle=vehicle, packages=packages,
                          stops=[StopData(id=f"S{k}", sequence=k) for k in (1, 2, 3)],
                          seed=42, algorithm_name="EP_DBLF", time_limit_sec=30)


@pytest.fixture(scope="module")
def runs():
    problem = instance()
    client = OptimizationClient(token_provider=object())
    out = []
    for _ in range(2):
        start = time.perf_counter()
        result = client.solve_candidates(problem)
        out.append((result, (time.perf_counter() - start) * 1000))
    return problem, out


def signature(result):
    return [(c.label, c.objective,
             [(str(p.package_id), p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h, p.rotation_type, p.step_sequence)
              for p in c.result.placements],
             sorted((str(u.package_id), u.reason, tuple(u.violated_constraints)) for u in c.result.unplaced))
            for c in result.candidates]


def test_tc_nfr01_solver_finishes_a_36_box_instance_under_5000_ms(runs):
    """TC-NFR01: each EP_DBLF solve of the 36-box, 3-stop instance takes < 5,000 ms wall clock."""
    _, out = runs
    for result, elapsed_ms in out:
        assert elapsed_ms < NFR01_LIMIT_MS, elapsed_ms
        assert result.metrics.computation_ms < NFR01_LIMIT_MS


def test_tc_nfr02_same_input_and_seed_give_identical_plans(runs):
    """TC-NFR02: two runs with the same input and seed give identical A/B/C plans (0 % seed variance)."""
    _, ((first, _), (second, _)) = runs
    assert len(first.candidates) == 3
    assert signature(first) == signature(second)
    assert [str(p.package_id) for p in first.placements] == [str(p.package_id) for p in second.placements]


def test_tc_nfr02_every_placed_box_satisfies_the_hard_constraints(runs):
    """TC-NFR02: every box of every candidate passes bounds, overlap, payload, axle, stacking, support >= 70 % and
    orientation, checked one by one with ConstraintEngine and as a whole plan with validate_plan (+ CoG, LIFO)."""
    problem, ((result, _), _) = runs
    vehicle = problem.vehicle
    packages = {str(p.id): p for p in problem.packages}
    placed_total = 0
    for candidate in result.candidates:
        placements = candidate.result.placements
        assert placements, candidate.label
        placed_total += len(placements)
        for i, p in enumerate(placements):
            others = placements[:i] + placements[i + 1:]
            pkg = packages[str(p.package_id)]
            assert CE.check_boundary(p, vehicle).passed
            assert CE.check_non_overlap(p, others).passed
            assert CE.check_rotation_allowed(pkg, p).passed
            assert CE.check_support_area(p, others, required_ratio=0.70).passed
            assert CE.check_stacking(p, others, packages).passed
        assert CE.check_payload(placements[-1], placements[:-1], vehicle, packages).passed
        assert CE.check_axle_load(placements, vehicle, packages).passed
        assert validate_plan(placements, vehicle, packages, time.monotonic() + 30) == []
    assert placed_total > 0
