"""Phase 3A hard constraints: generation, cumulative load and search state isolation."""
import copy
import time
import numpy as np
import pytest
from app.config.settings import settings
from app.ml.lmai.problem import Problem, Package
from app.ml.lmai.state import LoadState
from app.ml.lmai.validate import placement_violations
from app.ml.lmai.heuristics import ep_dblf, ep_center
from app.ml.lmai import sa, u_lns
from app.ml.lmai.u_lns import clone_state
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.lmai_builder import _to_placements
from tests.test_packing_profile_stacking import package, placement, problem


def adapted(pkgs, v2=False):
    req = problem(pkgs)
    req.seed = 123456
    return req, Problem.from_request(req.model_dump(mode="json"), physics_v2=v2)


def place_at(st, index, z, x=150, y=50):
    pkg = st.problem.packages[index]
    cs = st.feasible_positions(pkg, 0, 0, st.veh.inner_l, np.array([[x, y, z]], dtype=float))
    assert len(cs) == 1
    st.place(index, cs[0])


@pytest.mark.parametrize("value", [None, False, True])
@pytest.mark.parametrize("cap", [None, 0, 70])
def test_adapter_roundtrip_preserves_values_and_seed(value, cap):
    req, lm = adapted([package("b", stackable=value, max_top_load_kg=cap)])
    assert lm.packages[0].stackable is value
    assert lm.packages[0].max_top_load_kg == cap
    again = Problem.from_request(lm.to_request())
    assert again.seed == req.seed
    assert again.packages[0].stackable is value
    assert again.packages[0].max_top_load_kg == cap


@pytest.mark.parametrize("rotation_allowed", [True, False])
@pytest.mark.parametrize("whitelist,expected", [([], []), ([1], [1]), ([0, 1], [0, 1])])
def test_rotation_whitelist_never_expands(rotation_allowed, whitelist, expected):
    _, lm = adapted([package("b", allowed_rotations=whitelist, rotation_allowed=rotation_allowed)])
    assert lm.packages[0].rotations() == (expected if rotation_allowed else [r for r in expected if r == 0])
    if not whitelist:
        assert not ep_dblf(lm).placements
        st = LoadState(lm)
        assert not st.feasible_positions(lm.packages[0], 0, 0, 600, np.array([[150.,50.,0.]]))


def test_missing_whitelist_matches_request_default():
    req, _ = adapted([package("b")])
    raw = req.model_dump(mode="json")
    del raw["packages"][0]["allowed_rotations"]
    assert Problem.from_request(raw).packages[0].rotations() == [0]
    assert Package("b",100,100,50,20).rotations() == [0]


@pytest.mark.parametrize("v2", [False, True])
@pytest.mark.parametrize("cap,allowed", [(None, True), (0, False), (69, False), (70, True)])
def test_cumulative_received_kg_excludes_own_weight(v2, cap, allowed):
    _, lm = adapted([package("b", weight=999, max_top_load_kg=cap), package("m", weight=30), package("t", weight=40)], v2)
    st = LoadState(lm)
    place_at(st, 0, 0)
    # A zero limit blocks the first supported package, not the bottom itself.
    cs = st.feasible_positions(lm.packages[1], 0, 0, 600, np.array([[150.,50.,50.]]))
    if cap == 0:
        assert not cs
        return
    assert cs
    st.place(1, cs[0])
    assert st.received[0] == pytest.approx(30)
    snapshot = st.received.copy()
    cs = st.feasible_positions(lm.packages[2], 0, 0, 600, np.array([[150.,50.,100.]]))
    assert bool(cs) is allowed
    np.testing.assert_array_equal(st.received, snapshot)  # rejected/probed candidates never mutate state
    if allowed:
        st.place(2, cs[0])
        assert list(st.received[:3]) == pytest.approx([70,40,0])


@pytest.mark.parametrize("v2", [False, True])
@pytest.mark.parametrize("weight", [0,20])
def test_nonstackable_blocks_contact_even_zero_mass_but_can_sit_on_others(v2, weight):
    _, lm = adapted([package("b"), package("m",stackable=False), package("t",weight=weight)], v2)
    st = LoadState(lm)
    place_at(st,0,0)
    place_at(st,1,50)
    assert not st.feasible_positions(lm.packages[2],0,0,600,np.array([[150.,50.,100.]]))


@pytest.mark.parametrize("clone", [copy.deepcopy, clone_state])
@pytest.mark.parametrize("v2", [False, True])
def test_search_clone_and_rebuild_preserve_constraints_without_aliasing(clone, v2):
    _,lm=adapted([package("b",max_top_load_kg=69),package("m",weight=30),package("t",weight=40)],v2)
    st=LoadState(lm);place_at(st,0,0)
    fork=clone(st)
    assert fork.problem.seed==lm.seed
    assert not np.shares_memory(fork.stackable,st.stackable)
    assert not np.shares_memory(fork.max_top_load,st.max_top_load)
    place_at(fork,1,50)
    assert st.n==1 and st.received[0]==0 and st.contact_top[0]==0
    assert fork.received[0]==30
    assert not fork.feasible_positions(lm.packages[2],0,0,600,np.array([[150.,50.,100.]]))
    rebuilt=LoadState.from_placements(lm,fork.placements())
    np.testing.assert_array_equal(rebuilt.received,fork.received)
    assert not rebuilt.feasible_positions(lm.packages[2],0,0,600,np.array([[150.,50.,100.]]))
    # Discarding a neighbour restores the untouched original; a later neighbour sees the original budget.
    other=clone(st);place_at(other,2,50)
    assert other.received[0]==40 and st.received[0]==0


@pytest.mark.parametrize("v2", [False, True])
@pytest.mark.parametrize("restriction,code", [({"stackable":False},"PACKAGE_NOT_STACKABLE"),({"max_top_load_kg":0},"PACKAGE_TOP_LOAD_EXCEEDED")])
def test_lmai_postcheck_rejects_forced_invalid_stack(v2,restriction,code):
    _,lm=adapted([package("b",**restriction),package("t")],v2)
    from app.ml.lmai.problem import Placement
    pls=[Placement("b",150,50,0,100,100,50),Placement("t",150,50,50,100,100,50)]
    assert "PLAN:"+code in placement_violations(lm,pls)
    from app.ml.lmai.validate import final_checks
    verdict = final_checks(lm, pls)
    assert not verdict.valid and code in verdict.reasons()


@pytest.mark.parametrize("v2", [False,True])
@pytest.mark.parametrize("restriction", [{"stackable":False},{"max_top_load_kg":0},{"max_top_load_kg":25}])
@pytest.mark.parametrize("algorithm", ["ep","center","h4","sa","ultimate","ultimate_lns","lumo_env","fallback_ep"])
def test_generation_parity(monkeypatch,v2,restriction,algorithm):
    monkeypatch.setattr(settings,"PHYSICS_RULES_V2",v2)
    req,lm=adapted([package("b",l=100,w=100,h=100,weight=30,**restriction),package("t",l=100,w=100,h=100,weight=30,**restriction)],v2)
    req.vehicle.inner_l=req.vehicle.inner_w=100
    req.vehicle.inner_h=200;req.vehicle.door_w=100;req.vehicle.door_h=200
    lm=Problem.from_request(req.model_dump(mode="json"),physics_v2=v2)
    if algorithm=="fallback_ep":
        r=OptimizationClient().solve_in_process(req,use_lumo_scorer=False)
        assert len(r.placements)==1
        return
    if algorithm=="ep": r=ep_dblf(lm)
    elif algorithm=="center":r=ep_center(lm)
    elif algorithm=="h4":r=sa.decode(lm,sa.default_starts()[0][0],None)
    elif algorithm=="sa":r,_,_=sa.anneal(lm,None,time.monotonic()+5,seed=123456001,max_evals=8)
    elif algorithm=="ultimate":
        from app.ml.lmai.lumo_ultimate import LumoUltimate
        from app.ml.lmai.u_search import default_starts
        pool=list(default_starts())
        model=LumoUltimate(pool,range(len(pool)))
        r,_=model.search(lm,None,time.monotonic()+5,seed=123456001,max_evals=8)
    elif algorithm=="ultimate_lns":r,_,_=u_lns.anneal(lm,None,time.monotonic()+5,seed=123456001,max_evals=8)
    else:
        # Synthetic policy selects a real PackingEnv candidate; no checkpoint or model loaded.
        from app.ml.lmai.env import PackingEnv,EnvConfig
        env=PackingEnv(EnvConfig())
        env.reset(lm)
        while not env.done: env.step(0)
        r=env.result("synthetic-policy")
    assert len(r.placements)==1
    assert r.verdict.valid
    assert not placement_violations(lm,r.placements)
    validated,reason=OptimizationClient().evaluate_fixed_layout(req,_to_placements(r),"PHASE3A")
    assert validated is not None,reason

@pytest.mark.parametrize("v2",[False,True])
@pytest.mark.parametrize("overrides",[{},{"stackable":True},{"max_top_load_kg":30}])
def test_valid_stacking_and_exact_kg_boundary_remain_allowed(v2,overrides):
    _,lm=adapted([package("b",**overrides),package("t",weight=30)],v2)
    st=LoadState(lm);place_at(st,0,0);place_at(st,1,50)
    assert st.received[0]==30
    assert not placement_violations(lm,st.placements())

@pytest.mark.parametrize("v2",[False,True])
def test_true_does_not_override_legacy_capacity_or_pressure(v2):
    _,lm=adapted([package("b",stackable=True,max_stack_weight_kg=0,top_load_capacity_kg_m2=0),package("t")],v2)
    st=LoadState(lm);place_at(st,0,0)
    assert not st.feasible_positions(lm.packages[1],0,0,600,np.array([[150.,50.,50.]]))


@pytest.mark.parametrize("v2", [False, True])
@pytest.mark.parametrize("cap,allowed", [(69, False), (70, True)])
def test_contact_area_splits_load_between_supporters(v2, cap, allowed):
    _, lm = adapted([package("left", l=70, max_top_load_kg=cap),
                     package("right", l=30, max_top_load_kg=30), package("top", weight=100)], v2)
    st = LoadState(lm)
    place_at(st, 0, 0)
    place_at(st, 1, 0, x=220)
    cs = st.feasible_positions(lm.packages[2], 0, 0, 600, np.array([[150., 50., 50.]]))
    assert bool(cs) is allowed
    if allowed:
        st.place(2, cs[0])
        assert list(st.received[:2]) == pytest.approx([70, 30])
        assert not placement_violations(lm, st.placements())


@pytest.mark.parametrize("v2", [False, True])
@pytest.mark.parametrize("cap,allowed", [(49, False), (50, True)])
def test_load_bearing_obstacle_takes_its_share(v2, cap, allowed):
    from app.ml.lmai.problem import Obstacle
    _, lm = adapted([package("base", l=50, max_top_load_kg=cap), package("top", weight=100)], v2)
    lm.vehicle.obstacles = [Obstacle(200, 50, 0, 50, 100, 50, True)]
    st = LoadState(lm)
    place_at(st, 0, 0)
    cs = st.feasible_positions(lm.packages[1], 0, 0, 600, np.array([[150., 50., 50.]]))
    assert bool(cs) is allowed
    if allowed:
        st.place(1, cs[0])
        assert st.received[0] == pytest.approx(50)
        assert not placement_violations(lm, st.placements())


@pytest.mark.parametrize("v2", [False, True])
@pytest.mark.parametrize("cap,allowed", [(99, False), (100, True)])
def test_reconvergent_load_paths_accumulate_on_common_ancestor(v2, cap, allowed):
    _, lm = adapted([package("base", l=200, max_top_load_kg=cap),
                     package("left", weight=30), package("right", weight=30),
                     package("top", l=200, weight=40)], v2)
    st = LoadState(lm)
    place_at(st, 0, 0)
    place_at(st, 1, 50)
    place_at(st, 2, 50, x=250)
    assert st.received[0] == pytest.approx(60)
    cs = st.feasible_positions(lm.packages[3], 0, 0, 600, np.array([[150., 50., 100.]]))
    assert bool(cs) is allowed
    if allowed:
        st.place(3, cs[0])
        assert list(st.received[:3]) == pytest.approx([100, 20, 20])
        assert not placement_violations(lm, st.placements())


@pytest.mark.parametrize("v2", [False, True])
def test_zero_cap_allows_zero_received_mass_without_nonstackable(v2):
    _, lm = adapted([package("base", max_top_load_kg=0), package("top", weight=0)], v2)
    st = LoadState(lm)
    place_at(st, 0, 0)
    place_at(st, 1, 50)
    assert st.received[0] == 0
    assert not placement_violations(lm, st.placements())


@pytest.mark.parametrize("algorithm", ["sa", "ultimate"])
def test_seeded_search_repeats_same_layout_with_same_evaluation_budget(algorithm):
    _, lm = adapted([package("base", max_top_load_kg=30), package("top", weight=30)])
    def run():
        if algorithm == "sa":
            result, _, stats = sa.anneal(lm, None, time.monotonic()+5, seed=123456001, max_evals=12)
        else:
            from app.ml.lmai.lumo_ultimate import LumoUltimate
            from app.ml.lmai.u_search import default_starts
            pool = list(default_starts())
            result, stats = LumoUltimate(pool, range(len(pool))).search(
                lm, None, time.monotonic()+5, seed=123456001, max_evals=12)
        return result.placements, stats.evaluations
    first, second = run(), run()
    assert first == second
    assert first[1] == 12
    assert lm.seed == 123456
