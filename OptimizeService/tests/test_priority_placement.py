"""Graded D is a final, exact same-set/full-key/E preference only."""
import copy
import math
import time
import pytest
from app.config.settings import settings
from app.service.optimize import candidate_plans as cp, plan_score
from app.service.optimize.fragility_preference import exposure
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_priority_admission import package,problem,placement,evaluated,ids

@pytest.fixture(autouse=True)
def flags(monkeypatch):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',False)
    monkeypatch.setattr(settings,'PLAN_SCORE_J',False)

def tied_pool(levels=(2,5)):
    req=problem([package('low',levels[0]),package('high',levels[1])],L=200,capacity=40)
    far=[placement('high'),placement('low',x=100)]
    near=[placement('low'),placement('high',x=100)]
    return req,[evaluated(req,far),evaluated(req,near)]

@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('count_first',[False,True])
def test_actual_selected_placement_changes_on_exact_tie(monkeypatch,j,count_first):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);monkeypatch.setattr(plan_score,'pack_count_first',lambda:count_first)
    req,pool=tied_pool();saved=copy.deepcopy((req,pool))
    for label,profile in plan_score.profiles().items():
        a=plan_score.score(req,pool[0].placements,profile);b=plan_score.score(req,pool[1].placements,profile)
        assert a.j==b.j and a.values==b.values and a.computed==b.computed
    assert exposure(req,pool[0].placements)==exposure(req,pool[1].placements)==0
    chosen=cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+5)
    assert chosen[0].result.placements==pool[1].placements
    assert (req,pool)==saved
    if j:
        assert [c.result.placements for c in chosen]==[pool[1].placements,pool[0].placements,pool[1].placements]
        assert [c.duplicate_of for c in chosen]==[None,None,'A']
        assert chosen[1].result.plan_score.best_label=='A'
        for c in chosen:
            assert c.result.plan_score.j==plan_score.score(req,c.result.placements,plan_score.profiles()[c.label]).j
            if c.result.plan_score.best_label:
                holder=next(x for x in chosen if x.label==c.result.plan_score.best_label)
                assert c.result.plan_score.best_j==plan_score.score(req,holder.result.placements,plan_score.profiles()[c.label]).j
    else:assert all(c.result.placements==pool[1].placements for c in chosen)

@pytest.mark.parametrize('level',[None,0,1,2,3,4,5])
def test_metric_numeric_levels_and_input_preservation(level):
    from app.service.optimize.priority_placement import distance_metric
    req=problem([package('one',level)],L=200,capacity=20);pls=[placement('one')];saved=copy.deepcopy((req,pls))
    assert distance_metric(req,pls)==(level or 0)/5*.5
    assert distance_metric(req,[placement('one',x=100)])==0
    assert (req,pls)==saved and req.packages[0].priority is level


def test_rotated_dimension_and_set_denominator():
    from app.service.optimize.priority_placement import distance_metric
    req=problem([package('one',5,l=50,w=100,allowed_rotations=[0,1]),package('zero',0)],L=200,capacity=40)
    p=placement('one',l=100,w=50);p.rotation_type=1
    assert distance_metric(req,[p])==.5
    assert distance_metric(req,[p,placement('zero',x=100)])==.25
    req.packages[0].priority=2
    assert distance_metric(req,[p])==.2

@pytest.mark.parametrize('bad',['empty','duplicate','foreign','nan','inf','negative','overrun','zero_dim','bad_priority','bad_truck'])
def test_invalid_metric_is_ineligible(bad):
    from app.service.optimize.priority_placement import distance_metric
    req,pool=tied_pool();pls=copy.deepcopy(pool[0].placements)
    if bad=='empty':pls=[]
    elif bad=='duplicate':pls=[pls[0],pls[0]]
    elif bad=='foreign':pls[0].package_id='foreign'
    elif bad=='nan':pls[0].x=math.nan
    elif bad=='inf':pls[0].packed_l=math.inf
    elif bad=='negative':pls[0].x=-1
    elif bad=='overrun':pls[0].x=201
    elif bad=='zero_dim':pls[0].packed_l=0
    elif bad=='bad_priority':req.packages[0].priority=6
    else:req.vehicle.inner_l=0
    assert distance_metric(req,pls) is None


def completed_first(req,pool):
    return cp.pick_candidates(pool[:1],req.vehicle,req,deadline=time.monotonic()+5)

@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('levels',[(None,0),(0,0),(3,3)])
def test_no_preference_or_equal_distance_preserves_stable_assignment(monkeypatch,j,levels):
    from app.service.optimize.priority_placement import refine_placement_candidates
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);req,pool=tied_pool(levels)
    original=completed_first(req,pool)
    assert refine_placement_candidates(pool,req,original,time.monotonic()+5) is original

@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('different',['ids','full_key','reported_utilization'])
def test_different_sets_keys_or_cargo_cannot_promote(monkeypatch,j,different):
    from app.service.optimize.priority_placement import refine_placement_candidates
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);req,pool=tied_pool()
    if different=='ids':
        req=problem([package('a',5),package('b',5)],L=300)
        pool=[evaluated(req,[placement('a')]),evaluated(req,[placement('b',x=100)])]
    elif different=='full_key':
        if j:
            req,pool=tied_pool((1,5))
            assert plan_score.score(req,pool[0].placements).j!=plan_score.score(req,pool[1].placements).j
        else:pool[1].metrics.volume_utilization-=.01
    else:pool[1].metrics.weight_utilization-=.01
    original=completed_first(req,pool)
    assert refine_placement_candidates(pool,req,original,time.monotonic()+5) is original


def test_equal_E_required_even_when_D_improves():
    from app.service.optimize.priority_placement import PlacementTieBreaker,distance_metric
    req=problem([package('low',2),package('high',5,fragility_level=5)],L=200,H=100,capacity=40)
    safe=evaluated(req,[placement('low'),placement('high',z=50)])
    exposed=evaluated(req,[placement('high',x=100),placement('low',x=100,z=50)])
    assert exposure(req,safe.placements)==0<exposure(req,exposed.placements)
    assert distance_metric(req,exposed.placements)<distance_metric(req,safe.placements)
    tie=PlacementTieBreaker([safe,exposed],req,time.monotonic()+5)
    assert tie.bucket([0,1],0,[lambda i:0])==[0]

@pytest.mark.parametrize('j',[False,True])
def test_fragility_stage_completes_before_placement(monkeypatch,j):
    from app.service.optimize.priority_placement import distance_metric
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);req,pool=tied_pool()
    for p in req.packages:p.fragility_level=5
    chosen=cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+5)
    assert chosen[0].result.placements==pool[1].placements
    assert all(exposure(req,c.result.placements)==0 for c in chosen)
    assert distance_metric(req,chosen[0].result.placements)<distance_metric(req,pool[0].placements)

@pytest.mark.parametrize('bad',['rotation','stackable','top_load','layers','pressure','support','axle','cog','lifo','overlap'])
def test_hard_invalid_lower_D_never_enters_options(monkeypatch,bad):
    from app.dto.optimization.engine.problem_request import StopData
    from app.service.optimize.priority_placement import PlacementTieBreaker,distance_metric
    req=problem([package('low',2),package('high',5)],L=200,H=100,capacity=40)
    base=evaluated(req,[placement('high'),placement('low',x=100)])
    candidate=copy.deepcopy(base);candidate.placements=[placement('low',x=100),placement('high',x=100,z=50)]
    if bad=='rotation':candidate.placements[1].rotation_type=5
    elif bad=='stackable':req.packages[0].stackable=False
    elif bad=='top_load':req.packages[0].max_top_load_kg=0
    elif bad=='layers':req.packages[0].max_layers=1
    elif bad=='pressure':
        monkeypatch.setattr(settings,'PHYSICS_RULES_V2',True);req.packages[0].top_load_capacity_kg_m2=1
    elif bad=='support':candidate.placements[1].x=50
    elif bad=='axle':req.vehicle.rear_axle_limit_kg=1025
    elif bad=='cog':req.vehicle.max_cog_offset_ratio=.01
    elif bad=='lifo':
        req.vehicle.inner_h=req.vehicle.door_h=50
        req.packages[0].stop_index=1;req.packages[1].stop_index=2
        req.stops=[StopData(id='early',sequence=1),StopData(id='late',sequence=2)]
        candidate.placements=[placement('low'),placement('high',x=100)]
    else:candidate.placements[1].z=0
    assert distance_metric(req,candidate.placements)<distance_metric(req,base.placements)
    tie=PlacementTieBreaker([base,candidate],req,time.monotonic()+5)
    assert tie.metric(0) is not None and tie.metric(1) is None
    assert tie.bucket([0,1],0,[lambda i:0])==[0]

@pytest.mark.parametrize('v2',[False,True])
def test_mustload_policy_is_not_extended_to_V1(monkeypatch,v2):
    from app.service.optimize.priority_placement import PlacementTieBreaker
    req,pool=tied_pool();req.packages.append(package('required',1,must_load=True))
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',v2)
    tie=PlacementTieBreaker(pool,req,time.monotonic()+5)
    assert (tie.metric(0) is None)==v2

@pytest.mark.parametrize('j',[False,True])
def test_anchored_path_refines_same_set_even_without_new_admission(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);req,pool=tied_pool();original=completed_first(req,pool)
    result=cp.refine_priority_candidates(pool,req,original,time.monotonic()+5)
    assert all(c.result.placements==pool[1].placements for c in result)
    assert all(ids(c.result)==ids(original[0].result) for c in result)

@pytest.mark.parametrize('stage',['entry','distance','validation','matching','metadata'])
def test_timeout_keeps_complete_POST_fragility_assignment(monkeypatch,stage):
    from app.service.optimize import priority_placement as pp
    from app.ml.lmai.deadline import BudgetExpired
    req,pool=tied_pool();completed=completed_first(req,pool);saved=copy.deepcopy(completed);trace=pp.PlacementTrace()
    clock=[100.];monkeypatch.setattr(time,'monotonic',lambda:clock[0])
    def expire(*a,**k):clock[0]=111.;raise BudgetExpired()
    if stage=='entry':clock[0]=111.
    elif stage=='distance':monkeypatch.setattr(pp,'distance_metric',expire)
    elif stage=='validation':monkeypatch.setattr(pp.PlacementTieBreaker,'metric',expire)
    elif stage=='matching':
        from app.service.optimize import fragility_preference as fp
        original_scan=fp.scan
        def scan(items,deadline=None):
            for item in original_scan(items,deadline):
                if isinstance(item,int) and item==1:expire()
                yield item
        monkeypatch.setattr(fp,'scan',scan)
    else:
        from app.dto.optimization.engine.engine_response import CandidatePlanData
        monkeypatch.setattr(CandidatePlanData,'model_copy',expire)
    assert pp.refine_placement_candidates(pool,req,completed,110.,trace=trace) is completed
    assert completed==saved and trace.timed_out


def test_timeout_retains_newly_admitted_assignment_in_anchored_path(monkeypatch):
    from app.service.optimize import priority_placement as pp
    from app.ml.lmai.deadline import BudgetExpired
    from tests.test_priority_admission import pair
    req,pool=pair();original=completed_first(req,pool);clock=[100.]
    monkeypatch.setattr(time,'monotonic',lambda:clock[0])
    def late(*a,**k):clock[0]=111.;raise BudgetExpired()
    monkeypatch.setattr(pp,'distance_metric',late)
    # Same-set alternative permits stage entry after high-ID admission.
    extra=copy.deepcopy(pool[1]);extra.placements[0].x=100
    pool.append(extra)
    result=cp.refine_priority_candidates(pool,req,original,110.)
    assert all(ids(c.result)=={'high'} for c in result)


def test_validation_cache_provenance_and_no_new_deadline(monkeypatch):
    from app.service.optimize.priority_placement import PlacementTieBreaker
    from app.service.optimize.fragility_preference import TieBreaker
    req,pool=tied_pool();end=time.monotonic()+5;valid=TieBreaker(pool,req,deadline=end)
    assert valid.metric(0)==0
    reused=PlacementTieBreaker(pool,req,end,validation=valid)
    assert reused.cache is valid.cache and reused.deadline==end
    assert PlacementTieBreaker(list(pool),req,end,validation=valid).cache is not valid.cache
    assert PlacementTieBreaker(pool,copy.deepcopy(req),end,validation=valid).cache is not valid.cache
    assert PlacementTieBreaker(pool,req,end-1,validation=valid).cache is not valid.cache


def test_D_prefers_priority_five_over_two_without_touching_S6():
    from app.service.optimize.priority_placement import distance_metric
    req,pool=tied_pool();a,b=pool
    assert distance_metric(req,a.placements)==.25
    assert distance_metric(req,b.placements)==.1
    assert plan_score.score(req,a.placements).values['S6']==plan_score.score(req,b.placements).values['S6']==.25



def test_matching_protects_actual_displayed_best_owner(monkeypatch):
    from app.service.optimize.priority_placement import refine_placement_candidates,PlacementTieBreaker
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True);req,pool=tied_pool()
    # Actual, equal-J layouts; deliberately use a different tied displayed holder.
    original=cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+5)
    original[2].result=original[2].result.model_copy(deep=True)
    original[2].result.plan_score.best_label='B'
    original[2].result.plan_score.best_j=plan_score.score(req,original[1].result.placements,plan_score.profiles()['C']).j
    keys=[cp._layout_key(r) for r in pool];chosen={c.label:keys.index(cp._layout_key(c.result)) for c in original}
    seen=[];real=PlacementTieBreaker.diverse
    def inspect(self,current,ranks,best,layout_keys):
        seen.append(best['C']);assert best['C']==chosen['B']
        return real(self,current,ranks,best,layout_keys)
    monkeypatch.setattr(PlacementTieBreaker,'diverse',inspect)
    refine_placement_candidates(pool,req,original,time.monotonic()+5,best={'A':chosen['A'],'B':chosen['A'],'C':chosen['A']})
    assert seen==[chosen['B']]
