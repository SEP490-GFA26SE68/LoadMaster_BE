"""lmai hiểu vật cản cố định trong thùng (hốc bánh, dàn lạnh) đúng như ConstraintEngine / UnloadFeasibilityValidator:
kiện không chồng lên vật cản, không tựa lên vật cản không chịu tải, vật cản chịu tải là mặt đỡ (gánh hết tải đè lên), và
vật cản chặn đường dỡ. Trước 02/12/2026 `Problem.from_request` từ chối mọi bài có vật cản nên bộ dựng lmai (M9) và SA
lmai (M10) không chạy cho xe có hốc bánh — job gói nào cũng lùi về bộ dựng EP cũ."""
import random
import time

import pytest

pytest.importorskip("numpy")

from app.config.settings import settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm
from app.dto.optimization.engine.problem_request import ObstacleData
from app.service.optimize import lmai_builder as LB
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_lmai_builder import _spy_old_builder
from tests.test_load_balance_search import assert_safe, package, problem, vehicle


def wheel_arches(load_bearing=True):
    """Hai hốc bánh như xe tải 6 m của dữ liệu demo, trên thùng 620 × 240 cm (cửa 210 cm: khung cửa Y 15 → 225)."""
    return [ObstacleData(id=1, name="Hốc bánh trái", type="WHEEL_ARCH", x=380, y=0, z=0, length=110, width=25,
                         height=32, load_bearing=load_bearing),
            ObstacleData(id=2, name="Hốc bánh phải", type="WHEEL_ARCH", x=380, y=215, z=0, length=110, width=25,
                         height=32, load_bearing=load_bearing)]


def _obstacle_problem(seed, load_bearing=True, n=None):
    rng = random.Random(seed)
    n = n or rng.randint(14, 40)
    stops = rng.randint(1, 3)
    pkgs = [package(f"P{i}", stop=rng.randint(1, stops), weight=rng.uniform(5, 45),
                    l=rng.uniform(25, 80), w=rng.uniform(20, 60), h=rng.uniform(15, 60),
                    rotation_allowed=True, allowed_rotations=[0, 1], max_stack_weight_kg=rng.choice([60, 150, 400]))
            for i in range(n)]
    return problem(pkgs, vehicle=vehicle(obstacles=wheel_arches(load_bearing)), time_limit_sec=30)


def _lm(request):
    from app.ml.lmai.problem import Problem
    return Problem.from_request(request.model_dump(mode="json"))


# ------------------------------------------------------------------ bài toán lmai

def test_problem_keeps_obstacles_and_round_trips():
    request = _obstacle_problem(1, load_bearing=False)
    lm = _lm(request)
    assert [(o.x, o.y, o.z, o.l, o.w, o.h, o.load_bearing) for o in lm.vehicle.obstacles] == [
        (380.0, 0.0, 0.0, 110.0, 25.0, 32.0, False), (380.0, 215.0, 0.0, 110.0, 25.0, 32.0, False)]
    back = lm.to_request()["vehicle"]["obstacles"]
    assert [(o["x"], o["y"], o["length"], o["width"], o["height"], o["load_bearing"]) for o in back] == [
        (380.0, 0.0, 110.0, 25.0, 32.0, False), (380.0, 215.0, 110.0, 25.0, 32.0, False)]


# ------------------------------------------------------------------ trạng thái thùng (bộ dựng)

def _state(load_bearing):
    from app.ml.lmai.state import LoadState
    small = package("S", l=40, w=10, h=20, weight=5, max_stack_weight_kg=100)
    request = problem([small], vehicle=vehicle(obstacles=wheel_arches(load_bearing)))
    lm = _lm(request)
    return LoadState(lm), lm.packages[0]


def _feasible(st, pkg, x, y, z):
    import numpy as np
    return st.feasible_positions(pkg, 0, 0.0, st.veh.inner_l, np.array([[x, y, z]], dtype=np.float64))


def test_state_rejects_points_inside_an_obstacle():
    st, pkg = _state(True)
    assert _feasible(st, pkg, 400, 15, 0) == []          # hộp nằm trong hốc bánh trái
    assert _feasible(st, pkg, 360, 15, 0) == []          # thò 20 cm vào hốc bánh
    # chạm mặt hốc bánh: được — như backend, chạm không phải chồng. Kiện sau hốc bánh dỡ được vì nâng qua nóc hốc bánh
    assert len(_feasible(st, pkg, 340, 15, 0)) == 1
    assert len(_feasible(st, pkg, 400, 25, 0)) == 1
    assert len(_feasible(st, pkg, 490, 15, 0)) == 1


def test_obstacle_blocks_exit_when_package_cannot_be_lifted_over_it():
    """Kiện cao 190 cm, cửa cao 210 cm: nâng tối đa 20 cm, không qua hốc bánh cao 32 cm → không đặt sau hốc bánh."""
    from app.ml.lmai.state import LoadState
    tall = package("T", l=40, w=10, h=190, weight=5, max_stack_weight_kg=100)
    lm = _lm(problem([tall], vehicle=vehicle(obstacles=wheel_arches(True))))
    st = LoadState(lm)
    pkg = lm.packages[0]
    assert _feasible(st, pkg, 340, 15, 0) == []
    assert len(_feasible(st, pkg, 340, 25, 0)) == 1      # lệch khỏi dải Y của hốc bánh: đường ra thông
    assert len(_feasible(st, pkg, 490, 15, 0)) == 1      # phía cửa của hốc bánh


def test_load_bearing_obstacle_supports_a_package():
    st, pkg = _state(True)
    (c,) = _feasible(st, pkg, 380, 15, 32)               # nằm gọn trên nóc hốc bánh chịu tải
    assert c.z == 32 and c.supporters == []              # vật cản gánh tải, không phải kiện nào


def test_non_bearing_obstacle_supports_nothing():
    st, pkg = _state(False)
    assert _feasible(st, pkg, 380, 15, 32) == []


def test_extreme_points_start_around_obstacles():
    st, _ = _state(True)
    assert (490.0, 0.0, 0.0) in st.eps and (380.0, 25.0, 0.0) in st.eps and (380.0, 0.0, 32.0) in st.eps


# ------------------------------------------------------------------ bộ kiểm lmai

def test_validator_reports_obstacle_overlap_and_non_bearing_rest():
    from app.ml.lmai.problem import Placement
    from app.ml.lmai.validate import placement_violations
    lm = _lm(_obstacle_problem(2, load_bearing=False, n=2))
    a, b = lm.packages
    inside = Placement(a.id, 385, 15, 0, *a.dims(0), 0, 1, str(a.stop_index))
    on_top = Placement(b.id, 380, 15, 32, *b.dims(0), 0, 2, str(b.stop_index))
    out = placement_violations(lm, [inside, on_top])
    assert f"{a.id}:OBSTACLE_OVERLAP" in out
    assert f"{b.id}:NON_BEARING_SUPPORT" in out


def test_unload_path_is_blocked_by_an_obstacle():
    """Kiện thấp kẹt sau một vật cản cao gần trần, đường ra phải đi qua vật cản: không dỡ được (như backend)."""
    from app.ml.lmai.problem import Placement
    from app.ml.lmai.validate import unload_check
    wall = ObstacleData(id=9, name="Vách ngăn", type="RESERVED_ZONE", x=400, y=0, z=0, length=20, width=240,
                        height=250, load_bearing=False)
    box = package("B", l=40, w=30, h=25)
    lm = _lm(problem([box], vehicle=vehicle(obstacles=[wall])))
    p = Placement("B", 100, 100, 0, 40, 30, 25, 0, 1, "1")
    assert unload_check(lm, [p]) is not None


# ------------------------------------------------------------------ bộ dựng trong service

@pytest.mark.parametrize("seed", range(6))
@pytest.mark.parametrize("load_bearing", [True, False])
@pytest.mark.parametrize("v2", [False, True])
def test_lmai_builds_obstacle_problems_that_pass_service_rules(monkeypatch, seed, load_bearing, v2):
    """Bài có vật cản không còn bị bỏ qua; cách xếp lmai cho là hợp lệ thì luật của service cũng nhận."""
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", v2)
    request = _obstacle_problem(200 + seed, load_bearing)
    out = LB.build_layouts(request, OptimizationClient(), time.monotonic() + 120)
    assert out.skipped is None
    bad = {k: v for k, v in out.rejected.items() if not v.startswith(("LMAI_INVALID", "TIME_LIMIT"))}
    assert bad == {}
    assert out.layouts
    for layout in out.layouts:
        assert_safe(layout, request)


def test_obstacle_job_no_longer_falls_back_to_old_builder(monkeypatch):
    monkeypatch.setattr(settings, "OPTIMIZATION_LMAI_BUILDER_ENABLED", True)
    calls = _spy_old_builder(monkeypatch)
    request = _obstacle_problem(7).model_copy(update={"algorithm_name": "BASIC"})
    result = OptimizationClient().solve_candidates(request)
    assert calls == []
    assert result.placements and result.algorithms_tried == [PlanAlgorithm.EP_DBLF.value]
    for cand in result.candidates:
        assert_safe(cand.result, request)
