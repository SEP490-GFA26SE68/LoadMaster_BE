import time
import pytest
from app.config.settings import settings
from app.dto.optimization.engine.problem_request import StopData
from app.service.optimize import candidate_plans as cp, plan_score, lmai_builder as lb
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_priority_admission import package, problem, placement, evaluated, ids, pair

@pytest.fixture(autouse=True)
def flags(monkeypatch):
    for k,v in dict(PHYSICS_RULES_V2=False,PLAN_SCORE_J=False,OPTIMIZATION_LMAI_BUILDER_ENABLED=True,OPTIMIZATION_PARALLEL_WORKERS=0).items():monkeypatch.setattr(settings,k,v)

@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('count_first',[False,True])
@pytest.mark.parametrize('low,high',[(1,5),(2,5),(3,4)])
def test_production_pipeline_constructs_and_promotes(monkeypatch,j,count_first,low,high):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);monkeypatch.setattr(plan_score,'pack_count_first',lambda:count_first)
    req=problem([package('low',low),package('high',high)],L=100)
    original=lb.build_layouts(req,OptimizationClient(),time.monotonic()+2)
    assert original.layouts and all(ids(x)=={'low'} for x in original.layouts)
    response=OptimizationClient().solve_candidates(req)
    assert all(ids(c.result)=={'high'} for c in response.candidates)
    for c in response.candidates:
        assert len(c.result.placements)==1
        assert c.result.metrics.volume_utilization==original.layouts[0].metrics.volume_utilization
        assert c.result.metrics.weight_utilization==original.layouts[0].metrics.weight_utilization
    if j:
        assert [c.duplicate_of for c in response.candidates]==[None,'A','A']
        for c in response.candidates:assert c.result.plan_score.j==plan_score.score(req,c.result.placements,plan_score.profiles()[c.label]).j

@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('change',['count','volume','mass','reported_volume','reported_mass','non_s6'])
def test_expanded_pool_cannot_rebase_conservation(monkeypatch,j,change):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);req,pool=pair()
    if change=='count':
        req=problem([package('l0',1),package('l1',1),package('high',5,l=200,weight=40)],L=200,capacity=40)
        pool=[evaluated(req,[placement('l0'),placement('l1',x=100)]),evaluated(req,[placement('high',l=200)])]
    elif change=='volume':req.packages[1].h=25;pool[1]=evaluated(req,[placement('high',h=25)])
    elif change=='mass':req.packages[1].weight=19;pool[1]=evaluated(req,[placement('high')])
    elif change=='reported_volume':pool[1].metrics.volume_utilization-=.01
    elif change=='reported_mass':pool[1].metrics.weight_utilization-=.01
    else:req.vehicle.inner_w=200;pool=[evaluated(req,[placement('low',y=50)]),evaluated(req,[placement('high')])]
    baseline=cp.pick_candidates(pool[:1],req.vehicle,req)
    final=cp.refine_priority_candidates(pool,req,baseline,time.monotonic()+5)
    if change=='non_s6' and not j:assert ids(final[0].result)=={'high'}
    else:assert final==baseline

@pytest.mark.parametrize('j',[False,True])
def test_anchored_timeout_is_atomic(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);req,pool=pair();baseline=cp.pick_candidates(pool[:1],req.vehicle,req)
    assert cp.refine_priority_candidates(pool,req,baseline,time.monotonic()-1) is baseline


def test_complementary_swap_preserves_original_topology(monkeypatch):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True);req,pool=pair();baseline=cp.pick_candidates(pool,req.vehicle,req)
    baseline=[c.model_copy(update={'result':pool[i]}) for c,i in zip(baseline,[0,1,0])]
    final=cp.refine_priority_candidates(pool,req,baseline,time.monotonic()+5)
    assert [ids(c.result) for c in final]==[{'high'},{'low'},{'high'}]
    assert [c.duplicate_of for c in final]==[None,None,'A']
    for c in final:assert c.result.plan_score.j==plan_score.score(req,c.result.placements,plan_score.profiles()[c.label]).j


def ready(req=None):
    from app.service.optimize.priority_generation import PassTrace
    req=req or problem([package('low',1),package('high',5)],L=100)
    client=OptimizationClient();built=lb.build_layouts(req,client,time.monotonic()+3)
    original=cp.pick_candidates(built.layouts,req.vehicle,req)
    built.ep_build_sec=max(built.ep_build_sec,.001);built.check_sec=max(built.check_sec,.001)
    return req,client,built,original,PassTrace()

@pytest.mark.parametrize('reason',['EQUAL_PRIORITY','FULL_CAPACITY','NO_M9_INCUMBENT','NO_COMPLETE_INCUMBENT','TIER','WORKER','PINNED','NUMPY','BUDGET','NO_ESTIMATE'])
def test_skip_never_constructs_or_changes_incumbent(monkeypatch,reason):
    from app.service.optimize import priority_generation as pg,parallel_pool
    from app.ml.lmai import packer
    req,client,built,original,trace=ready();end=time.monotonic()+10;reserve=.1;select=.01
    if reason=='EQUAL_PRIORITY':
        for p in req.packages:p.priority=None
    elif reason=='FULL_CAPACITY':
        req,client,built,original,trace=ready(problem([package('low',1),package('high',5)],L=200,capacity=40))
    elif reason=='NO_M9_INCUMBENT':built=None
    elif reason=='NO_COMPLETE_INCUMBENT':original=[]
    elif reason=='TIER':req.algorithm_name='PRO'
    elif reason=='WORKER':monkeypatch.setattr(parallel_pool,'enabled',lambda:True)
    elif reason=='PINNED':req.pinned=[placement('low')]
    elif reason=='NUMPY':monkeypatch.setattr(lb,'numpy_available',lambda:False)
    elif reason=='BUDGET':end=time.monotonic()-1
    else:built.ep_build_sec=0
    def forbidden(*a,**kw):raise AssertionError('ineligible construction')
    monkeypatch.setattr(packer,'Packer',forbidden)
    assert pg.refine_inline(req,client,built,built.layouts if built else [],original,end,reserve,select,['EP_DBLF'],trace) is original
    assert trace.reason==reason and not trace.attempted

@pytest.mark.parametrize('stage',['construction','finish','validation','matching','dedup'])
def test_timeout_at_optional_stage_keeps_complete_original(monkeypatch,stage):
    from app.service.optimize import priority_generation as pg
    from app.ml.lmai import packer,result
    from app.ml.lmai.deadline import BudgetExpired
    from app.service.optimize.priority_admission import PriorityAdmission
    import copy
    req,client,built,original,trace=ready();saved=copy.deepcopy(original);clock=[100.]
    monkeypatch.setattr(time,'monotonic',lambda:clock[0])
    def expired(*a,**kw):clock[0]=200.;raise BudgetExpired()
    if stage=='construction':monkeypatch.setattr(packer,'Packer',expired)
    elif stage=='finish':monkeypatch.setattr(result,'finish',expired)
    elif stage=='matching':monkeypatch.setattr(PriorityAdmission,'diverse',expired)
    elif stage=='validation':
        real=client.evaluate_fixed_layout
        def late(*a,**kw):
            value=real(*a,**kw);clock[0]=200.;return value
        monkeypatch.setattr(client,'evaluate_fixed_layout',late)
    else:
        real=cp._layout_key;calls=[]
        def late(r):
            key=real(r);calls.append(1);clock[0]=200.;return key
        monkeypatch.setattr(cp,'_layout_key',late)
    final=pg.refine_inline(req,client,built,built.layouts,original,110.,1.,.01,['EP_DBLF'],trace)
    assert final is original and original==saved
    assert trace.attempted and trace.reason=='TIME_LIMIT'

@pytest.mark.parametrize('levels',[(None,0),(0,0),(3,3)])
def test_equal_effective_priority_does_not_run_extra(monkeypatch,levels):
    from app.service.optimize import priority_generation as pg
    req,client,built,original,trace=ready()
    for p,level in zip(req.packages,levels):p.priority=level
    assert pg.refine_inline(req,client,built,built.layouts,original,time.monotonic()+5,.1,.01,['EP_DBLF'],trace) is original
    assert trace.reason=='EQUAL_PRIORITY' and not trace.attempted

@pytest.mark.parametrize('v2',[False,True])
def test_extra_retains_existing_mustload_semantics(monkeypatch,v2):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',v2)
    req=problem([package('low',1,must_load=True),package('high',5)],L=100)
    result=OptimizationClient().solve_candidates(req)
    assert all(ids(c.result)==({'low'} if v2 else {'high'}) for c in result.candidates)


def test_generation_prefix_rng_seed_and_inputs_are_unchanged(monkeypatch):
    from app.service.optimize import priority_generation as pg
    import numpy as np
    import copy
    req=problem([package('low',1),package('high',5)],L=100);original=copy.deepcopy(req)
    real_build=lb._build;real_rng=np.random.default_rng;calls=[];rng=[]
    def build(p,name):
        value=real_build(p,name);calls.append((name,list(value.placements)));return value
    def random(*a,**kw):rng.append((a,kw));return real_rng(*a,**kw)
    monkeypatch.setattr(lb,'_build',build);monkeypatch.setattr(np.random,'default_rng',random)
    real_refine=pg.refine_inline
    monkeypatch.setattr(pg,'refine_inline',lambda p,c,b,l,o,*a,**k:o)
    OptimizationClient().solve_candidates(req);prefix=list(calls);rng_prefix=list(rng);calls.clear();rng.clear()
    monkeypatch.setattr(pg,'refine_inline',real_refine)
    one=OptimizationClient().solve_candidates(req)
    assert calls==prefix and rng==rng_prefix and req==original
    two=OptimizationClient().solve_candidates(req)
    assert [c.result.placements for c in one.candidates]==[c.result.placements for c in two.candidates]


def test_dedup_and_service_rejection_never_enter_selector(monkeypatch):
    from app.service.optimize import priority_generation as pg
    req,client,built,original,trace=ready()
    # Existing validated high candidate causes exact final-key deduplication.
    high=evaluated(req,[placement('high')])
    assert pg.refine_inline(req,client,built,[*built.layouts,high],original,time.monotonic()+5,.1,.01,['EP_DBLF'],trace) is original
    assert trace.validated and trace.deduplicated and trace.reason=='DUPLICATE'
    monkeypatch.setattr(client,'evaluate_fixed_layout',lambda *a,**k:(None,'REJECTED'))
    trace=pg.PassTrace()
    assert pg.refine_inline(req,client,built,built.layouts,original,time.monotonic()+5,.1,.01,['EP_DBLF'],trace) is original
    assert trace.generated and not trace.validated and trace.reason=='SERVICE_REJECTED:REJECTED'


def test_optional_pass_uses_original_deadline_and_measured_reserve(monkeypatch):
    from app.service.optimize import priority_generation as pg
    from app.ml.lmai.deadline import current
    from app.ml.lmai import packer
    req,client,built,original,trace=ready();seen=[];real=packer.Packer
    monkeypatch.setattr(time,'monotonic',lambda:100.)
    def capture(*a,**kw):seen.append((kw['deadline'],current()));return real(*a,**kw)
    monkeypatch.setattr(packer,'Packer',capture)
    final=pg.refine_inline(req,client,built,built.layouts,original,110.,1.,.2,['EP_DBLF'],trace)
    assert seen==[(109.,109.)] and current() is None
    assert trace.estimate_sec==built.ep_build_sec+built.check_sec+1.
    assert trace.promoted and all(ids(c.result)=={'high'} for c in final)
@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('bad',['size','rotation','stackable','top_load','layers','pressure','support','axle','cog','lifo'])
def test_anchored_hard_constraints_reject_invalid_candidate(monkeypatch,j,bad):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,pool=pair();high=pool[1]
    if bad=='size':high.placements[0].x=500
    elif bad=='rotation':high.placements[0].rotation_type=5
    elif bad in ['stackable','top_load','layers','pressure']:
        req=problem([package('low0',1),package('low1',1),package('high0',5),package('high1',5)],H=100,capacity=40)
        pool=[evaluated(req,[placement('low0'),placement('low1',z=50)]),evaluated(req,[placement('high0'),placement('high1',z=50)])]
        if bad=='stackable':req.packages[2].stackable=False
        elif bad=='top_load':req.packages[2].max_top_load_kg=0
        elif bad=='layers':req.packages[2].max_layers=1
        else:
            monkeypatch.setattr(settings,'PHYSICS_RULES_V2',True);req.packages[2].top_load_capacity_kg_m2=1
    elif bad=='support':req.vehicle.inner_h=100;req.vehicle.door_h=100;high.placements[0].z=50
    elif bad=='axle':high.placements[0].x=100;req.vehicle.rear_axle_limit_kg=1010
    elif bad=='cog':high.placements[0].y=25;req.vehicle.max_cog_offset_ratio=.01;pool[0].placements[0].x=50
    else:
        req=problem([package('l0',1,stop_index=2),package('l1',1,stop_index=1),package('h0',5,stop_index=1),package('h1',5,stop_index=2)],capacity=40)
        req.stops=[StopData(id='early',sequence=1),StopData(id='late',sequence=2)]
        pool=[evaluated(req,[placement('l0'),placement('l1',x=100)]),evaluated(req,[placement('h1'),placement('h0',x=100)])]
        pool[1].placements[0].x=100;pool[1].placements[1].x=0
    baseline_ids=ids(pool[0])
    assert ids(cp.refine_priority_candidates(pool,req,cp.pick_candidates(pool[:1],req.vehicle,req),time.monotonic()+5)[0].result)==baseline_ids



@pytest.mark.parametrize('count_first',[False,True])
def test_even_higher_raw_j_cannot_replace_original_cargo(monkeypatch,count_first):
    from dataclasses import replace
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    monkeypatch.setattr(plan_score,'pack_count_first',lambda:count_first)
    req=problem([package('l0',1),package('l1',1),package('high',5,l=200,weight=40)],L=200,capacity=40)
    pool=[evaluated(req,[placement('l0'),placement('l1',x=100)]),evaluated(req,[placement('high',l=200)])]
    original=cp.pick_candidates(pool[:1],req.vehicle,req);real=plan_score.score
    def score(p,pls,profile):
        value=real(p,pls,profile)
        return replace(value,j=1000.) if str(pls[0].package_id)=='high' else value
    monkeypatch.setattr(plan_score,'score',score)
    assert score(req,pool[1].placements,plan_score.profiles()['A']).j>score(req,pool[0].placements,plan_score.profiles()['A']).j
    assert cp.refine_priority_candidates(pool,req,original,time.monotonic()+5)==original
