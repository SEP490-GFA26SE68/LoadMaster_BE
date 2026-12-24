"""Phase 3C.1: numeric fragility transport only, not a packing policy."""
import json
import time
from unittest.mock import AsyncMock,Mock
import httpx
import pytest
from pydantic import ValidationError
from app.config.settings import settings
from app.dto.optimization.engine.problem_request import PackageData
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse
from app.ml.lmai.problem import Package,Problem
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.constraint_engine import ConstraintEngine as CE
from app.service.optimize import plan_score
from tests.test_packing_profile_stacking import package,placement,problem
from tests.test_packing_profile_orientation import synthetic_five


@pytest.mark.parametrize('value',[None,0,1,2,3,4,5])
def test_nullable_strict_contract_roundtrip(value):
    pkg=package('p',fragility_level=value)
    assert pkg.fragility_level==value and pkg.fragile is False
    req=problem([pkg]);req.seed=4242
    lm=Problem.from_request(req.model_dump(mode='json'))
    assert lm.packages[0].fragility_level==value
    again=Problem.from_request(lm.to_request())
    assert again.packages[0].fragility_level==value and again.seed==4242
    assert ('fragility_level' in pkg.model_dump())


def test_missing_and_zero_are_distinct():
    raw=package('p').model_dump();raw.pop('fragility_level',None)
    parsed=PackageData.model_validate(raw)
    assert parsed.fragility_level is None
    raw['fragility_level']=0
    assert PackageData.model_validate(raw).fragility_level==0


@pytest.mark.parametrize('bad',[-1,6,2222,1.5,1.0,True,False,'0','5'])
def test_invalid_numeric_is_not_coerced(bad):
    raw=package('p').model_dump();raw['fragility_level']=bad
    with pytest.raises(ValidationError):PackageData.model_validate(raw)
    with pytest.raises(ValueError):Package('p',100,100,50,20,fragility_level=bad)
    payload=problem([package('p')]).model_dump(mode='json');payload['packages'][0]['fragility_level']=bad
    with pytest.raises(ValueError):Problem.from_request(payload)


@pytest.mark.parametrize('value',[None,0,1,2,3,4,5])
@pytest.mark.parametrize('legacy',[False,True])
def test_orm_runner_preserves_numeric_without_boolean_fallback(synthetic_five,value,legacy):
    from app.entity.trip_model import CargoPackagePackingProfile,PackageType
    runner,db=synthetic_five
    assert 'fragility_level' in CargoPackagePackingProfile.__table__.columns
    db.query(PackageType).filter_by(id=1).one().is_fragile=legacy
    db.commit();before=runner.build_problem_request('synthetic',db)
    profile=db.query(CargoPackagePackingProfile).filter_by(package_id=1).one();profile.fragility_level=value
    db.commit();after=runner.build_problem_request('synthetic',db)
    pkg=after.packages[0]
    assert pkg.fragility_level==value and pkg.fragile is legacy
    assert Problem.from_request(after.model_dump(mode='json')).packages[0].fragility_level==value
    assert all(p.fragility_level is None for p in after.packages[1:])
    a=pkg.model_dump();b=before.packages[0].model_dump()
    assert {k:v for k,v in a.items() if k!='fragility_level'}=={k:v for k,v in b.items() if k!='fragility_level'}
    assert [p.model_dump() for p in after.packages[1:]]==[p.model_dump() for p in before.packages[1:]]


@pytest.mark.asyncio
@pytest.mark.parametrize('value',[None,0,1,2,3,4,5])
async def test_http_transport_retains_value_without_response_change(value):
    req=problem([package('p',fragility_level=value)])
    response=EngineOptimizationResponse(placements=[placement('p')]);captured=[]
    def handler(r):captured.append(json.loads(r.content));return httpx.Response(200,json=response.model_dump(mode='json'))
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        client=OptimizationClient(engine_url='https://synthetic-engine.invalid',http_client=http,
            token_provider=Mock(get_service_token=AsyncMock(return_value='synthetic-only')))
        actual=await client.solve(req)
    assert captured[0]['packages'][0]['fragility_level']==value
    assert actual.model_dump()==response.model_dump()


@pytest.mark.parametrize('v2',[False,True])
@pytest.mark.parametrize('numeric',[0,5])
@pytest.mark.parametrize('overrides,expected',[
    ({'fragile':True,'top_load_capacity_kg_m2':None,'max_stack_weight_kg':None},False),
    ({'fragile':False},True),({'stackable':False},False),({'max_top_load_kg':0},False),({'max_layers':1},False)])
def test_numeric_never_bypasses_existing_hard_guards(monkeypatch,v2,numeric,overrides,expected):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',v2)
    b=package('b',fragility_level=numeric,**overrides);t=package('t')
    req=problem([b,t]);pls=[placement('b'),placement('t',z=50)]
    result,reason=OptimizationClient().evaluate_fixed_layout(req,pls,'NUMERIC-CONTRACT')
    assert (result is not None) is expected,reason
    assert b.fragile is overrides.get('fragile',False)


@pytest.mark.parametrize('v2',[False,True])
def test_explicit_sigma_and_legacy_fragile_precedence_is_unchanged(monkeypatch,v2):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',v2)
    answers=[]
    for level in [0,5]:
        req=problem([package('b',fragile=True,fragility_level=level,top_load_capacity_kg_m2=10000),package('t')])
        result,reason=OptimizationClient().evaluate_fixed_layout(req,[placement('b'),placement('t',z=50)],'NUMERIC-CONTRACT')
        answers.append((result is not None,reason))
    assert answers[0]==answers[1]
    assert answers[0][0] is v2  # existing V2 explicit-sigma policy; numeric does not change it


@pytest.mark.parametrize('v2',[False,True])
@pytest.mark.parametrize('algorithm',['service_ep','fallback_ep','ep','center','h4','sa','ultimate','lumo_env'])
def test_mapping_alone_does_not_change_generation_or_j(monkeypatch,v2,algorithm):
    from app.ml.lmai import sa
    from app.ml.lmai.heuristics import ep_dblf,ep_center
    from app.service.optimize.lmai_builder import _to_placements
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',v2)
    layouts=[];keys=[]
    for level in [0,5]:
        req=problem([package('fragile-id',fragility_level=level),package('normal')]);req.seed=4242
        req.vehicle.inner_l=req.vehicle.inner_w=100;req.vehicle.inner_h=100
        req.vehicle.door_w=req.vehicle.door_h=100
        lm=Problem.from_request(req.model_dump(mode='json'),physics_v2=v2)
        if algorithm=='service_ep':result=OptimizationClient().solve_in_process(req,use_lumo_scorer=False)
        elif algorithm=='fallback_ep':
            monkeypatch.setattr(settings,'OPTIMIZATION_LMAI_BUILDER_ENABLED',False)
            req.algorithm_name='BASIC';result=OptimizationClient().solve_candidates(req)
        else:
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
            result,reason=OptimizationClient().evaluate_fixed_layout(req,_to_placements(r),'NUMERIC-CONTRACT')
            assert result is not None,reason
        assert len(result.placements)==2
        layouts.append([p.model_dump(exclude_none=True) for p in result.placements])
        keys.append([plan_score.selection_key(req,result.placements,plan_score.profiles()[code]) for code in ['A','B','C']])
    assert layouts[0]==layouts[1] and keys[0]==keys[1]
