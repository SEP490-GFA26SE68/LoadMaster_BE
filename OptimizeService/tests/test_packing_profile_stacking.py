"""Per-package top-load rules: synthetic DB, local EP and mocked HTTP only."""
import json
import time
from unittest.mock import AsyncMock, Mock

import httpx
import pytest
from pydantic import ValidationError

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import (
    CandidatePlanData, EngineOptimizationResponse, PlacementData,
)
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, VehicleData
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.load_balance_search import validate_plan
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_packing_profile_orientation import synthetic_five


def package(key, **overrides):
    data = dict(id=key, l=100, w=100, h=50, weight=20,
                allowed_rotations=[0], rotation_allowed=False,
                max_stack_weight_kg=1000, top_load_capacity_kg_m2=10000)
    data.update(overrides)
    return PackageData(**data)


def placement(key, x=150, z=0, width=100):
    return PlacementData(package_id=key, x=x, y=50, z=z,
                         packed_l=width, packed_w=100, packed_h=50)


def problem(packages):
    return ProblemRequest(vehicle=VehicleData(
        inner_l=600, inner_w=200, inner_h=200, max_payload_kg=10000,
        door_w=200, door_h=200, front_axle_x=0, rear_axle_x=400,
        front_axle_limit_kg=10000, rear_axle_limit_kg=10000,
        empty_front_axle_load_kg=1000, empty_rear_axle_load_kg=1000,
        max_cog_offset_ratio=.5), packages=packages, time_limit_sec=5)


@pytest.fixture(params=[False, True], ids=['legacy', 'physics-v2'])
def physics_mode(request, monkeypatch):
    monkeypatch.setattr(settings, 'PHYSICS_RULES_V2', request.param)
    monkeypatch.setattr(settings, 'PLAN_SCORE_J', False)
    return request.param


@pytest.mark.parametrize(
    'stackable,limit',
    [(None, None), (False, 0), (True, 17.25)]
)
def test_db_builder_preserves_nullable_profile_and_existing_inputs(
    synthetic_five, stackable, limit
):
    from app.entity.trip_model import CargoPackagePackingProfile

    runner, db = synthetic_five

    before = runner.build_problem_request(
        'synthetic-only', db
    )

    profile = db.query(
        CargoPackagePackingProfile
    ).filter_by(package_id=1).one()

    profile.stackable = stackable
    profile.max_top_load_kg = limit
    db.commit()

    after = runner.build_problem_request(
        'synthetic-only', db
    )

    built = after.packages[0].model_dump()
    original = before.packages[0].model_dump()

    # Explicit profile fields must remain unchanged.
    assert built['stackable'] is stackable
    assert built['max_top_load_kg'] == limit

    # Effective stacking and pressure limits.
    if stackable is False:
        assert built['max_stack_weight_kg'] == 0.0
        assert built['top_load_capacity_kg_m2'] == 0.0

    elif limit is not None:
        assert built['max_stack_weight_kg'] == limit
        assert (
            built['top_load_capacity_kg_m2']
            == original['top_load_capacity_kg_m2']
        )

    else:
        assert (
            built['max_stack_weight_kg']
            == original['max_stack_weight_kg']
        )
        assert (
            built['top_load_capacity_kg_m2']
            == original['top_load_capacity_kg_m2']
        )

    # All unrelated solver inputs must remain unchanged.
    changed_fields = {
        'stackable',
        'max_top_load_kg',
        'max_stack_weight_kg',
        'top_load_capacity_kg_m2',
    }

    assert {
        k: v for k, v in built.items()
        if k not in changed_fields
    } == {
        k: v for k, v in original.items()
        if k not in changed_fields
    }

    # Other packages must remain completely unchanged.
    assert [
        p.model_dump() for p in after.packages[1:]
    ] == [
        p.model_dump() for p in before.packages[1:]
    ]

def test_missing_profile_keeps_both_fields_null(synthetic_five):
    from app.entity.trip_model import CargoPackagePackingProfile
    runner, db = synthetic_five
    db.delete(db.query(CargoPackagePackingProfile).filter_by(package_id=1).one())
    db.commit()
    built = runner.build_problem_request('synthetic-only', db).packages[0].model_dump()
    assert built['stackable'] is None
    assert built['max_top_load_kg'] is None


@pytest.mark.parametrize('limit', [-1, float('inf'), float('-inf'), float('nan')])
def test_invalid_explicit_kg_limit_rejected_at_request_boundary(limit):
    with pytest.raises(ValidationError):
        package('bottom', max_top_load_kg=limit)


@pytest.mark.parametrize('stackable,allowed', [(None, True), (False, False), (True, True)])
def test_stackable_only_controls_receiving_a_top_contact(physics_mode, stackable, allowed):
    packages = {'bottom': package('bottom', stackable=stackable), 'top': package('top')}
    result = ConstraintEngine.check_stacking(placement('top', z=50), [placement('bottom')], packages)
    assert result.passed is allowed
    if not allowed:
        assert result.violation_code == 'PACKAGE_NOT_STACKABLE'


def test_nonstackable_can_be_on_top_and_next_to_another_package(physics_mode):
    packages = {'bottom': package('bottom'), 'top': package('top', stackable=False, max_top_load_kg=0)}
    assert ConstraintEngine.check_stacking(placement('top', z=50), [placement('bottom')], packages).passed
    assert ConstraintEngine.check_stacking(placement('top', x=250), [placement('bottom')], packages).passed


@pytest.mark.parametrize('limit,allowed', [(None, True), (0, False), (19, False), (20, True), (21, True)])
def test_top_load_kg_is_absolute_received_load_not_self_weight(physics_mode, limit, allowed):
    packages = {'bottom': package('bottom', weight=500, max_top_load_kg=limit), 'top': package('top')}
    result = ConstraintEngine.check_stacking(placement('top', z=50), [placement('bottom')], packages)
    assert result.passed is allowed
    if not allowed:
        assert result.violation_code == 'PACKAGE_TOP_LOAD_EXCEEDED'


def test_zero_limit_allows_unloaded_package_and_overrides_stackable_true(physics_mode):
    packages = {'bottom': package('bottom', stackable=True, max_top_load_kg=0), 'top': package('top')}
    assert ConstraintEngine.check_stacking(placement('bottom'), [], packages).passed
    assert not ConstraintEngine.check_stacking(placement('top', z=50), [placement('bottom')], packages).passed


@pytest.mark.parametrize('limit,allowed', [(69, False), (70, True)])
def test_kg_limit_includes_load_transmitted_through_multiple_layers(physics_mode, limit, allowed):
    packages = {'bottom': package('bottom', max_top_load_kg=limit),
                'middle': package('middle', weight=30), 'top': package('top', weight=40)}
    result = ConstraintEngine.check_stacking(placement('top', z=100),
                                            [placement('bottom'), placement('middle', z=50)], packages)
    assert result.passed is allowed
    if not allowed:
        assert result.violation_code == 'PACKAGE_TOP_LOAD_EXCEEDED'


@pytest.mark.parametrize('limit,allowed', [(69, False), (70, True)])
def test_split_contact_uses_existing_area_weighted_load_transfer(physics_mode, limit, allowed):
    packages = {'left': package('left', l=70, max_top_load_kg=limit),
                'right': package('right', l=30, max_top_load_kg=30), 'top': package('top', weight=100)}
    result = ConstraintEngine.check_stacking(placement('top', z=50),
        [placement('left', width=70), placement('right', x=220, width=30)], packages)
    assert result.passed is allowed
    if not allowed:
        assert result.violation_code == 'PACKAGE_TOP_LOAD_EXCEEDED'


def test_false_blocks_even_partial_contact(physics_mode):
    packages = {'left': package('left', l=70), 'right': package('right', l=30, stackable=False),
                'top': package('top', weight=100)}
    result = ConstraintEngine.check_stacking(placement('top', z=50),
        [placement('left', width=70), placement('right', x=220, width=30)], packages)
    assert not result.passed
    assert result.violation_code == 'PACKAGE_NOT_STACKABLE'


@pytest.mark.parametrize('stackable,limit', [(None, None), (True, 1000)])
def test_profile_never_relaxes_existing_capacity_or_unknown_fallback(physics_mode, stackable, limit):
    for legacy_limit in (None, 0, 10):
        bottom = package('bottom', stackable=stackable, max_top_load_kg=limit,
                         max_stack_weight_kg=legacy_limit,
                         top_load_capacity_kg_m2=None if legacy_limit is None else 0)
        result = ConstraintEngine.check_stacking(placement('top', z=50), [placement('bottom')],
                                                 {'bottom': bottom, 'top': package('top')})
        assert not result.passed
        assert result.violation_code in {'STACKING_WEIGHT_EXCEEDED', 'STACK_PRESSURE_EXCEEDED'}


@pytest.mark.parametrize('rule,code', [({'stackable': False}, 'PACKAGE_NOT_STACKABLE'),
                                     ({'max_top_load_kg': 19}, 'PACKAGE_TOP_LOAD_EXCEEDED')])
@pytest.mark.parametrize('target', ['top-level', 'A', 'B', 'C'])
def test_remote_postvalidation_rejects_violation_in_every_candidate(physics_mode, rule, code, target):
    request = problem([package('bottom', **rule), package('top')])
    safe = EngineOptimizationResponse(placements=[placement('bottom'), placement('top', x=250)])
    result = safe.model_copy(deep=True)
    result.candidates = [CandidatePlanData(label=label, objective='MAX_VOLUME', result=safe.model_copy(deep=True))
                         for label in 'ABC']
    bad = result if target == 'top-level' else next(c.result for c in result.candidates if c.label == target)
    bad.placements = [placement('bottom'), placement('top', z=50)]
    with pytest.raises(ValueError, match=code):
        OptimizationClient._validated_remote(request, result)


@pytest.mark.asyncio
@pytest.mark.parametrize('violating', [False, True])
async def test_mock_http_receives_profile_fields_and_cannot_bypass_postcheck(physics_mode, violating):
    request = problem([package('bottom', stackable=False, max_top_load_kg=0), package('top')])
    response = EngineOptimizationResponse(placements=[placement('bottom'),
        placement('top', z=50) if violating else placement('top', x=250)])
    captured = []
    def handler(http_request):
        captured.append(json.loads(http_request.content))
        return httpx.Response(200, json=response.model_dump(mode='json'))
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        client = OptimizationClient(engine_url='https://synthetic-engine.invalid', http_client=http,
                                    token_provider=Mock(get_service_token=AsyncMock(return_value='synthetic-only')))
        if violating:
            with pytest.raises(ValueError, match='PACKAGE_NOT_STACKABLE'):
                await client.solve(request)
        else:
            result = await client.solve(request)
            assert result.model_dump() == response.model_dump()
    assert len(captured) == 1
    bottom = captured[0]['packages'][0]
    assert bottom['stackable'] is False
    assert bottom['max_top_load_kg'] == 0
    assert captured[0]['packages'][1]['stackable'] is None
    assert captured[0]['packages'][1]['max_top_load_kg'] is None


@pytest.mark.parametrize('rule,expected', [({}, 2), ({'stackable': True}, 2),
    ({'stackable': False}, 1), ({'max_top_load_kg': 0}, 1),
    ({'max_top_load_kg': 19}, 1), ({'max_top_load_kg': 20}, 2)])
def test_local_ep_solver_and_full_plan_validation_agree(physics_mode, rule, expected):
    # A single floor slot forces the second box to use the first as support.
    request = problem([package('bottom', l=100, **rule), package('top', l=100)])
    request.vehicle.inner_l = 100
    request.vehicle.inner_w = 100
    request.vehicle.inner_h = 100
    request.vehicle.door_w = 100
    request.vehicle.door_h = 100
    request.vehicle.max_cog_offset_ratio = .5
    request.vehicle.front_axle_x = 0
    request.vehicle.rear_axle_x = 100
    client = OptimizationClient()
    result = client.solve_in_process(request, order=['bottom', 'top'], use_lumo_scorer=False, quiet=True)
    assert len(result.placements) == expected, result.model_dump()
    ids = [str(p.package_id) for p in result.placements] + [str(p.package_id) for p in result.unplaced]
    assert sorted(ids) == ['bottom', 'top']
    metadata = {str(p.id): p for p in request.packages}
    assert validate_plan(result.placements, request.vehicle, metadata, time.monotonic() + 3) == []
    OptimizationClient._validated_remote(request, result)



def test_absolute_kg_limit_is_not_converted_to_contact_pressure(physics_mode):
    # 20 kg over half the base's top area is still 20 kg, not a new sigma.
    packages = {'bottom': package('bottom', max_top_load_kg=20, top_load_capacity_kg_m2=10000),
                'top': package('top', l=50, weight=20)}
    result = ConstraintEngine.check_stacking(placement('top', z=50, width=50),
                                            [placement('bottom')], packages)
    assert result.passed


@pytest.mark.parametrize('rule,code', [({'stackable': False}, 'PACKAGE_NOT_STACKABLE'),
                                     ({'max_top_load_kg': 19}, 'PACKAGE_TOP_LOAD_EXCEEDED')])
def test_profile_guard_checks_existing_top_when_support_is_added_last(physics_mode, rule, code):
    packages = {'bottom': package('bottom', **rule), 'top': package('top')}
    result = ConstraintEngine.check_stacking(placement('bottom'), [placement('top', z=50)], packages)
    assert not result.passed
    assert result.violation_code == code



@pytest.mark.parametrize('rule,code', [({'stackable': False}, 'PACKAGE_NOT_STACKABLE'),
    ({'max_top_load_kg': 19}, 'PACKAGE_TOP_LOAD_EXCEEDED'),
    ({'stackable': True, 'max_top_load_kg': 20}, None)])
def test_fixed_layout_gate_used_by_lmai_and_model_adapters(physics_mode, rule, code):
    # Exercise the actual adapter gate without running a model or the LMAI search.
    request = problem([package('bottom', **rule), package('top')])
    layout, reason = OptimizationClient().evaluate_fixed_layout(
        request, [placement('bottom'), placement('top', z=50)], 'SYNTHETIC_ENGINE')
    if code:
        assert layout is None
        assert reason.startswith(code + ':')
    else:
        assert reason is None
        assert len(layout.placements) == 2
        assert not layout.unplaced
