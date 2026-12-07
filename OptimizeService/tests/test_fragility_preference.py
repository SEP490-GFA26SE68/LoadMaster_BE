"""Exact same-set fragility preference; synthetic inputs, no external engine/model."""
import copy
import math
import pytest
from app.config.settings import settings
from app.service.optimize import candidate_plans as cp, plan_score
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_packing_profile_stacking import package, placement, problem


def pair(level=5):
    req=problem([package('high',fragility_level=level),package('low',fragility_level=0)])
    req.seed=4242
    return req,[placement('high'),placement('low',z=50)],[placement('low'),placement('high',z=50)]


def result(req,pls):
    out,reason=OptimizationClient().evaluate_fixed_layout(req,pls,'SYNTHETIC')
    assert out is not None,reason
    return out


def metric(req,pls):
    from app.service.optimize.fragility_preference import exposure
    return exposure(req,pls)


@pytest.fixture(autouse=True)
def flags(monkeypatch):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',False)
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',False)


@pytest.mark.parametrize('level',[None,0,1,2,3,4,5])
def test_metric_levels_and_own_weight(level):
    req,b,t=pair(level)
    assert metric(req,b)==pytest.approx((level or 0)/10)
    assert metric(req,t)==0


def test_singleton_empty_zero_mass_and_immutable():
    req,b,t=pair()
    before=copy.deepcopy((req,b))
    assert metric(req,b[:1])==0
    assert metric(req,[]) is None
    assert metric(req,b)==.5
    assert (req,b)==before
    for p in req.packages:p.weight=0
    assert metric(req,b)==0


@pytest.mark.parametrize('invalid',[float('nan'),float('inf'),-1])
def test_invalid_mass_excluded(invalid):
    req,b,_=pair();req.packages[0].weight=invalid
    assert metric(req,b) is None


def test_invalid_duplicate_unknown_and_unsupported_excluded():
    req,b,_=pair()
    assert metric(req,[b[0],b[0]]) is None
    assert metric(req,[placement('unknown')]) is None
    assert metric(req,[placement('high',z=100),placement('low',z=150)]) is None


def test_multilayer_unequal_weights_and_multiple_fragile():
    req=problem([package('a',weight=10,fragility_level=5),package('b',weight=20,fragility_level=3),package('c',weight=30)])
    pls=[placement('a'),placement('b',z=50),placement('c',z=100)]
    assert metric(req,pls)==pytest.approx((50+.6*30)/(2*60))


def test_multisupport_common_ancestor_mass_not_duplicated():
    req=problem([package('base',l=200,weight=40,fragility_level=5),package('l',weight=10),package('r',weight=10),package('top',l=200,weight=20)])
    pls=[placement('base',x=100,width=200),placement('l',x=100,z=50),placement('r',x=200,z=50),placement('top',x=100,z=100,width=200)]
    assert metric(req,pls)==pytest.approx(40/(3*80))


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('count_first',[False,True])
def test_real_selected_layout_changes_only_on_eligible_tie(monkeypatch,j,count_first):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    monkeypatch.setattr(plan_score,'pack_count_first',lambda: count_first)
    req,b,t=pair();pool=[result(req,b),result(req,t)]
    before=[p.model_dump() for p in pool]
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert chosen[0].result.placements==pool[1].placements
    assert [p.model_dump() for p in pool]==before
    for c in chosen:
        assert {p.package_id for p in c.result.placements}=={'high','low'}
        assert plan_score.selection_key(req,c.result.placements)==plan_score.selection_key(req,b)
    assert chosen==cp.pick_candidates(pool,req.vehicle,req)


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('level',[None,0])
def test_null_zero_exact_identity_matches_baseline(monkeypatch,j,level):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,b,t=pair(level);pool=[result(req,b),result(req,t)]
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert chosen[0].result.placements==pool[0].placements
    if j:
        assert chosen[1].result.placements==pool[1].placements
        assert chosen[1].result.plan_score.best_label=='A'
        assert chosen[2].duplicate_of=='A'
    else:assert all(c.result is pool[0] for c in chosen)


@pytest.mark.parametrize('j',[False,True])
def test_different_ids_same_count_no_admission_change(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,b,t=pair();pool=[result(req,b[:1]),result(req,t[:1])]
    assert cp.pick_candidates(pool,req.vehicle,req)[0].result.placements==pool[0].placements


@pytest.mark.parametrize('j',[False,True])
def test_one_candidate_stable_and_score_unchanged(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,b,_=pair();one=result(req,b);old=plan_score.score(req,b)
    chosen=cp.pick_candidates([one],req.vehicle,req)
    assert all(c.result.placements==one.placements for c in chosen)
    assert plan_score.score(req,b)==old
    if j:assert [c.duplicate_of for c in chosen]==[None,'A','A']


@pytest.mark.parametrize('field,value',[('stackable',False),('max_top_load_kg',0),('max_layers',1),('fragile',True),('allowed_rotations',[])])
@pytest.mark.parametrize('j',[False,True])
def test_invalid_low_exposure_not_selected(monkeypatch,j,field,value):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,b,t=pair();good=result(req,b);bad=result(req,t)
    pool=[good,bad]
    if field=='allowed_rotations':bad.placements[0].rotation_type=5
    else:setattr(req.packages[1],field,value)
    chosen=cp.pick_candidates([good,bad],req.vehicle,req)
    assert chosen[0].result.placements==pool[0].placements


@pytest.mark.parametrize('objective',['volume','axle','rehandling'])
def test_legacy_full_key_not_sacrificed(objective):
    req,b,t=pair();pool=[result(req,b),result(req,t)]
    if objective=='volume':pool[0].metrics.volume_utilization+=.001;label=0
    elif objective=='axle':pool[1].metrics.front_axle_load+=1;label=1
    else:pool[1].metrics.rehandling_count=1;label=2
    assert cp.pick_candidates(pool,req.vehicle,req)[label].result is pool[0]


def test_equal_exposure_stable():
    req,b,t=pair(5);req.packages[1].fragility_level=5
    pool=[result(req,b),result(req,t)]
    assert cp.pick_candidates(pool,req.vehicle,req)[0].result is pool[0]


def test_obstacle_absorbs_load_not_counted_as_cargo():
    from app.dto.optimization.engine.problem_request import ObstacleData
    req=problem([package('base',l=100,weight=10,fragility_level=5),package('top',l=200,weight=20)])
    req.vehicle.obstacles=[ObstacleData(id='foundation',type='FOUNDATION',x=200,y=50,z=0,length=100,width=100,height=50,load_bearing=True)]
    pls=[placement('base',x=100),placement('top',x=100,z=50,width=200)]
    assert metric(req,pls)==pytest.approx(10/30)
    req.vehicle.obstacles[0].load_bearing=False
    assert metric(req,pls)==pytest.approx(20/30)


@pytest.mark.parametrize('field',['x','y','z','packed_l','packed_w','packed_h'])
@pytest.mark.parametrize('value',[float('nan'),float('inf')])
def test_nonfinite_geometry_not_eligible(field,value):
    req,b,_=pair();setattr(b[0],field,value)
    assert metric(req,b) is None


@pytest.mark.parametrize('j',[False,True])
def test_hard_lifo_rejection_precedes_preference(monkeypatch,j):
    from app.service.optimize.fragility_preference import TieBreaker
    from app.dto.optimization.engine.problem_request import StopData
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,b,t=pair();good=result(req,b);bad=result(req,t)
    req.packages[0].stop_index=1;req.packages[1].stop_index=2
    req.stops=[StopData(id='early',sequence=1),StopData(id='late',sequence=2)]
    # Low-fragility bottom must be delivered first; the top cannot remain stable.
    req.packages[0].stop_index=2;req.packages[1].stop_index=1
    checker=TieBreaker([good,bad],req)
    assert checker.metric(1) is None
    assert cp.pick_candidates([good,bad],req.vehicle,req)[0].result.placements==good.placements


@pytest.mark.parametrize('violation',['pressure','support','axle'])
def test_other_hard_checks_block_preference(monkeypatch,violation):
    from app.service.optimize.fragility_preference import TieBreaker
    req,b,t=pair();bad=result(req,t)
    if violation=='pressure':
        monkeypatch.setattr(settings,'PHYSICS_RULES_V2',True)
        req.packages[1].top_load_capacity_kg_m2=1
    elif violation=='support':bad.placements[1].x+=80
    else:req.vehicle.front_axle_limit_kg=1
    assert TieBreaker([bad],req).metric(0) is None


@pytest.mark.parametrize('j',[False,True])
def test_diversity_duplicate_best_metadata_preserved(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,b,t=pair();pool=[result(req,b),result(req,t)]
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert chosen[0].result.placements==pool[1].placements
    if j:
        assert chosen[1].result.placements==pool[0].placements
        assert [c.duplicate_of for c in chosen]==[None,None,'A']
        assert chosen[1].result.plan_score.best_label=='A'
        assert chosen[1].result.plan_score.best_j==plan_score.score(req,chosen[0].result.placements,plan_score.profiles()['B']).j
    else:assert all(c.result is pool[1] for c in chosen)


@pytest.mark.asyncio
async def test_mock_http_validated_pool_can_use_client_selector(monkeypatch):
    import httpx
    from unittest.mock import AsyncMock
    from app.dto.optimization.engine.engine_response import CandidatePlanData
    req,b,t=pair();pool=[result(req,b),result(req,t)]
    remote=pool[0].model_copy(update={'candidates':[CandidatePlanData(label=l,objective=o,result=pool[i%2])
        for i,(l,o) in enumerate(cp.CANDIDATE_OBJECTIVES)]})
    seen=[]
    def handler(request):
        import json
        seen.append(json.loads(request.content))
        payload=remote.model_dump(mode='json')
        payload['candidates']=[c.model_dump(mode='json') for c in remote.candidates]
        return httpx.Response(200,json=payload)
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        client=OptimizationClient(token_provider=type('Token',(),{'get_service_token':AsyncMock(return_value='synthetic')})(),engine_url='https://synthetic.invalid/solve',http_client=http)
        validated=await client.solve(req)
    assert seen[0]['packages'][0]['fragility_level']==5
    chosen=cp.pick_candidates([c.result for c in validated.candidates],req.vehicle,req)
    assert chosen[0].result.placements==pool[1].placements
    # This is client-side selection of the supplied pool, not remote-engine support.
    assert validated.placements==pool[0].placements


@pytest.mark.parametrize('count_first',[False,True])
def test_j_does_not_trade_full_objective_for_low_exposure(monkeypatch,count_first):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    monkeypatch.setattr(plan_score,'pack_count_first',lambda: count_first)
    req,b,t=pair()
    for p in t:p.y=0
    pool=[result(req,b),result(req,t)]
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert chosen[0].result.placements==pool[0].placements
    assert plan_score.score(req,b,plan_score.profiles()['A']).j>plan_score.score(req,t,plan_score.profiles()['A']).j


@pytest.mark.parametrize('j',[False,True])
def test_exact_equality_not_rounded_or_epsilon_bucket(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,b,t=pair();pool=[result(req,b),result(req,t)]
    if j:
        old=plan_score.score
        def slightly_lower(problem,pls,profile=None):
            from dataclasses import replace
            score=old(problem,pls,profile)
            return replace(score,j=score.j-1e-10) if pls[0].package_id=='low' else score
        monkeypatch.setattr(plan_score,'score',slightly_lower)
    else:pool[0].metrics.volume_utilization+=1e-10
    assert cp.pick_candidates(pool,req.vehicle,req)[0].result.placements==pool[0].placements
