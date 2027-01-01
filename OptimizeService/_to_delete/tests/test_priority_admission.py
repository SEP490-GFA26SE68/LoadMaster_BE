"""Conservative priority admission: synthetic candidate pools, real hard validation."""
import copy
from dataclasses import replace
import pytest
from app.config.settings import settings
from app.dto.optimization.engine.problem_request import PackageData,ProblemRequest,VehicleData,StopData
from app.dto.optimization.engine.engine_response import PlacementData
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize import candidate_plans as cp,plan_score


def package(key,priority=None,**kw):
    data=dict(id=key,l=100,w=100,h=50,weight=20,priority=priority,allowed_rotations=[0],max_stack_weight_kg=1000,top_load_capacity_kg_m2=10000)
    data.update(kw);return PackageData(**data)


def problem(packages,L=200,W=100,H=50,capacity=20):
    return ProblemRequest(vehicle=VehicleData(inner_l=L,inner_w=W,inner_h=H,max_payload_kg=capacity,door_w=W,door_h=H,
        front_axle_x=0,rear_axle_x=L,front_axle_limit_kg=10000,rear_axle_limit_kg=10000,
        empty_front_axle_load_kg=1000,empty_rear_axle_load_kg=1000,max_cog_offset_ratio=.5),packages=packages,seed=4242,time_limit_sec=5)


def placement(key,x=0,y=0,z=0,l=100,w=100,h=50):
    return PlacementData(package_id=key,x=x,y=y,z=z,packed_l=l,packed_w=w,packed_h=h)


def evaluated(req,pls):
    result,reason=OptimizationClient().evaluate_fixed_layout(req,pls,'SYNTHETIC')
    assert result is not None,reason
    return result


def pair(low=1,high=5):
    req=problem([package('low',low),package('high',high)])
    return req,[evaluated(req,[placement('low')]),evaluated(req,[placement('high')])]


def ids(result):return {str(p.package_id) for p in result.placements}


@pytest.fixture(autouse=True)
def synthetic_flags(monkeypatch):
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',False)
    monkeypatch.setattr(settings,'PLAN_SCORE_J',False)


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('count_first',[False,True])
@pytest.mark.parametrize('low,high',[(1,5),(2,5),(3,4)])
def test_actual_final_selection_promotes_ordinal_priority(monkeypatch,j,count_first,low,high):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    monkeypatch.setattr(plan_score,'pack_count_first',lambda:count_first)
    req,pool=pair(low,high);before=copy.deepcopy((req,pool))
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert ids(chosen[0].result)=={'high'}
    assert [c.label for c in chosen]==['A','B','C']
    for c in chosen:
        assert len(c.result.placements)==1
        assert c.result.metrics.volume_utilization==pool[0].metrics.volume_utilization
        assert c.result.metrics.weight_utilization==pool[0].metrics.weight_utilization
    if j:
        assert ids(chosen[1].result)=={'low'}
        assert chosen[0].duplicate_of is None and chosen[1].duplicate_of is None
        assert chosen[2].duplicate_of=='A'
        for c in chosen:
            expected=plan_score.score(req,c.result.placements,plan_score.profiles()[c.label])
            assert c.result.plan_score.j==expected.j
            if c.result.plan_score.best_label:
                holder=next(x for x in chosen if x.label==c.result.plan_score.best_label)
                assert c.result.plan_score.best_j==plan_score.score(req,holder.result.placements,plan_score.profiles()[c.label]).j
        if low==1:
            assert chosen[0].result.plan_score.j<plan_score.score(req,pool[0].placements,plan_score.profiles()['A']).j
            assert chosen[0].result.plan_score.best_label=='B'
    else:assert all(ids(c.result)=={'high'} for c in chosen)
    assert chosen==cp.pick_candidates(pool,req.vehicle,req)
    assert (req,pool)==before


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('levels',[(None,0),(0,0),(3,3)])
def test_no_improvement_preserves_diversity_and_metadata(monkeypatch,j,levels):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,pool=pair(*levels);chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert ids(chosen[0].result)=={'low'}
    if j:
        assert ids(chosen[1].result)=={'high'}
        assert chosen[1].result.plan_score.best_label=='A'
        assert chosen[2].duplicate_of=='A'
    else:assert all(c.result is pool[0] for c in chosen)


@pytest.mark.parametrize('j',[False,True])
def test_one_candidate_and_missing_high_candidate_stable(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,pool=pair();chosen=cp.pick_candidates(pool[:1],req.vehicle,req)
    assert all(ids(c.result)=={'low'} for c in chosen)
    if j:assert [c.duplicate_of for c in chosen]==[None,'A','A']


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('n',[3,6])
@pytest.mark.parametrize('count_first',[False,True])
def test_ordinal_cannot_trade_away_count(monkeypatch,j,n,count_first):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    monkeypatch.setattr(plan_score,'pack_count_first',lambda:count_first)
    req=problem([package('high',5,l=n*100,weight=n*20)]+[package(str(i),1) for i in range(n)],L=n*100,capacity=n*20)
    pool=[evaluated(req,[placement(str(i),x=i*100) for i in range(n)]),evaluated(req,[placement('high',l=n*100)])]
    assert ids(cp.pick_candidates(pool,req.vehicle,req)[0].result)=={str(i) for i in range(n)}


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('change',['volume','weight','raw_volume','raw_weight','non_s6'])
def test_no_loss_of_conservation_or_non_s6(monkeypatch,j,change):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req=problem([package('low',1),package('high',5)],W=200)
    low=placement('low',y=50);high=placement('high',y=50)
    if change=='volume':req.packages[1].h=25;high.packed_h=25
    elif change=='weight':req.packages[1].weight=19
    elif change=='raw_volume':req.packages[1].h=50-1e-10;high.packed_h=req.packages[1].h
    elif change=='raw_weight':req.packages[1].weight=20-1e-10
    else:high.y=0
    pool=[evaluated(req,[low]),evaluated(req,[high])]
    expected={'high'} if change=='non_s6' and not j else {'low'}
    assert ids(cp.pick_candidates(pool,req.vehicle,req)[0].result)==expected


@pytest.mark.parametrize('code',['S1','S2','S3','S4','S5'])
def test_non_s6_equivalence_checks_individual_weighted_components(code):
    from app.service.optimize.priority_admission import non_s6_key
    req,pool=pair();profile=plan_score.profiles()['B']
    score=plan_score.score(req,pool[0].placements,profile)
    values=dict(score.values);values[code]+=1e-10
    assert non_s6_key(score)!=non_s6_key(replace(score,values=values))
    values=dict(score.values);values['S6']+=.25
    assert non_s6_key(score)==non_s6_key(replace(score,values=values))


def test_zero_weight_component_is_not_a_new_objective():
    from app.service.optimize.priority_admission import non_s6_key
    req,pool=pair();score=plan_score.score(req,pool[0].placements,plan_score.profiles()['A'])
    assert score.profile.weights[3]==0
    values=dict(score.values);values['S4']+=.1
    assert non_s6_key(score)==non_s6_key(replace(score,values=values))


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('bad',['size','rotation','stackable','top_load','layers','pressure','support','axle','cog','lifo'])
def test_invalid_high_priority_is_never_promoted(monkeypatch,j,bad):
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
    assert ids(cp.pick_candidates(pool,req.vehicle,req)[0].result)==baseline_ids


@pytest.mark.parametrize('v2',[False,True])
def test_priority_does_not_change_mustload_policy(monkeypatch,v2):
    req,pool=pair(0,5);req.packages[0].must_load=True
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',v2)
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert ids(chosen[0].result)==({'low'} if v2 else {'high'})


def test_ordinal_is_not_total_priority():
    from app.service.optimize.priority_admission import severity
    req=problem([package('a',5),package('b',4),package('c',2)],capacity=40)
    assert severity(req,[placement('a')])>severity(req,[placement('b'),placement('c')])
    assert severity(req,[placement('a')])==(1,0,0,0,0)


@pytest.mark.parametrize('j',[False,True])
def test_admission_freezes_ids_before_unchanged_fragility(monkeypatch,j):
    from app.service.optimize.fragility_preference import TieBreaker,exposure
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req=problem([package('l0',1),package('l1',1),package('h0',5,fragility_level=5),package('h1',0)],H=100,capacity=40)
    pool=[evaluated(req,[placement('l0'),placement('l1',z=50)]),
          evaluated(req,[placement('h0'),placement('h1',z=50)]),
          evaluated(req,[placement('h1'),placement('h0',z=50)])]
    original=TieBreaker.diverse
    frozen=[]
    def checked(self,chosen,ranks,best,keys):
        before={l:ids(self.layouts[i]) for l,i in chosen.items()}
        out=original(self,chosen,ranks,best,keys)
        assert before=={l:ids(self.layouts[i]) for l,i in out.items()}
        frozen.append(before)
        return out
    monkeypatch.setattr(TieBreaker,'diverse',checked)
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert ids(chosen[0].result)=={'h0','h1'}
    assert exposure(req,chosen[0].result.placements)==0
    if j:
        assert frozen and frozen[0]['A']=={'h0','h1'}
        assert len({cp._layout_key(c.result) for c in chosen})==3
        for c in chosen:
            if c.result.plan_score.best_label:
                holder=next(x for x in chosen if x.label==c.result.plan_score.best_label)
                assert c.result.plan_score.best_j==plan_score.score(req,holder.result.placements,plan_score.profiles()[c.label]).j


def test_same_set_still_uses_s6_placement_preference(monkeypatch):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req=problem([package('high',5),package('low',0)],L=400,capacity=40)
    pool=[evaluated(req,[placement('high'),placement('low',x=300)]),
          evaluated(req,[placement('low'),placement('high',x=300)])]
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert chosen[0].result.placements==pool[1].placements
    assert plan_score.score(req,pool[1].placements).j>plan_score.score(req,pool[0].placements).j


def test_individual_non_s6_values_cannot_cancel_each_other():
    from app.service.optimize.priority_admission import non_s6_key
    req,pool=pair();score=plan_score.score(req,pool[0].placements,plan_score.profiles()['B'])
    values=dict(score.values);values['S1']+=.001;values['S2']-=.001
    changed=replace(score,values=values)
    assert score.profile.weights[0]==score.profile.weights[1]
    assert changed.j==score.j
    assert non_s6_key(score)!=non_s6_key(changed)


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('field',['volume_utilization','weight_utilization'])
def test_reported_utilization_also_must_match(monkeypatch,j,field):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req,pool=pair();setattr(pool[1].metrics,field,getattr(pool[1].metrics,field)-1e-10)
    assert ids(cp.pick_candidates(pool,req.vehicle,req)[0].result)=={'low'}


def test_no_improvement_does_not_run_priority_validation(monkeypatch):
    from app.service.optimize.priority_admission import PriorityAdmission
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req,pool=pair(3,3)
    def unexpected(*args):raise AssertionError('No-improvement must not validate again')
    monkeypatch.setattr(PriorityAdmission,'valid',unexpected)
    assert ids(cp.pick_candidates(pool,req.vehicle,req)[0].result)=={'low'}


def test_unrepresented_raw_j_best_has_no_false_owner(monkeypatch):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',True)
    req=problem([package('low',1),package('h0',5),package('h1',5),package('h2',5)])
    pool=[evaluated(req,[placement(i)]) for i in ['low','h0','h1','h2']]
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    # Promotion changes only conservative equivalent sets; duplicate topology stays two groups.
    assert ids(chosen[0].result)!= {'low'}
    for c in chosen:
        data=c.result.plan_score
        if data.best_label:
            owner=next(x for x in chosen if x.label==data.best_label)
            assert data.best_j==plan_score.score(req,owner.result.placements,plan_score.profiles()[c.label]).j
        elif all(ids(x.result)!= {'low'} for x in chosen):
            assert data.best_j==plan_score.score(req,pool[0].placements,plan_score.profiles()[c.label]).j


@pytest.mark.parametrize('v2',[False,True])
def test_infeasible_multiple_must_uses_existing_solver_policy(monkeypatch,v2):
    req=problem([package('low',0,must_load=True),package('high',5,must_load=True)])
    req.algorithm_name='BASIC'
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',v2)
    monkeypatch.setattr(settings,'OPTIMIZATION_LMAI_BUILDER_ENABLED',False)
    result=OptimizationClient().solve_candidates(req)
    assert len(result.placements)==(0 if v2 else 1)


@pytest.mark.parametrize('j',[False,True])
def test_support_ratio_failure_cannot_be_promoted(monkeypatch,j):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    req=problem([package('l0',1),package('l1',1),package('h0',5),package('h1',5)],L=300,H=100,capacity=40)
    pool=[evaluated(req,[placement('l0',x=100),placement('l1',x=100,z=50)]),
          evaluated(req,[placement('h0',x=100),placement('h1',x=100,z=50)])]
    req.packages[3].min_support_ratio=.9
    pool[1].placements[1].x=120
    monkeypatch.setattr(settings,'PHYSICS_RULES_V2',True)
    assert ids(cp.pick_candidates(pool,req.vehicle,req)[0].result)=={'l0','l1'}


@pytest.mark.parametrize('j',[False,True])
@pytest.mark.parametrize('count_first',[False,True])
def test_actual_ordinal_promotion_can_reduce_total_served_priority(monkeypatch,j,count_first):
    monkeypatch.setattr(settings,'PLAN_SCORE_J',j)
    monkeypatch.setattr(plan_score,'pack_count_first',lambda:count_first)
    req=problem([package('m4',4),package('m2',2),package('h5',5),package('zero',0)],H=100,capacity=40)
    pool=[evaluated(req,[placement('m4'),placement('m2',z=50)]),
          evaluated(req,[placement('h5'),placement('zero',z=50)])]
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert ids(chosen[0].result)=={'h5','zero'}
    pk={p.id:p for p in req.packages}
    assert sum(pk[i].priority or 0 for i in ids(chosen[0].result))==5
    assert sum(pk[i].priority or 0 for i in ids(pool[0]))==6


def test_non_s6_computed_status_is_part_of_equivalence():
    from app.service.optimize.priority_admission import non_s6_key
    req,pool=pair();score=plan_score.score(req,pool[0].placements,plan_score.profiles()['B'])
    computed=dict(score.computed);computed['S3']=not computed['S3']
    assert non_s6_key(score)!=non_s6_key(replace(score,computed=computed))


@pytest.mark.parametrize('label',['B','C'])
def test_legacy_specific_full_key_cannot_be_traded(label):
    req,pool=pair()
    if label=='B':pool[1].metrics.front_axle_load+=10
    else:pool[1].metrics.rehandling_count=1
    chosen=cp.pick_candidates(pool,req.vehicle,req)
    assert ids(next(c.result for c in chosen if c.label==label))=={'low'}
    # Legacy A has no axle/rehandling soft objective once hard-valid.
    assert ids(chosen[0].result)=={'high'}
