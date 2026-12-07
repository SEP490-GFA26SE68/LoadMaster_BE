"""Max layers: longest package support path, synthetic DB/HTTP and local search only."""
import copy
import json
import time
from unittest.mock import AsyncMock, Mock
import httpx
import numpy as np
import pytest
from pydantic import ValidationError
from app.config.settings import settings
from app.dto.optimization.engine.problem_request import PackageData, ObstacleData
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse, CandidatePlanData
from app.ml.lmai.problem import Problem, Package, Placement
from app.ml.lmai.state import LoadState
from app.ml.lmai.validate import final_checks, placement_violations
from app.ml.lmai.u_lns import clone_state
from app.service.optimize.constraint_engine import ConstraintEngine as CE
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.load_balance_search import validate_plan
from tests.test_packing_profile_stacking import package, problem
from tests.test_packing_profile_orientation import synthetic_five


def data(cap=None, **kwargs):
    return package(**kwargs, max_layers=cap)


def layout(key, x=150, y=50, z=0, l=100, w=100, h=20):
    from app.dto.optimization.engine.engine_response import PlacementData
    return PlacementData(package_id=key,x=x,y=y,z=z,packed_l=l,packed_w=w,packed_h=h)


def request(pkgs, v2=False):
    req=problem(pkgs);req.seed=4242
    return req,Problem.from_request(req.model_dump(mode='json'),physics_v2=v2)


def lm_places(pls):
    return [Placement(str(p.package_id),p.x,p.y,p.z,p.packed_l,p.packed_w,p.packed_h,p.rotation_type) for p in pls]


def place_at(st,index,x=150,y=50,z=0):
    cs=st.feasible_positions(st.problem.packages[index],0,0,st.veh.inner_l,np.array([[x,y,z]],dtype=float))
    assert len(cs)==1
    st.place(index,cs[0])


@pytest.fixture(params=[False,True],ids=['V1','V2'])
def mode(request,monkeypatch):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',request.param)
    return request.param


@pytest.mark.parametrize('bad',[0,-1,1.5,2.0,True,False,'2'])
def test_strict_input_rejects_invalid_layers(bad):
    raw=package('p').model_dump();raw['max_layers']=bad
    with pytest.raises(ValidationError):PackageData.model_validate(raw)
    with pytest.raises(ValueError):Package('p',100,100,20,20,max_layers=bad)


@pytest.mark.parametrize('cap',[None,1,2,2147483647,2**64])
def test_request_adapter_roundtrip_and_seed(cap):
    req,lm=request([data(cap,key='p')])
    assert req.packages[0].max_layers==cap
    assert lm.packages[0].max_layers==cap
    again=Problem.from_request(lm.to_request())
    assert again.packages[0].max_layers==cap and again.seed==4242


def test_missing_is_none():
    raw=package('p').model_dump();raw.pop('max_layers',None)
    parsed=PackageData.model_validate(raw)
    assert parsed.max_layers is None
    req=problem([parsed]);lm=Problem.from_request(req.model_dump(mode='json'))
    assert lm.packages[0].max_layers is None


def test_orm_runner_roundtrip(synthetic_five):
    from app.entity.trip_model import CargoPackagePackingProfile
    runner,db=synthetic_five
    assert 'max_layers' in CargoPackagePackingProfile.__table__.columns
    before=runner.build_problem_request('synthetic',db)
    profile=db.query(CargoPackagePackingProfile).filter_by(package_id=1).one()
    profile.max_layers=2;db.commit()
    after=runner.build_problem_request('synthetic',db)
    assert after.packages[0].max_layers==2
    assert Problem.from_request(after.model_dump(mode='json')).packages[0].max_layers==2
    assert all(p.max_layers is None for p in after.packages[1:])
    b=before.packages[0].model_dump();a=after.packages[0].model_dump()
    assert {k:v for k,v in b.items() if k!='max_layers'}=={k:v for k,v in a.items() if k!='max_layers'}


@pytest.mark.parametrize('cap,count,allowed',[(None,3,True),(1,1,True),(1,2,False),(2,2,True),(2,3,False),(3,3,True)])
def test_tower_generation_and_independent_final(mode,cap,count,allowed):
    heights=[17,31,13][:count]
    pkgs=[data(cap if i==0 else None,key=str(i),h=h) for i,h in enumerate(heights)]
    req,lm=request(pkgs,mode)
    pls=[];z=0
    for i,h in enumerate(heights):pls.append(layout(str(i),z=z,h=h));z+=h
    st=LoadState(lm)
    for i in range(count-1):place_at(st,i,z=sum(heights[:i]))
    before=st.received.copy();n=st.n
    cs=st.feasible_positions(lm.packages[-1],0,0,600,np.array([[150.,50.,sum(heights[:-1])]]))
    assert bool(cs) is allowed
    assert st.n==n;np.testing.assert_array_equal(st.received,before)
    result=CE.check_stacking(pls[-1],pls[:-1],{p.id:p for p in pkgs})
    assert result.passed is allowed
    if not allowed:assert result.violation_code=='MAX_LAYERS_EXCEEDED'
    errors=placement_violations(lm,lm_places(pls))
    assert ('PLAN:MAX_LAYERS_EXCEEDED' not in errors) is allowed
    assert final_checks(lm,lm_places(pls)).valid is allowed
    validated,reason=OptimizationClient().evaluate_fixed_layout(req,pls,'LAYERS')
    assert (validated is not None) is allowed,reason
    if not allowed:
        assert 'MAX_LAYERS_EXCEEDED' in reason
        assert 'MAX_LAYERS_EXCEEDED' in validate_plan(pls,req.vehicle,{p.id:p for p in pkgs},time.monotonic()+5,balance=False)


@pytest.mark.parametrize('limit,allowed',[(1,False),(2,True)])
def test_horizontal_siblings_are_one_layer(mode,limit,allowed):
    pkgs=[data(limit,key='base',l=200,h=20),data(1,key='a',h=30),data(1,key='b',h=45)]
    _,lm=request(pkgs,mode);st=LoadState(lm);place_at(st,0)
    cs=st.feasible_positions(lm.packages[1],0,0,600,np.array([[150.,50.,20.]]))
    assert bool(cs) is allowed
    if allowed:
        st.place(1,cs[0]);place_at(st,2,x=250,z=20)
        assert list(st.layers[:3])==[2,1,1]
        assert not placement_violations(lm,st.placements())
    pls=[layout('base',l=200),layout('a',z=20,h=30),layout('b',x=250,z=20,h=45)]
    result=CE.check_stacking(pls[-1],pls[:-1],{p.id:p for p in pkgs})
    assert result.passed is allowed


@pytest.mark.parametrize('base_cap,left_cap,right_cap,allowed',[(2,9,9,False),(3,1,9,False),(3,9,1,False),(3,2,2,True)])
def test_bridge_every_ancestor_and_common_ancestor_not_double_counted(mode,base_cap,left_cap,right_cap,allowed):
    pkgs=[data(base_cap,key='base',l=200,h=20),data(left_cap,key='left',h=30),
          data(right_cap,key='right',h=30),data(1,key='bridge',l=200,h=17)]
    _,lm=request(pkgs,mode);st=LoadState(lm)
    place_at(st,0);place_at(st,1,z=20);place_at(st,2,x=250,z=20)
    snapshot=copy.deepcopy(st)
    cs=st.feasible_positions(lm.packages[3],0,0,600,np.array([[150.,50.,50.]]))
    assert bool(cs) is allowed
    np.testing.assert_array_equal(st.layers,snapshot.layers)
    if allowed:
        st.place(3,cs[0]);assert list(st.layers[:4])==[3,2,2,1]
    pls=[layout('base',l=200),layout('left',z=20,h=30),layout('right',x=250,z=20,h=30),layout('bridge',z=50,l=200,h=17)]
    assert CE.check_stacking(pls[-1],pls[:-1],{p.id:p for p in pkgs}).passed is allowed
    assert ('PLAN:MAX_LAYERS_EXCEEDED' not in placement_violations(lm,lm_places(pls))) is allowed


@pytest.mark.parametrize('cap,allowed',[(1,False),(2,True)])
def test_multiple_independent_supporters_all_limits_apply(mode,cap,allowed):
    pkgs=[data(9,key='a',h=20),data(cap,key='b',h=20),data(1,key='bridge',l=200,h=25)]
    _,lm=request(pkgs,mode);st=LoadState(lm);place_at(st,0);place_at(st,1,x=250)
    cs=st.feasible_positions(lm.packages[2],0,0,600,np.array([[150.,50.,20.]]))
    assert bool(cs) is allowed
    pls=[layout('a'),layout('b',x=250),layout('bridge',z=20,l=200,h=25)]
    assert CE.check_stacking(pls[-1],pls[:-1],{p.id:p for p in pkgs}).passed is allowed


@pytest.mark.parametrize('obstacle_only',[False,True])
def test_obstacle_is_foundation_not_package_layer(mode,obstacle_only):
    obstacle=ObstacleData(id='o',type='OBSTACLE',x=150,y=50,z=0,length=100,width=100,height=40,load_bearing=True)
    pkgs=[data(1 if obstacle_only else 2,key='base',h=20)]
    if not obstacle_only:pkgs.append(data(1,key='top',h=15))
    req=problem(pkgs);req.vehicle.obstacles=[obstacle]
    lm=Problem.from_request(req.model_dump(mode='json'),physics_v2=mode)
    st=LoadState(lm);place_at(st,0,z=40)
    pls=[layout('base',z=40)]
    if not obstacle_only:place_at(st,1,z=60);pls.append(layout('top',z=60,h=15))
    assert st.layers[0]==len(pkgs)
    assert CE.check_stacking(pls[-1],pls[:-1],{p.id:p for p in pkgs},obstacles=[obstacle]).passed
    assert not placement_violations(lm,lm_places(pls))


@pytest.mark.parametrize('restriction,expected',[({'stackable':False},'PACKAGE_NOT_STACKABLE'),
 ({'max_top_load_kg':10},'PACKAGE_TOP_LOAD_EXCEEDED'),({'top_load_capacity_kg_m2':0},'STACK_PRESSURE_EXCEEDED')])
def test_layers_never_override_other_constraints(mode,restriction,expected):
    if not mode and 'top_load_capacity_kg_m2' in restriction:
        restriction={'max_stack_weight_kg':0};expected='STACKING_WEIGHT_EXCEEDED'
    pkgs=[data(9,key='base',h=20,**restriction),data(1,key='top',h=20)]
    _,lm=request(pkgs,mode);st=LoadState(lm);place_at(st,0)
    assert not st.feasible_positions(lm.packages[1],0,0,600,np.array([[150.,50.,20.]]))
    result=CE.check_stacking(layout('top',z=20),[layout('base')],{p.id:p for p in pkgs})
    assert not result.passed and result.violation_code==expected


@pytest.mark.parametrize('clone',[copy.deepcopy,clone_state])
def test_state_copy_rebuild_and_rejected_neighbor_do_not_leak(mode,clone):
    _,lm=request([data(2,key='base',h=20),data(None,key='m',h=20),data(1,key='t',h=20)],mode)
    st=LoadState(lm);place_at(st,0);fork=clone(st)
    assert not np.shares_memory(st.layers,fork.layers)
    place_at(fork,1,z=20)
    assert st.layers[0]==1 and fork.layers[0]==2 and st.n==1
    assert not fork.feasible_positions(lm.packages[2],0,0,600,np.array([[150.,50.,40.]]))
    rebuilt=LoadState.from_placements(lm,fork.placements())
    np.testing.assert_array_equal(fork.layers,rebuilt.layers)
    assert not rebuilt.feasible_positions(lm.packages[2],0,0,600,np.array([[150.,50.,40.]]))
    assert st.problem.seed==fork.problem.seed==rebuilt.problem.seed==4242


@pytest.mark.asyncio
@pytest.mark.parametrize('cap',[None,1,2])
async def test_mock_http_serialization_and_all_candidates_final_guard(mode,cap):
    req,_=request([data(cap,key='b',h=20),data(1,key='t',h=20)],mode)
    response=EngineOptimizationResponse(placements=[layout('b'),layout('t',z=20)])
    captured=[]
    def handler(r):
        captured.append(json.loads(r.content));return httpx.Response(200,json=response.model_dump(mode='json'))
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        client=OptimizationClient(engine_url='https://synthetic-engine.invalid',http_client=http,
          token_provider=Mock(get_service_token=AsyncMock(return_value='synthetic-only')))
        if cap==1:
            with pytest.raises(ValueError,match='MAX_LAYERS_EXCEEDED'):await client.solve(req)
        else:assert len((await client.solve(req)).placements)==2
    assert captured[0]['packages'][0]['max_layers']==cap
    # A safe top-level response cannot hide an invalid candidate.
    if cap==1:
        safe=EngineOptimizationResponse(placements=[layout('b'),layout('t',x=250)],
            candidates=[CandidatePlanData(label='A',objective='MAX_VOLUME_UTIL',result=response)])
        with pytest.raises(ValueError,match='MAX_LAYERS_EXCEEDED'):OptimizationClient._validated_remote(req,safe)


@pytest.mark.parametrize('algorithm',['service_ep','ep','center','h4','sa','ultimate','lumo_env'])
@pytest.mark.parametrize('cap,expected',[(None,6),(1,2),(2,4)])
def test_cross_engine_generation_and_final_parity(mode,monkeypatch,algorithm,cap,expected):
    from app.ml.lmai.heuristics import ep_dblf,ep_center
    from app.ml.lmai import sa
    from app.service.optimize.lmai_builder import _to_placements
    pkgs=[data(cap,key=str(i),h=20) for i in range(6)]
    req=problem(pkgs);req.seed=4242
    req.vehicle.inner_l=200;req.vehicle.inner_w=100;req.vehicle.inner_h=100
    req.vehicle.door_w=100;req.vehicle.door_h=100
    lm=Problem.from_request(req.model_dump(mode='json'),physics_v2=mode)
    if algorithm=='service_ep':
        monkeypatch.setattr(settings,'OPTIMIZATION_LMAI_BUILDER_ENABLED',False)
        req.algorithm_name='BASIC'
        result=OptimizationClient().solve_candidates(req)
        assert len(result.placements)==expected
        assert not validate_plan(result.placements,req.vehicle,{p.id:p for p in pkgs},time.monotonic()+5)
        return
    if algorithm=='ep':r=ep_dblf(lm)
    elif algorithm=='center':r=ep_center(lm)
    elif algorithm=='h4':r=sa.decode(lm,sa.default_starts()[0][0],None)
    elif algorithm=='sa':r,_,_=sa.anneal(lm,None,time.monotonic()+5,seed=4242001,max_evals=8)
    elif algorithm=='ultimate':
        from app.ml.lmai.lumo_ultimate import LumoUltimate
        from app.ml.lmai.u_search import default_starts
        pool=list(default_starts());r,_=LumoUltimate(pool,range(len(pool))).search(lm,None,time.monotonic()+5,seed=4242001,max_evals=8)
    else:
        from app.ml.lmai.env import PackingEnv,EnvConfig
        env=PackingEnv(EnvConfig());env.reset(lm)
        while not env.done:env.step(0)
        r=env.result('synthetic-policy')
    assert len(r.placements)==expected and r.verdict.valid
    assert not placement_violations(lm,r.placements)
    validated,reason=OptimizationClient().evaluate_fixed_layout(req,_to_placements(r),'LAYERS')
    assert validated is not None,reason


@pytest.mark.parametrize('overlap,allowed',[(0,True),(1e-7,True),(5e-5,False)])
def test_contact_tolerance_matches_service_even_with_tiny_supporter(mode,overlap,allowed):
    pkgs=[data(1,key='left',h=20),data(9,key='right',h=20),data(1,key='top',h=20)]
    _,lm=request(pkgs,mode);st=LoadState(lm)
    place_at(st,0);place_at(st,1,x=250)
    cs=st.feasible_positions(lm.packages[2],0,0,600,np.array([[250-overlap,50.,20.]]))
    assert bool(cs) is allowed
    pls=[layout('left'),layout('right',x=250),layout('top',x=250-overlap,z=20)]
    result=CE.check_stacking(pls[-1],pls[:-1],{p.id:p for p in pkgs})
    assert result.passed is allowed
    assert ('PLAN:MAX_LAYERS_EXCEEDED' not in placement_violations(lm,lm_places(pls))) is allowed


@pytest.mark.parametrize('rho,allowed',[(.7,True),(.9,False)])
def test_layers_do_not_override_support_ratio_or_sigma(monkeypatch,rho,allowed):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',True)
    pkgs=[data(2,key='base',h=20,l=80,top_load_capacity_kg_m2=1000),
          data(1,key='top',h=20,min_support_ratio=rho)]
    req,lm=request(pkgs,True);st=LoadState(lm);place_at(st,0)
    cs=st.feasible_positions(lm.packages[1],0,0,600,np.array([[150.,50.,20.]]))
    assert bool(cs) is allowed
    result,reason=OptimizationClient().evaluate_fixed_layout(req,[layout('base',l=80),layout('top',z=20)],'LAYERS')
    assert (result is not None) is allowed,reason


def test_null_whitelist_and_phase3a_fields_unchanged():
    req,lm=request([data(None,key='p',allowed_rotations=[],stackable=False,max_top_load_kg=0)])
    assert lm.packages[0].max_layers is None
    assert lm.packages[0].stackable is False and lm.packages[0].max_top_load_kg==0
    assert lm.packages[0].rotations()==[]


def test_full_graph_helpers_match_reference_longest_path_on_branching_dags():
    import random
    from app.service.optimize.support_layers import support_layer_counts,support_layer_updates
    rng=random.Random(4242)
    for _ in range(30):
        graph=[];layers=np.ones(12,dtype=np.int64)
        for i in range(12):
            edges=[(j,1.) for j in range(i) if rng.random()<.25]
            updates=support_layer_updates(layers,graph,edges)
            for j,n in updates.items():layers[j]=n
            graph.append(edges)
        children=[[i for i,parents in enumerate(graph) if any(j==p for j,_ in parents)] for p in range(12)]
        def depth(i):return 1+max((depth(c) for c in children[i]),default=0)
        reference=[depth(i) for i in range(12)]
        assert list(layers)==reference==support_layer_counts(graph)
    with pytest.raises(ValueError):support_layer_counts([[(1,1.)],[(0,1.)]])


def test_actual_env_clone_keeps_masks_and_original_state(mode):
    from app.ml.lmai.env import PackingEnv,EnvConfig
    from app.ml.lmai.search import clone_env
    req,lm=request([data(2,key=str(i),h=20) for i in range(6)],mode)
    lm.vehicle.inner_l=200;lm.vehicle.inner_w=100;lm.vehicle.inner_h=100
    lm.vehicle.door_w=100;lm.vehicle.door_h=100
    env=PackingEnv(EnvConfig());env.reset(lm);env.step(0)
    original=env.packer.state.layers.copy();n=env.packer.state.n
    other=clone_env(env)
    while not other.done:other.step(0)
    assert other.result().verdict.valid
    assert env.packer.state.n==n
    np.testing.assert_array_equal(env.packer.state.layers,original)
    assert other.problem.seed==env.problem.seed==4242


def test_ultimate_checkpoint_resume_does_not_mutate_saved_state(mode):
    from app.ml.lmai.u_lns import build
    from app.ml.lmai.u_search import Sol2
    from app.ml.lmai.sa import PRESET_DBLF
    _,lm=request([data(2,key=str(i),h=20) for i in range(6)],mode)
    lm.vehicle.inner_l=200;lm.vehicle.inner_w=100;lm.vehicle.inner_h=100
    lm.vehicle.door_w=100;lm.vehicle.door_h=100
    sol=Sol2.of(PRESET_DBLF,buf=1,rot=21,seed=4242001)
    full=build(lm,sol,None,marks={0,1,2})
    assert full.draft.result().verdict.valid and len(full.draft.result().placements)==4
    saved=full.ckpts[-1];before=saved.packer.state.layers.copy();edges=list(saved.packer.state.layer_supporters)
    resumed=build(lm,sol,None,start=saved)
    assert resumed.draft.result().placements==full.draft.result().placements
    np.testing.assert_array_equal(saved.packer.state.layers,before)
    assert saved.packer.state.layer_supporters==edges and lm.seed==4242


@pytest.mark.parametrize('run_ga,run_sa',[(True,False),(False,True),(True,True)])
def test_legacy_ga_sa_decode_keeps_service_hard_guards(mode,monkeypatch,run_ga,run_sa):
    from app.service.optimize.metaheuristic import run_ga_sa
    from app.service.optimize.candidate_plans import LayoutStrategy
    req=problem([data(2,key=str(i),h=20) for i in range(6)]);req.seed=4242
    req.vehicle.inner_l=100;req.vehicle.inner_w=100;req.vehicle.inner_h=100
    req.vehicle.door_w=100;req.vehicle.door_h=100
    client=OptimizationClient();real=client.solve_in_process;decoded=[]
    def observed(*args,**kwargs):
        result=real(*args,**kwargs)
        decoded.append(result)
        return result
    monkeypatch.setattr(client,'solve_in_process',observed)
    initial=client.solve_in_process(req,use_lumo_scorer=False)
    result=run_ga_sa(client,req,[(LayoutStrategy.CENTER_FIRST,initial)],budget_sec=2,max_evaluations=12,
                     run_sa=run_sa,run_ga=run_ga,seed=4242001)
    assert decoded and sum(result.evaluations.values())>0
    if run_ga:assert result.evaluations['GA']>0
    if run_sa:assert result.evaluations['SA']>0
    for plan in decoded+result.layouts:
        assert len(plan.placements)==2
        assert not validate_plan(plan.placements,req.vehicle,{p.id:p for p in req.packages},time.monotonic()+5)



def test_different_package_types_and_groups_still_count_toward_same_chain(mode,synthetic_five):
    from app.entity.trip_model import CargoPackagePackingProfile,CargoPackage,PackageType
    runner,db=synthetic_five
    assert 'max_layers' in CargoPackagePackingProfile.__table__.columns
    db.add(PackageType(id=2,length=30,width=30,height=30,rotation_allowed=True,
                       allow_rotate_x=True,allow_rotate_y=True,allow_rotate_z=True))
    db.query(CargoPackage).filter_by(id=2).one().package_type_id=2
    for i in [1,2,3]:
        p=db.query(CargoPackagePackingProfile).filter_by(package_id=i).one()
        p.packing_group='group-'+str(i);p.max_layers=2 if i==1 else None
    db.commit()
    built=runner.build_problem_request('synthetic',db)
    by_id={p.id:p for p in built.packages}
    assert by_id['1'].l==40 and by_id['2'].l==30
    pkgs=[by_id[str(i)].model_copy(update={'max_stack_weight_kg':1000,'top_load_capacity_kg_m2':10000}) for i in [1,2,3]]
    req,lm=request(pkgs,mode)
    assert len({p.packing_group for p in pkgs})==3
    pls=[];z=0
    for p in pkgs:
        pls.append(layout(p.id,z=z,l=p.l,w=p.w,h=p.h));z+=p.h
    result=CE.check_stacking(pls[-1],pls[:-1],{p.id:p for p in pkgs})
    assert not result.passed and result.violation_code=='MAX_LAYERS_EXCEEDED'
    assert 'PLAN:MAX_LAYERS_EXCEEDED' in placement_violations(lm,lm_places(pls))
