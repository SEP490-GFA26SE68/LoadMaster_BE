"""Exact invocation-local provenance, no timing thresholds or shared services."""
import copy,time
import pytest
from app.config.settings import settings
from app.service.optimize import candidate_plans as cp,load_balance_search as lbs
from app.service.optimize.constraint_engine import ConstraintEngine as CE
from app.service.optimize.fragility_preference import TieBreaker
from tests.test_priority_placement import tied_pool
from tests.test_priority_admission import package,problem,placement,evaluated

@pytest.fixture(autouse=True)
def flags(monkeypatch):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',False);monkeypatch.setattr(settings,'PLAN_SCORE_J',False)


def test_actual_selector_reuses_order_independent_fragility_graph(monkeypatch):
    req,pool=tied_pool();calls=[]
    name='_check_fragility_uncached' if hasattr(CE,'_check_fragility_uncached') else 'check_fragility'
    real=getattr(CE,name)
    def counted(*a,**kw):calls.append(1);return real(*a,**kw)
    monkeypatch.setattr(CE,name,staticmethod(counted))
    out=cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+5)
    assert out[0].result.placements==pool[1].placements
    assert len(calls)==2  # one complete graph proof per exact physical layout, not per placement


def test_actual_admission_and_fragility_share_full_service_validity(monkeypatch):
    req=problem([package(prefix+str(i),1 if prefix=='l' else 5,fragility_level=5 if i==0 else 0) for prefix in ('l','h') for i in (0,1)],H=100,capacity=40)
    pool=[evaluated(req,[placement(prefix+str(i)),placement(prefix+str(1-i),z=50)]) for prefix in ('l','h') for i in (0,1)]
    calls=[];real=lbs.validate_plan
    def counted(*a,**kw):calls.append(1);return real(*a,**kw)
    monkeypatch.setattr(lbs,'validate_plan',counted)
    out=cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+5)
    assert {p.package_id for p in out[0].result.placements}=={'h0','h1'}
    assert len(calls)==3

@pytest.mark.parametrize('change',['x','rotated_size','rotation','zone','step','pinned','weight','stackable','max_top_load','layers','physics','mustload','stops','vehicle'])
def test_mutation_invalidates_service_record(monkeypatch,change):
    from app.service.optimize.candidate_reuse import CandidateContext,service_valid
    req,pool=tied_pool();pls=pool[0].placements;ctx=CandidateContext(time.monotonic()+30);calls=[];real=lbs.validate_plan
    def counted(*a,**kw):calls.append(1);return real(*a,**kw)
    monkeypatch.setattr(lbs,'validate_plan',counted)
    assert service_valid(req,pls,ctx.deadline,ctx)
    assert service_valid(req,pls,ctx.deadline,ctx) and len(calls)==1
    if change=='x':pls[0].x+=1e-10
    elif change=='rotated_size':pls[0].packed_l-=1e-10
    elif change=='rotation':pls[0].rotation_type=5
    elif change=='zone':pls[0].stop_zone_id='other'
    elif change=='step':pls[0].step_sequence+=3
    elif change=='pinned':pls[0].pinned=True
    elif change=='weight':req.packages[0].weight+=1e-10
    elif change=='stackable':req.packages[0].stackable=False
    elif change=='max_top_load':req.packages[0].max_top_load_kg=0
    elif change=='layers':req.packages[0].max_layers=1
    elif change=='physics':monkeypatch.setattr(settings,'PHYSICS_RULES_V2',True)
    elif change=='mustload':req.packages.append(package('new-required',1,must_load=True))
    elif change=='stops':req.packages[0].stop_index=2
    else:req.vehicle.max_payload_kg+=1
    service_valid(req,pls,ctx.deadline,ctx)
    assert len(calls)==2


def test_no_producer_or_cross_context_proof(monkeypatch):
    from app.service.optimize.candidate_reuse import CandidateContext, service_valid
    req,pool=tied_pool();calls=[];real=lbs.validate_plan
    def counted(*a,**kw):calls.append(1);return real(*a,**kw)
    monkeypatch.setattr(lbs,'validate_plan',counted)
    # evaluated() has already run producer checks. They are NOT full service proof.
    for _ in range(2):
        ctx=CandidateContext(time.monotonic()+5)
        assert service_valid(req,pool[0].placements,ctx.deadline,ctx)
        assert service_valid(req,pool[0].placements,ctx.deadline,ctx)
    assert len(calls)==2


def test_metric_exact_geometry_and_problem_invalidation():
    from app.service.optimize.candidate_reuse import CandidateContext,use_context
    from app.service.optimize.priority_placement import distance_metric
    from app.service.optimize.fragility_preference import exposure
    req,pool=tied_pool();ctx=CandidateContext(time.monotonic()+5);pls=pool[0].placements
    with use_context(ctx):
        first=distance_metric(req,pls);exposure(req,pls)
        assert distance_metric(req,pls)==first;exposure(req,pls)
        pls[0].x+=1e-10
        distance_metric(req,pls);exposure(req,pls)
        req.packages[0].priority=1
        distance_metric(req,pls);exposure(req,pls)
    assert ctx.misses['D']==3 and ctx.misses['E']==3
    assert ctx.hits['D']==1 and ctx.hits['E']==1


@pytest.mark.parametrize('failure',['exception','late','mutated','invalid'])
def test_unfinished_uncertain_and_invalid_results_never_cached(monkeypatch,failure):
    from app.service.optimize.candidate_reuse import CandidateContext
    from app.ml.lmai.deadline import BudgetExpired
    ctx=CandidateContext();state=[0]
    def compute():
        if failure=='exception':raise RuntimeError('synthetic')
        if failure=='late':ctx.deadline=time.monotonic()-1
        if failure=='mutated':state[0]+=1
        return failure!='invalid'
    # Force an explicit expired deadline DURING the checker, no timing assertion.
    if failure=='late':
        from app.service.optimize import candidate_reuse as cr
        ticks=iter([0,0,2]);monkeypatch.setattr(cr,'check',lambda end: (_ for _ in ()).throw(BudgetExpired()) if next(ticks,2)>1 else None)
    if failure=='invalid':assert ctx.memo('valid',lambda:tuple(state),compute,success=lambda v:v is True) is False
    else:
        with pytest.raises((RuntimeError,BudgetExpired)):ctx.memo('valid',lambda:tuple(state),compute)
    assert not ctx.records


def test_bounded_lru_and_copy_ownership(monkeypatch):
    from app.service.optimize import candidate_reuse as cr
    monkeypatch.setattr(cr,'MAX_RECORDS',3);monkeypatch.setattr(cr,'MAX_BYTES',2048)
    ctx=cr.CandidateContext()
    for i in range(30):ctx.memo('v',lambda i=i:str(i).encode(),lambda:{'a':[1]})
    assert len(ctx.records)<=3 and ctx.bytes<=2048 and ctx.evictions>0
    key=lambda:b'latest'
    result=ctx.memo('v',key,lambda:{'a':[1]});result['a'].append(2)
    hit=ctx.memo('v',key,lambda:pytest.fail('must reuse'));assert hit=={'a':[1]}
    hit['a'].append(3);assert ctx.memo('v',key,lambda:None)=={'a':[1]}
    ctx.memo('huge',lambda:b'x'*4096,lambda:True)
    assert ctx.bytes<=2048 and all(k[0]!='huge' for k in ctx.records)


def test_fresh_invocations_nested_and_concurrent_jobs():
    from concurrent.futures import ThreadPoolExecutor
    from app.service.optimize.candidate_reuse import invocation,current
    @invocation
    def nested():return current()
    @invocation(fresh=True)
    def root():
        ctx=current();assert nested() is ctx
        ctx.memo('v',lambda:b'key',lambda:True)
        return ctx
    a,b=root(),root();assert a is not b and current() is None
    with ThreadPoolExecutor(max_workers=2) as executor:contexts=list(executor.map(lambda _:root(),range(4)))
    assert len({id(c) for c in contexts})==4
    assert all(c.hits['v']==0 and c.misses['v']==1 for c in contexts)


def test_metric_mirrors_not_trusted_after_mutation():
    from app.service.optimize.priority_placement import PlacementTieBreaker
    req,pool=tied_pool();tb=PlacementTieBreaker(pool,req,time.monotonic()+5)
    old=tb.distance(0);tb.distances[0]=-100
    assert tb.distance(0)==old
    pool[0].placements[0].x+=1
    assert tb.distance(0)!=old
    tb.cache[0]=-100
    assert tb.metric(0)!=-100


def test_invalid_graph_results_preserve_actual_checker(monkeypatch):
    from app.service.optimize.candidate_reuse import CandidateContext,service_valid
    req,pool=tied_pool();pls=pool[0].placements;pls[0].packed_l=-1
    ctx=CandidateContext(time.monotonic()+5)
    assert not service_valid(req,pls,ctx.deadline,ctx)
    assert not service_valid(req,pls,ctx.deadline,ctx)
    assert ctx.misses['service/full-balance-unload-H13']==2
    assert not any(k[0]=='service/full-balance-unload-H13' for k in ctx.records)


def test_explicit_context_cannot_export_proof_to_another_thread():
    from concurrent.futures import ThreadPoolExecutor
    from app.service.optimize.candidate_reuse import CandidateContext
    ctx=CandidateContext();calls=[]
    def compute():calls.append(1);return True
    assert ctx.memo('valid',lambda:b'same',compute)
    with ThreadPoolExecutor(max_workers=1) as executor:
        assert executor.submit(lambda:ctx.memo('valid',lambda:b'same',compute)).result()
    assert len(calls)==2


def test_explicit_later_deadline_cannot_extend_original_context():
    from app.service.optimize.candidate_reuse import CandidateContext
    from app.ml.lmai.deadline import BudgetExpired
    ctx=CandidateContext(time.monotonic()-1)
    with pytest.raises(BudgetExpired):ctx.memo('valid',lambda:b'key',lambda:pytest.fail('expired'),time.monotonic()+30)


def test_component_reuse_and_returned_metadata_are_independent(monkeypatch):
    from app.service.optimize.candidate_reuse import CandidateContext,use_context,cached_components
    from app.service.optimize import plan_score
    req,pool=tied_pool();ctx=CandidateContext();calls=[];cfg={'revision':1}
    monkeypatch.setattr(plan_score,'_config',lambda:cfg)
    @cached_components
    def compute(problem,placements,rehandling=None):calls.append(1);return ({'S1':1},{'S1':True})
    with use_context(ctx):
        first=compute(req,pool[0].placements);first[0]['S1']=-100
        hit=compute(req,pool[0].placements);assert hit[0]['S1']==1
        cfg['revision']=2;assert compute(req,pool[0].placements)[0]['S1']==1
        compute(req,pool[0].placements,rehandling=1)
    assert len(calls)==3 and ctx.hits['components']==1


def test_timed_out_metric_does_not_publish_partial_result():
    from app.service.optimize.candidate_reuse import CandidateContext,use_context,cached_metric
    from app.ml.lmai.deadline import BudgetExpired
    req,pool=tied_pool();ctx=CandidateContext()
    @cached_metric('E')
    def metric(problem,placements,deadline=None):raise BudgetExpired('synthetic partial')
    with use_context(ctx):
        with pytest.raises(BudgetExpired):metric(req,pool[0].placements)
    assert not ctx.records


def test_context_restored_after_exception():
    from app.service.optimize.candidate_reuse import invocation,current
    @invocation(fresh=True)
    def broken():assert current() is not None;raise RuntimeError('synthetic')
    with pytest.raises(RuntimeError):broken()
    assert current() is None


def test_invalid_layout_with_better_distance_cannot_be_promoted():
    from app.service.optimize.priority_placement import PlacementTieBreaker
    req,pool=tied_pool();pool[1].placements[1].x=pool[1].placements[0].x
    tb=PlacementTieBreaker(pool,req,time.monotonic()+5)
    assert tb.metric(1) is None
    assert not any(k[0]=='service/full-balance-unload-H13' for k in tb.reuse.records)


@pytest.mark.parametrize('physics',[False,True])
@pytest.mark.parametrize('fragile_index',[None,0,1,2])
def test_graph_success_permutation_proof_matches_uncached_checker(monkeypatch,physics,fragile_index):
    from itertools import permutations
    from app.service.optimize import candidate_reuse as cr
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',physics)
    req=problem([package(str(i),1,fragile=(i==fragile_index)) for i in range(3)],H=150,capacity=100)
    pls=[placement(str(i),z=i*50) for i in range(3)]
    packages={str(p.id):p for p in req.packages};ctx=cr.CandidateContext(time.monotonic()+5)
    with cr.use_context(ctx):
        token=cr._canonical_snapshot.set(cr.problem_key(req,pls))
        try:
            for order in permutations(pls):
                expected=CE._check_fragility_uncached(order[-1],list(order[:-1]),packages)
                actual=CE.check_fragility(order[-1],list(order[:-1]),packages)
                assert actual==expected
        finally:cr._canonical_snapshot.reset(token)
    if fragile_index in (None,2):assert ctx.hits['fragility_graph']==5
    else:assert ctx.hits['fragility_graph']==0


def test_exact_shared_problem_bytes_are_retained_once_and_released(monkeypatch):
    from app.service.optimize import candidate_reuse as cr
    monkeypatch.setattr(cr,'MAX_RECORDS',3)
    ctx=cr.CandidateContext();common=b'p'*10000
    for i in range(30):ctx.memo('v',lambda i=i:(common,str(i).encode()),lambda:True)
    assert len(ctx.records)==3 and ctx.bytes<15000
    assert ctx.shared[common][1]==3
    assert len(ctx.shared)==4
    assert ctx.bytes<=cr.MAX_BYTES
    # Different content may never alias even with the same length.
    assert ctx.memo('v',lambda:(b'q'*10000,b'other'),lambda:False,success=lambda v:True) is False
    assert b'q'*10000 in ctx.shared



@pytest.mark.parametrize('error',[ValueError,AttributeError])
def test_unavailable_provenance_falls_back_to_real_full_validation(monkeypatch,error):
    from app.service.optimize import candidate_reuse as cr
    req,pool=tied_pool();ctx=cr.CandidateContext(time.monotonic()+5);calls=[];real=lbs.validate_plan
    def no_proof(*a,**kw):raise error('synthetic unsupported provenance')
    def counted(*a,**kw):calls.append(1);return real(*a,**kw)
    monkeypatch.setattr(cr,'problem_key',no_proof);monkeypatch.setattr(lbs,'validate_plan',counted)
    assert cr.service_valid(req,pool[0].placements,ctx.deadline,ctx)
    assert cr.service_valid(req,pool[0].placements,ctx.deadline,ctx)
    assert len(calls)==2 and not ctx.records


def test_nonfinite_geometry_runs_actual_validator_without_valid_proof(monkeypatch):
    from app.service.optimize import candidate_reuse as cr
    req,pool=tied_pool();pool[0].placements[0].x=float('nan')
    ctx=cr.CandidateContext(time.monotonic()+5);calls=[];real=lbs.validate_plan
    def counted(*a,**kw):calls.append(1);return real(*a,**kw)
    monkeypatch.setattr(lbs,'validate_plan',counted)
    assert not cr.service_valid(req,pool[0].placements,ctx.deadline,ctx)
    assert len(calls)==1 and not ctx.records



@pytest.mark.parametrize('error',[ValueError,AttributeError])
def test_provenance_becoming_unavailable_is_uncertainty_not_success(error):
    from app.service.optimize.candidate_reuse import CandidateContext
    from app.ml.lmai.deadline import BudgetExpired
    ctx=CandidateContext();calls=[]
    def key():
        calls.append(1)
        if len(calls)>1:raise error('synthetic changed input')
        return b'before'
    with pytest.raises(BudgetExpired):ctx.memo('valid',key,lambda:True)
    assert not ctx.records



def test_hits_keep_interned_keys_instead_of_retaining_fresh_equal_bytes():
    from app.service.optimize.candidate_reuse import CandidateContext
    ctx=CandidateContext();common=b'p'*10000
    def key(i):return bytes(bytearray(common)),str(i).encode()
    for i in range(3):ctx.memo('v',lambda i=i:key(i),lambda:True)
    retained=ctx.bytes
    for _ in range(20):
        for i in range(3):assert ctx.memo('v',lambda i=i:key(i),lambda:pytest.fail('must hit'))
    assert ctx.bytes==retained
    for _,payload in ctx.records:
        assert all(part is ctx.shared[part][0] for part in ctx._parts(payload))



def test_owned_invocation_disposes_payloads_even_if_context_is_still_referenced():
    from app.service.optimize.candidate_reuse import invocation,current
    @invocation(fresh=True)
    def root():
        ctx=current();ctx.memo('v',lambda:b'p'*10000,lambda:True)
        assert ctx.records and ctx.shared
        return ctx
    ctx=root()
    assert not ctx.records and not ctx.shared and ctx.bytes==0
    assert ctx.peak_bytes>10000 and ctx.peak_records==1
