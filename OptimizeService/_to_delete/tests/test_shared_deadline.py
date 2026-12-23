"""Shared monotonic budget: synthetic fixtures, deterministic fake clocks, no network/model."""
import copy,time,math
from concurrent.futures import Future
import pytest
from app.config.settings import settings
from app.service.optimize import candidate_plans as cp,plan_score,lmai_builder as LB,parallel_pool
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.fragility_preference import TieBreaker
from tests.test_priority_admission import pair,ids

class Clock:
    now=0.
    def __call__(self):return self.now

@pytest.fixture
def clock(monkeypatch):
    c=Clock();monkeypatch.setattr(time,'monotonic',c);return c

@pytest.fixture(autouse=True)
def flags(monkeypatch):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',False)
    monkeypatch.setattr(settings,'PLAN_SCORE_J',False)
    monkeypatch.setattr(settings,'OPTIMIZATION_PARALLEL_WORKERS',0)

def test_explicit_deadline_is_not_renewed(clock):
    req,_=pair();clock.now=4.
    assert TieBreaker([],req,deadline=5.).deadline==5.

def test_priority_and_fragility_share_original_deadline(monkeypatch,clock):
    from app.service.optimize.priority_admission import PriorityAdmission
    req,pool=pair();seen=[];real=PriorityAdmission.__init__
    def spy(self,layouts,problem,deadline):
        seen.append(deadline);real(self,layouts,problem,deadline)
    monkeypatch.setattr(PriorityAdmission,'__init__',spy)
    clock.now=4.;cp.pick_candidates(pool,req.vehicle,req,deadline=5.)
    assert seen==[5.]

@pytest.mark.parametrize('j',[False,True])
def test_expired_selector_returns_complete_incumbent(monkeypatch,clock,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,pool=pair();incumbent=cp.pick_candidates(pool[:1],req.vehicle,req)
    clock.now=10.
    assert cp.pick_candidates(pool,req.vehicle,req,deadline=9.,incumbent=incumbent)==incumbent
    assert [x.label for x in incumbent]==['A','B','C']

def test_baseline_scoring_timeout_does_not_publish_partial_labels(monkeypatch,clock):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req,pool=pair();inc=cp.pick_candidates(pool[:1],req.vehicle,req);real=plan_score.score;calls=[]
    def slow(*a,**k):
        value=real(*a,**k);calls.append(1);clock.now=10.;return value
    monkeypatch.setattr(plan_score,'score',slow)
    out=cp.pick_candidates(pool,req.vehicle,req,deadline=5.,incumbent=inc)
    assert out==inc and len(calls)==1

def test_admission_timeout_keeps_original_assignment_and_metadata(monkeypatch,clock):
    from app.ml.lmai.deadline import BudgetExpired
    from app.service.optimize.priority_admission import PriorityAdmission
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req,pool=pair()
    monkeypatch.setattr(PriorityAdmission,'diverse',lambda *a,**k: (_ for _ in ()).throw(BudgetExpired()))
    out=cp.pick_candidates(pool,req.vehicle,req,deadline=5.)
    assert ids(out[0].result)=={'low'} and ids(out[1].result)=={'high'}
    assert out[1].result.plan_score.best_label=='A' and out[2].duplicate_of=='A'

def test_fragility_timeout_keeps_fully_admitted_assignment(monkeypatch,clock):
    from app.ml.lmai.deadline import BudgetExpired
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req,pool=pair();expected=cp.pick_candidates(pool,req.vehicle,req)
    monkeypatch.setattr(TieBreaker,'diverse',lambda *a,**k: (_ for _ in ()).throw(BudgetExpired()))
    actual=cp.pick_candidates(pool,req.vehicle,req,deadline=5.)
    assert actual==expected

@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('count_first',[False,True])
def test_no_timeout_preserves_standalone_semantics(monkeypatch,clock,j,count_first):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j);monkeypatch.setattr(plan_score,'pack_count_first',lambda:count_first)
    req,pool=pair();before=copy.deepcopy((req,pool))
    assert cp.pick_candidates(pool,req.vehicle,req,deadline=1000.)==cp.pick_candidates(pool,req.vehicle,req)
    assert (req,pool)==before

@pytest.mark.parametrize('kind',['null','equal'])
def test_no_preference_fast_path(monkeypatch,clock,kind):
    req,pool=pair(None,0) if kind=='null' else pair(3,3)
    assert cp.pick_candidates(pool,req.vehicle,req,deadline=5.)==cp.pick_candidates(pool,req.vehicle,req)

def test_generation_cancels_before_construction(clock):
    from app.ml.lmai.deadline import BudgetExpired
    from app.ml.lmai.problem import Problem
    from app.ml.lmai.packer import Packer
    req,_=pair();clock.now=10.
    with pytest.raises(BudgetExpired):Packer(Problem.from_request(req.model_dump(mode='json')),deadline=9.)

def test_feasible_positions_checks_before_mutation(clock):
    from app.ml.lmai.deadline import BudgetExpired
    from app.ml.lmai.problem import Problem
    from app.ml.lmai.packer import Packer
    req,_=pair();pk=Packer(Problem.from_request(req.model_dump(mode='json')),deadline=5.)
    n=pk.state.n;clock.now=10.
    with pytest.raises(BudgetExpired):pk.apply(0)
    assert pk.state.n==n

def test_finish_does_not_publish_late_verdict(monkeypatch,clock):
    from app.ml.lmai.deadline import BudgetExpired
    from app.ml.lmai.problem import Problem
    from app.ml.lmai.packer import Packer
    from app.ml.lmai import result as R
    req,_=pair();lm=Problem.from_request(req.model_dump(mode='json'));pk=Packer(lm);pk.apply(0)
    real=R.final_checks
    def late(*a,**k):
        result=real(*a,**k);clock.now=10.;return result
    monkeypatch.setattr(R,'final_checks',late)
    with pytest.raises(BudgetExpired):R.finish(lm,pk,'TEST',0.,deadline=5.)

def test_service_validation_discards_late_candidate(monkeypatch,clock):
    from app.service.optimize.constraint_engine import ConstraintEngine
    req,pool=pair();real=ConstraintEngine.check_all
    def late(*a,**k):
        result=real(*a,**k);clock.now=10.;return result
    monkeypatch.setattr(ConstraintEngine,'check_all',late)
    out,reason=OptimizationClient().evaluate_fixed_layout(req,pool[0].placements,'TEST',deadline=5.)
    assert out is None and reason=='OPTIMIZATION_TIME_LIMIT_REACHED'

def test_builder_retains_valid_first_result_when_next_expires(monkeypatch,clock):
    req,_=pair();real=LB._build;calls=[]
    def late(lm,name):
        result=real(lm,name);calls.append(name)
        if len(calls)==2:clock.now=10.
        return result
    monkeypatch.setattr(LB,'_build',late)
    built=LB.build_layouts(req,OptimizationClient(),5.)
    assert len(built.layouts)==1 and ids(built.layouts[0])=={'low'}
    assert 'TIME_LIMIT' in built.rejected.values()

def test_worker_expired_relative_budget_does_not_construct():
    from app.ml.lmai.deadline import BudgetExpired
    from app.ml.lmai.problem import Problem
    from app.ml.lmai_worker import build_timed
    req,_=pair();lm=Problem.from_request(req.model_dump(mode='json'))
    with pytest.raises(BudgetExpired):build_timed(lm,'EP-DBLF',seconds=0.,submitted_wall=time.time())

def test_running_future_is_late_discard_not_cancelled(caplog):
    f=Future();f.set_running_or_notify_cancel()
    got,failed=parallel_pool.gather({'one':f},time.monotonic()-1,'TEST')
    assert not got and not failed and f.running()
    assert 'late_result_discarded_running' in caplog.text
    f.set_result('late')

def test_other_jobs_are_not_cancelled():
    one=Future();one.set_running_or_notify_cancel();two=Future();two.set_result('other-job')
    assert parallel_pool.gather({'one':one},time.monotonic()-1,'ONE')==({},[])
    assert parallel_pool.gather({'two':two},time.monotonic()+5,'TWO')==({'two':'other-job'},[])
    assert one.running();one.set_result(None)

def test_scoped_deadlines_do_not_leak_between_jobs(clock):
    from app.ml.lmai.deadline import budget,current,BudgetExpired
    assert current() is None
    with budget(5.):
        assert current()==5.
        with pytest.raises(BudgetExpired):
            with budget(-1.):pass
        assert current()==5.
    assert current() is None

def test_timeout_during_priority_candidate_scan_is_atomic(monkeypatch,clock):
    from app.service.optimize.priority_admission import PriorityAdmission
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req,pool=pair();real=PriorityAdmission.equivalent;calls=[]
    def expire(self,*args):
        answer=real(self,*args);calls.append(1)
        if len(calls)==2:clock.now=10.
        return answer
    monkeypatch.setattr(PriorityAdmission,'equivalent',expire)
    out=cp.pick_candidates(pool,req.vehicle,req,deadline=5.)
    assert ids(out[0].result)=={'low'} and ids(out[1].result)=={'high'}
    assert out[1].result.plan_score.best_label=='A' and out[2].duplicate_of=='A'


def test_timeout_inside_priority_joint_matching_is_atomic(monkeypatch,clock):
    import sys
    from app.service.optimize import priority_admission as PA
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req,pool=pair();real=PA.check;entered=[]
    def expire(deadline=None):
        if sys._getframe(1).f_code.co_name=='assign':
            entered.append(1)
            if len(entered)==2:clock.now=10.
        return real(deadline)
    monkeypatch.setattr(PA,'check',expire)
    out=cp.pick_candidates(pool,req.vehicle,req,deadline=5.)
    assert len(entered)==2 and ids(out[0].result)=={'low'}
    assert ids(out[1].result)=={'high'} and out[1].result.plan_score.best_label=='A'


def test_orchestrator_passes_original_remaining_budget(monkeypatch,clock):
    from app.service.optimize import optimization_client as OC
    req,pool=pair();seen=[];real=OC.pick_candidates
    monkeypatch.setattr(settings,'OPTIMIZATION_LMAI_BUILDER_ENABLED',True)
    def built(*args):
        clock.now=4.
        return LB.LmaiBuild(layouts=pool[:1],ep_runs=[('DEEP_FIRST',pool[0])])
    def selected(*args,**kw):
        seen.append((kw['deadline'],clock.now));return real(*args,**kw)
    monkeypatch.setattr(LB,'build_layouts',built);monkeypatch.setattr(OC,'pick_candidates',selected)
    out=OptimizationClient().solve_candidates(req)
    assert seen==[(5.,4.)] and ids(out)=={'low'}


def test_builder_discards_service_result_that_returns_late(monkeypatch,clock):
    req,_=pair();req.vehicle.inner_l=300;req.vehicle.rear_axle_x=300
    client=OptimizationClient();real=client.evaluate_fixed_layout;calls=[]
    def late(*a,**kw):
        result=real(*a,**kw);calls.append(1)
        if len(calls)==2:clock.now=10.
        return result
    monkeypatch.setattr(client,'evaluate_fixed_layout',late)
    built=LB.build_layouts(req,client,5.)
    assert len(calls)==2
    assert len(built.layouts)==1 and ids(built.layouts[0])=={'low'}
    assert 'TIME_LIMIT' in built.rejected.values()


def test_service_discards_metrics_that_complete_late(monkeypatch,clock):
    req,pool=pair();real=OptimizationClient._plan_metrics
    def late(*a,**kw):
        result=real(*a,**kw);clock.now=10.;return result
    monkeypatch.setattr(OptimizationClient,'_plan_metrics',staticmethod(late))
    result,reason=OptimizationClient().evaluate_fixed_layout(req,pool[0].placements,'TEST',deadline=5.)
    assert result is None and reason=='OPTIMIZATION_TIME_LIMIT_REACHED'


def test_concurrent_context_budgets_are_job_local(clock):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Barrier
    from app.ml.lmai.deadline import budget,current
    barrier=Barrier(2)
    def job(end):
        with budget(end):
            barrier.wait(timeout=5);value=current()
        assert current() is None
        return value
    with ThreadPoolExecutor(max_workers=2) as pool:
        a=pool.submit(job,5.);b=pool.submit(job,7.)
        assert [a.result(),b.result()]==[5.,7.]
    assert current() is None


def test_construction_seed_and_rng_calls_unchanged_without_timeout(monkeypatch,clock):
    import numpy as np
    from app.ml.lmai.deadline import budget
    from app.ml.lmai.problem import Problem
    from app.ml.lmai_worker import build
    req,_=pair();lm=Problem.from_request(req.model_dump(mode='json'));real=np.random.default_rng;calls=[]
    def rng(*args,**kw):
        calls.append((args,kw));return real(*args,**kw)
    monkeypatch.setattr(np.random,'default_rng',rng)
    before=build(lm,'H4-0');baseline_calls=list(calls);calls.clear()
    with budget(5.):after=build(lm,'H4-0')
    assert before.placements==after.placements and before.verdict==after.verdict
    assert baseline_calls==calls


def test_expired_builder_does_not_start_first_build(monkeypatch,clock):
    req,_=pair();clock.now=10.
    def forbidden(*a,**k):raise AssertionError('must not construct after deadline')
    monkeypatch.setattr(LB,'_build',forbidden)
    result=LB.build_layouts(req,OptimizationClient(),5.)
    assert not result.layouts and result.rejected=={'BUDGET':'TIME_LIMIT'}


@pytest.mark.parametrize('tier',['PRO','ULTIMATE'])
def test_expired_orchestration_does_not_start_optional_search(monkeypatch,clock,tier):
    req,pool=pair();req.algorithm_name=tier
    monkeypatch.setattr(settings,'OPTIMIZATION_LMAI_BUILDER_ENABLED',True)
    def built(*a):
        clock.now=5.
        return LB.LmaiBuild(layouts=pool[:1],ep_runs=[('DEEP_FIRST',pool[0])])
    def forbidden(*a,**kw):raise AssertionError('optional search must not start after deadline')
    monkeypatch.setattr(LB,'build_layouts',built)
    monkeypatch.setattr(OptimizationClient,'_advanced_layouts',forbidden)
    result=OptimizationClient().solve_candidates(req)
    assert ids(result)=={'low'} and len(result.candidates)==3


def test_child_deadline_cannot_exceed_own_request_limit(monkeypatch,clock):
    from app.service.optimize import optimization_client as OC
    req,_=pair();seen=[]
    class Captured(Exception):pass
    def capture(problem,end):
        seen.append(end);raise Captured()
    monkeypatch.setattr(OC,'LoadBalanceSearch',capture)
    with pytest.raises(Captured):OptimizationClient().solve_in_process(req,job_deadline=100.)
    assert seen==[5.]


def test_future_completing_during_cancel_is_discarded_without_false_running_claim(caplog):
    class CompletedDuringCancel(Future):
        def cancel(self):
            self.set_result('late');return False
    f=CompletedDuringCancel();f.set_running_or_notify_cancel()
    assert parallel_pool.gather({'one':f},time.monotonic()-1,'RACE')==({},[])
    assert f.done() and not f.cancelled()
    assert 'late_result_discarded_not_cancelled' in caplog.text

def test_timeout_after_numpy_unit_discards_local_construction(monkeypatch,clock):
    from app.ml.lmai.deadline import BudgetExpired
    from app.ml.lmai.problem import Problem
    from app.ml.lmai.packer import Packer
    from app.ml.lmai.state import LoadState
    req,_=pair();req.vehicle.max_payload_kg=40
    original=copy.deepcopy(req);lm=Problem.from_request(req.model_dump(mode='json'));pk=Packer(lm,deadline=5.)
    real=LoadState._pair_masks;called=[]
    def late(*a,**kw):
        result=real(*a,**kw);called.append(1);clock.now=10.;return result
    monkeypatch.setattr(LoadState,'_pair_masks',late)
    with pytest.raises(BudgetExpired):pk.apply(0)
    assert called and req==original


def test_timeout_inside_unload_validation_is_not_a_lifo_failure(monkeypatch,clock):
    from app.ml.lmai.deadline import BudgetExpired
    from app.ml.lmai.problem import Problem
    from app.ml.lmai_worker import build
    from app.ml.lmai import validate as V
    req,_=pair();lm=Problem.from_request(req.model_dump(mode='json'));raw=build(lm,'EP-DBLF');real=V.supported;called=[]
    def late(*a,**kw):
        result=real(*a,**kw);called.append(1);clock.now=10.;return result
    monkeypatch.setattr(V,'supported',late)
    with pytest.raises(BudgetExpired):V.unload_check(lm,raw.placements,deadline=5.)
    assert called


def test_cooperative_worker_timeout_is_discarded_without_retry(caplog):
    from app.ml.lmai.deadline import BudgetExpired
    f=Future();f.set_exception(BudgetExpired())
    assert parallel_pool.gather({'one':f},time.monotonic()+5,'WORKER')==({},[])
    assert 'cooperative_timeout' in caplog.text
