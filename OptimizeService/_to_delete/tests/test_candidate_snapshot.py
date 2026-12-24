import copy,time
import pytest
from app.config.settings import settings
from app.service.optimize import candidate_reuse as cr, candidate_plans as cp
from tests.test_priority_placement import tied_pool


def test_selector_amortizes_whole_request_dump(monkeypatch):
    req,pool=tied_pool(); cls=type(req); real=cls.model_dump; calls=[]
    def counted(self,*a,**kw):
        if self is req:calls.append(1)
        return real(self,*a,**kw)
    monkeypatch.setattr(cls,'model_dump',counted)
    cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+30)
    assert len(calls)<=2


@pytest.mark.parametrize('field',['package','rotations','vehicle','obstacles','stops','pinned','profile'])
def test_owned_request_has_no_mutable_producer_alias(field):
    req,pool=tied_pool()
    from app.dto.optimization.engine.problem_request import PlanProfileRequest,ObstacleData,StopData,PinnedData
    req.plan_profile=PlanProfileRequest(weights={'S6':0.2})
    req.vehicle.obstacles=[ObstacleData(id='o',type='BLOCK',x=0,y=0,z=0,length=1,width=1,height=1,load_bearing=False)]
    req.stops=[StopData(id='s',sequence=1)]
    req.pinned=[PinnedData(package_id=req.packages[0].id,pos_x=0,pos_y=0,pos_z=0)]
    owned=cr.owned_problem(req,time.monotonic()+5)
    before=owned.model_dump(mode='json')
    if field=='package':req.packages[0].stackable=False;req.packages[0].max_top_load_kg=0
    elif field=='rotations':req.packages[0].allowed_rotations.append(5)
    elif field=='vehicle':req.vehicle.inner_l+=1
    elif field=='obstacles':req.vehicle.obstacles[0].x=2
    elif field=='stops':req.stops[0].sequence=2
    elif field=='pinned':req.pinned[0].pos_x=5
    else:req.plan_profile.weights['S6']=9
    assert owned.model_dump(mode='json')==before
    assert req.model_dump(mode='json')!=before
    with pytest.raises(TypeError):owned.vehicle.inner_l=1
    with pytest.raises(TypeError):owned.plan_profile.weights['S6']=9
    with pytest.raises(AttributeError):owned.packages.append(req.packages[0])
    leaked=owned.model_dump(mode='json');leaked['packages'][0]['weight']=999
    assert owned.model_dump(mode='json')==before


def test_all_selector_computation_reads_owned_request(monkeypatch):
    req,pool=tied_pool();old=req.packages[0].weight;real=cp._pick_candidates;seen=[]
    def counted(layouts,vehicle,problem,*a,**kw):
        req.packages[0].weight=999
        assert problem.packages[0].weight==old
        assert vehicle is problem.vehicle
        seen.append(problem)
        return real(layouts,vehicle,problem,*a,**kw)
    monkeypatch.setattr(cp,'_pick_candidates',counted)
    cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+30)
    assert len(seen)==1 and seen[0] is not req


def test_owned_candidate_and_live_settings_remain_exact(monkeypatch):
    req,pool=tied_pool();owned=cr.owned_problem(req);pls=pool[0].placements
    a=cr.problem_key(owned,pls);pls[0].x+=1e-10
    b=cr.problem_key(owned,pls);assert a!=b
    pls[0].rotation_type=5;assert cr.problem_key(owned,pls)!=b
    c=cr.problem_key(owned,pls)
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',not settings.PHYSICS_RULES_V2)
    assert cr.problem_key(owned,pls)!=c


@pytest.mark.parametrize('failure',['nonfinite','unsupported'])
def test_unsupported_snapshot_keeps_guarded_mutable_fallback(failure):
    req,pool=tied_pool()
    if failure=='nonfinite':req.vehicle.inner_l=float('nan')
    else:req.packages[0].packing_group=object()
    assert cr.owned_problem(req) is req


def test_snapshot_expiry_never_runs_selection(monkeypatch):
    from app.ml.lmai.deadline import BudgetExpired
    req,pool=tied_pool()
    with pytest.raises(BudgetExpired):cr.owned_problem(req,time.monotonic()-1)
    real=cr._freeze
    def late(value):
        result=real(value)
        if value is req:raise BudgetExpired()
        return result
    monkeypatch.setattr(cr,'_freeze',late)
    expected=cp._incumbent(pool,req)
    assert cp.pick_candidates(pool,req.vehicle,req,deadline=time.monotonic()+10)==expected


def test_snapshot_capture_detects_mutation_before_publish(monkeypatch):
    from app.ml.lmai.deadline import BudgetExpired
    req,pool=tied_pool();real=cr._freeze
    def changed(value):
        result=real(value)
        if value is req:req.packages[0].weight+=1
        return result
    monkeypatch.setattr(cr,'_freeze',changed)
    with pytest.raises(BudgetExpired,match='REQUEST_CHANGED_DURING_SNAPSHOT'):cr.owned_problem(req)


def test_snapshot_does_not_expose_mutable_dict_or_delete():
    req,pool=tied_pool();owned=cr.owned_problem(req)
    assert not hasattr(owned,'__dict__')
    with pytest.raises(TypeError):del owned.packages[0].weight
    assert copy.deepcopy(owned) is owned


@pytest.mark.parametrize('which',['serialized','retained'])
def test_oversize_snapshot_retains_safe_mutable_path(monkeypatch,which):
    req,pool=tied_pool()
    if which=='serialized':monkeypatch.setattr(cr,'MAX_BYTES',4)
    else:monkeypatch.setattr(cr,'_owned_size',lambda x:cr.MAX_BYTES)
    assert cr.owned_problem(req) is req


def test_legacy_single_vertex_bypass_scoped_and_does_not_cache(monkeypatch):
    from tests.test_priority_admission import pair
    monkeypatch.setattr(settings,'PLAN_SCORE_J',False)
    req,pool=pair();ctx=cr.CandidateContext(time.monotonic()+5);calls=[]
    with cr.use_context(ctx):
        with cr.selection_inputs(pool,req,ctx.deadline) as owned:
            assert owned is req
            for _ in range(2):assert ctx.memo('v',lambda:b'key',lambda:calls.append(1) or True)
        assert not ctx.records
        for _ in range(2):assert ctx.memo('v',lambda:b'key',lambda:calls.append(1) or True)
    assert len(calls)==3 and ctx.hits['v']==1


def test_j_single_vertex_keeps_real_component_reuse(monkeypatch):
    from tests.test_priority_admission import pair
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req,pool=pair()
    with cr.selection_inputs(pool,req,time.monotonic()+5) as owned:
        assert isinstance(owned,cr._OwnedNode) and not cr._bypass.get()


@pytest.mark.parametrize('field',['x','size','rotation','metadata'])
def test_owned_service_proof_still_guards_live_placements(monkeypatch,field):
    from app.service.optimize import load_balance_search as lbs
    req,pool=tied_pool();owned=cr.owned_problem(req);pls=pool[0].placements
    ctx=cr.CandidateContext(time.monotonic()+5);calls=[];real=lbs.validate_plan
    def counted(*a,**kw):calls.append(1);return real(*a,**kw)
    monkeypatch.setattr(lbs,'validate_plan',counted)
    assert cr.service_valid(owned,pls,ctx.deadline,ctx)
    if field=='x':pls[0].x+=1e-10
    elif field=='size':pls[0].packed_l-=1e-10
    elif field=='rotation':pls[0].rotation_type=5
    else:pls[0].step_sequence+=1
    cr.service_valid(owned,pls,ctx.deadline,ctx)
    assert len(calls)==2


def test_owned_components_config_and_output_mutation_are_guarded(monkeypatch):
    from app.service.optimize import plan_score
    req,pool=tied_pool();owned=cr.owned_problem(req);ctx=cr.CandidateContext();calls=[];cfg={'revision':1}
    monkeypatch.setattr(plan_score,'_config',lambda:cfg)
    @cr.cached_components
    def compute(problem,placements,rehandling=None):calls.append(problem);return {'a':[cfg['revision']]}
    with cr.use_context(ctx):
        first=compute(owned,pool[0].placements);first['a'][0]=999
        assert compute(owned,pool[0].placements)=={'a':[1]}
        cfg['revision']=2
        assert compute(owned,pool[0].placements)=={'a':[2]}
    assert calls==[owned,owned]


def test_owned_request_different_mustload_never_reuses_old_proof(monkeypatch):
    from tests.test_priority_admission import package
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',True)
    req,pool=tied_pool();old=cr.owned_problem(req);ctx=cr.CandidateContext(time.monotonic()+5)
    assert cr.service_valid(old,pool[0].placements,ctx.deadline,ctx)
    req.packages.append(package('missing',1,must_load=True))
    new=cr.owned_problem(req)
    assert not cr.service_valid(new,pool[0].placements,ctx.deadline,ctx)
    assert cr.service_valid(old,pool[0].placements,ctx.deadline,ctx)


def test_owned_jobs_do_not_share_request_data_or_context():
    from concurrent.futures import ThreadPoolExecutor
    def run(i):
        req,pool=tied_pool();req.packages[0].priority=i
        owned=cr.owned_problem(req)
        @cr.invocation(fresh=True)
        def call():
            ctx=cr.current();ctx.memo('v',lambda:cr.problem_key(owned,pool[0].placements),lambda:True)
            return owned,ctx
        return call()
    with ThreadPoolExecutor(max_workers=2) as executor:values=list(executor.map(run,range(4)))
    assert [x.packages[0].priority for x,c in values]==list(range(4))
    assert len({id(c) for x,c in values})==4
    assert all(not c.records and not c.shared and c.bytes==0 for x,c in values)


@pytest.mark.parametrize('field',['weight','h'])
def test_unvalidated_numeric_assignment_is_fallback_not_fake_timeout(field):
    req,pool=tied_pool();setattr(req.packages[0],field,25)
    assert type(getattr(req.packages[0],field)) is int
    assert cr.owned_problem(req) is req


@pytest.mark.parametrize('kind',['different_counts','disjoint_ids'])
def test_low_reuse_is_only_bypass_not_id_based_proof(monkeypatch,kind):
    from tests.test_priority_admission import package,problem,placement,evaluated
    monkeypatch.setattr(settings,'PLAN_SCORE_J',False)
    req=problem([package(str(i),2) for i in range(4)],L=400,capacity=100)
    pool=[evaluated(req,[placement('0'),placement('1',x=100)]),
          evaluated(req,[placement('2'),placement('3',x=100)])]
    if kind=='different_counts':pool[1].placements.pop()
    calls=[];ctx=cr.CandidateContext(time.monotonic()+5)
    with cr.selection_inputs(pool,req,ctx.deadline):
        assert cr._bypass.get()
        for _ in range(2):assert ctx.memo('valid',lambda:b'same',lambda:calls.append(1) or True)
    assert len(calls)==2 and not ctx.records



def test_bypass_propagates_shorter_budget_to_nested_computation(monkeypatch):
    ends=[];monkeypatch.setattr(cr,'check',lambda end:ends.append(end))
    outer=cr.CandidateContext();inner=cr.CandidateContext()
    token=cr._bypass.set(True)
    try:
        assert outer.memo('outer',lambda:b'k',lambda:inner.memo('inner',lambda:b'i',lambda:True,100),10)
    finally:cr._bypass.reset(token)
    assert ends==[10,10,10,10]


def test_standalone_budget_includes_snapshot_and_nested_selector(monkeypatch):
    req,pool=tied_pool();seen=[];real=cr.owned_problem
    def captured(problem,deadline=None):
        assert deadline is not None and deadline==cr.current().deadline
        seen.append(deadline)
        return real(problem,deadline)
    monkeypatch.setattr(cr,'owned_problem',captured)
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    cp.pick_candidates(pool,req.vehicle,req)
    assert seen and len(set(seen))==1
