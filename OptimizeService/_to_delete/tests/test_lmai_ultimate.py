"""Lumo Ultimate (LoadMaster_AI models/Lumo-Ultimate) trong gói ULTIMATE: chỉ chạy khi cờ của nó + PHYSICS_RULES_V2 +
PLAN_SCORE_J cùng bật; có kết quả thì thay Lumo-R1 / R1.1 + SA lmai; phương án qua luật của service; lỗi → ULTIMATE cũ."""
import time

import pytest

from app.config.settings import Settings, settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm as P
from app.service.optimize import lmai_builder as LB
from app.service.optimize import lmai_ultimate as LU
from app.service.optimize import plan_score
from app.service.optimize.algorithm_tier_service import AlgorithmTierService, lumo_ultimate_on
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_lmai_builder import _random_problem
from tests.test_load_balance_search import assert_safe

pytest.importorskip("numpy")


@pytest.fixture
def on(monkeypatch):
    monkeypatch.setattr(settings, "OPTIMIZATION_LMAI_BUILDER_ENABLED", True)
    monkeypatch.setattr(settings, "OPTIMIZATION_LMAI_SA_ENABLED", True)
    monkeypatch.setattr(settings, "OPTIMIZATION_LUMO_ULTIMATE_ENABLED", True)
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", True)
    monkeypatch.setattr(settings, "PLAN_SCORE_J", True)
    monkeypatch.setattr(settings, "LUMO_ULTIMATE_SEC_PER_PROFILE", 1.5)
    monkeypatch.setattr(LU, "_model", None)


def test_defaults_and_model_file():
    assert Settings.model_fields["OPTIMIZATION_LUMO_ULTIMATE_ENABLED"].default is True
    assert Settings.model_fields["LUMO_ULTIMATE_SEC_PER_PROFILE"].default == 10.0
    LU._model = None
    m = LU.get_model()
    assert len(m.kho) == 72 and m.config["k"] == 5 and m.config["p_pool"] == 0.3


@pytest.mark.parametrize("flag,v2,j,want", [
    (True, True, True, True), (False, True, True, False), (True, False, True, False), (True, True, False, False),
])
def test_tier_lists_lumo_ultimate_only_under_measured_conditions(monkeypatch, flag, v2, j, want):
    monkeypatch.setattr(settings, "OPTIMIZATION_LUMO_ULTIMATE_ENABLED", flag)
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", v2)
    monkeypatch.setattr(settings, "PLAN_SCORE_J", j)
    assert lumo_ultimate_on() is want
    assert (P.LUMO_ULTIMATE.value in AlgorithmTierService.plan_algorithms_for("ULTIMATE")) is want
    assert P.LUMO_ULTIMATE.value not in AlgorithmTierService.plan_algorithms_for("PRO")
    assert P.LUMO_ULTIMATE.value not in AlgorithmTierService.plan_algorithms_for("BASIC")


@pytest.mark.parametrize("seed", range(3))
def test_plans_beat_m9_and_pass_service_rules(monkeypatch, on, seed):
    request = _random_problem(300 + seed, n=25)
    client = OptimizationClient()
    built = LB.build_layouts(request, client, time.monotonic() + 60)
    rejected = []
    real = client.evaluate_fixed_layout

    def spy(*a, **k):
        layout, reason = real(*a, **k)
        if layout is None:
            rejected.append(reason)
        return layout, reason

    monkeypatch.setattr(client, "evaluate_fixed_layout", spy)
    out = LU.run_lumo_ultimate(request, client, built, time.monotonic() + 30)
    assert rejected == []
    assert out.tried == [P.LUMO_ULTIMATE.value] and out.evaluations[P.LUMO_ULTIMATE.value] > 0
    for label in plan_score.CANDIDATE_PROFILES:
        prof = plan_score.profiles()[label]
        before = max(plan_score.selection_scalar(request, l.placements, prof) for l in built.layouts)
        after = max(plan_score.selection_scalar(request, l.placements, prof) for l in built.layouts + out.layouts)
        assert after >= before - 1e-6
    for layout in out.layouts:
        assert layout.algorithm_name == P.LUMO_ULTIMATE.value
        assert_safe(layout, request)


def test_respects_deadline(monkeypatch, on):
    monkeypatch.setattr(settings, "LUMO_ULTIMATE_SEC_PER_PROFILE", 60.0)
    request = _random_problem(9, n=25)
    client = OptimizationClient()
    built = LB.build_layouts(request, client, time.monotonic() + 60)
    t0 = time.monotonic()
    LU.run_lumo_ultimate(request, client, built, t0 + 3.0)
    assert time.monotonic() - t0 < 3.0 + 1.0


@pytest.mark.parametrize("n,cap,want", [
    (0, 10.0, 4.0), (3, 10.0, 4.0), (12, 10.0, 4.0), (13, 10.0, 10.0), (40, 10.0, 10.0), (250, 10.0, 10.0),
    (3, 1.5, 1.5), (30, 1.5, 1.5),
])
def test_seconds_per_profile_short_for_small_trips(n, cap, want):
    assert LU.seconds_per_profile(n, cap) == pytest.approx(want)


@pytest.mark.parametrize("n,want", [(4, 4.0), (12, 4.0), (13, 10.0)])
def test_chain_budget_follows_package_count(monkeypatch, on, n, want):
    monkeypatch.setattr(settings, "LUMO_ULTIMATE_SEC_PER_PROFILE", 10.0)
    request = _random_problem(31, n=n)
    client = OptimizationClient()
    built = LB.build_layouts(request, client, time.monotonic() + 60)
    model = LU.get_model()
    real = model.search
    budgets = []

    def spy(prob, profile, deadline, starts, seed):
        budgets.append(deadline - time.monotonic())
        return real(prob, profile, time.monotonic() + 0.2, starts, seed=seed)   # chạy ngắn cho test nhanh

    monkeypatch.setattr(model, "search", spy)
    out = LU.run_lumo_ultimate(request, client, built, time.monotonic() + 60)
    assert out.tried == [P.LUMO_ULTIMATE.value]
    assert len(budgets) == len(plan_score.CANDIDATE_PROFILES)
    assert budgets == pytest.approx([want] * len(budgets), abs=0.1)


def test_skips_without_start_budget_or_j(monkeypatch, on):
    request = _random_problem(10, n=15)
    client = OptimizationClient()
    built = LB.build_layouts(request, client, time.monotonic() + 60)
    assert LU.run_lumo_ultimate(request, client, built, time.monotonic() + 0.2).tried == []   # không đủ giờ
    assert LU.run_lumo_ultimate(request, client, None, time.monotonic() + 30).tried == []
    monkeypatch.setattr(settings, "PLAN_SCORE_J", False)
    assert LU.run_lumo_ultimate(request, client, built, time.monotonic() + 30).tried == []
    monkeypatch.setattr(settings, "PLAN_SCORE_J", True)
    built.lm_results = {}
    assert LU.run_lumo_ultimate(request, client, built, time.monotonic() + 30).tried == []


def test_ultimate_job_runs_lumo_ultimate_instead_of_lumo_r_and_sa(monkeypatch, on):
    calls = []
    monkeypatch.setattr("app.ml.lumo_models.run_lumo_models", lambda *a, **k: calls.append("lumo"))
    monkeypatch.setattr("app.service.optimize.lmai_sa.run_lmai_sa", lambda *a, **k: calls.append("sa"))
    request = _random_problem(21, n=30, stops=2).model_copy(update={"algorithm_name": "ULTIMATE"})
    result = OptimizationClient().solve_candidates(request)
    assert calls == []
    assert P.LUMO_ULTIMATE.value in result.algorithms_tried
    assert P.SA.value not in result.algorithms_tried
    for cand in result.candidates:
        assert cand.result.algorithm_name in (P.EP_DBLF.value, P.LUMO_ULTIMATE.value)
        assert_safe(cand.result, request)


def test_failure_falls_back_to_old_ultimate(monkeypatch, on):
    def boom(*a, **k):
        raise RuntimeError("hỏng")

    monkeypatch.setattr(LU, "run_lumo_ultimate", boom)
    sa = []
    from app.service.optimize import lmai_sa

    real = lmai_sa.run_lmai_sa
    monkeypatch.setattr(lmai_sa, "run_lmai_sa", lambda *a, **k: (sa.append(1), real(*a, **k))[1])
    monkeypatch.setattr(settings, "LMAI_SA_BUDGET_SEC", 2.0)
    request = _random_problem(22, n=20).model_copy(update={"algorithm_name": "ULTIMATE"})
    result = OptimizationClient().solve_candidates(request)
    assert sa == [1]
    assert P.LUMO_ULTIMATE.value not in result.algorithms_tried
    assert result.candidates


def test_flag_off_keeps_old_ultimate(monkeypatch, on):
    monkeypatch.setattr(settings, "OPTIMIZATION_LUMO_ULTIMATE_ENABLED", False)
    called = []
    monkeypatch.setattr(LU, "run_lumo_ultimate", lambda *a, **k: called.append(1))
    monkeypatch.setattr(settings, "LMAI_SA_BUDGET_SEC", 2.0)
    request = _random_problem(23, n=15).model_copy(update={"algorithm_name": "ULTIMATE"})
    result = OptimizationClient().solve_candidates(request)
    assert called == []
    assert P.LUMO_ULTIMATE.value not in result.algorithms_tried
