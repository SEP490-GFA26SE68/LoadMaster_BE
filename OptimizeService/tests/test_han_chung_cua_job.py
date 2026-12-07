"""P21 / P13 (KE-HOACH-TOI-UU, M8a): một hạn chót cho cả job (cờ OPTIMIZATION_SHARED_DEADLINE_ENABLED, mặc định bật từ M8)."""
import time

import pytest

from app.config.settings import settings
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_load_balance_search import package, problem


@pytest.fixture
def shared_deadline(monkeypatch):
    monkeypatch.setattr(settings, "OPTIMIZATION_SHARED_DEADLINE_ENABLED", True)



def test_shared_deadline_flag_is_on_by_default():
    from app.config.settings import Settings
    fresh = Settings(_env_file=None, KEYCLOAK_CLIENT_SECRET="x")
    assert fresh.OPTIMIZATION_SHARED_DEADLINE_ENABLED is True


def test_explicit_expired_parent_deadline_is_honored_when_legacy_flag_off(monkeypatch):
    # Phase 3D.2B.0: a caller-owned deadline is authoritative even in legacy mode.
    monkeypatch.setattr(settings, "OPTIMIZATION_SHARED_DEADLINE_ENABLED", False)
    request = problem([package("A"), package("B")], time_limit_sec=5)
    parent_deadline = time.monotonic() - 1
    result = OptimizationClient().solve_in_process(request, job_deadline=parent_deadline)

    # An expired parent cannot be renewed into a standalone budget or publish a late layout.
    assert time.monotonic() > parent_deadline
    assert result.placements == []
    placed_ids = [str(p.package_id) for p in result.placements]
    unplaced_ids = [str(p.package_id) for p in result.unplaced]
    expected_ids = [str(p.id) for p in request.packages]
    assert sorted(placed_ids + unplaced_ids) == sorted(expected_ids)
    assert len(placed_ids + unplaced_ids) == len(set(placed_ids + unplaced_ids))
    assert set(placed_ids).isdisjoint(unplaced_ids)
    assert result.metrics.packed_count == 0
    assert all("OPTIMIZATION_TIME_LIMIT_REACHED" in u.violated_constraints for u in result.unplaced)


def test_standalone_without_parent_deadline_keeps_own_budget_when_flag_off(monkeypatch):
    monkeypatch.setattr(settings, "OPTIMIZATION_SHARED_DEADLINE_ENABLED", False)
    request = problem([package("A"), package("B")], time_limit_sec=5)
    result = OptimizationClient().solve_in_process(request)
    assert sorted(str(p.package_id) for p in result.placements) == ["A", "B"]
    assert result.unplaced == []
    assert result.metrics.packed_count == 2


def test_expired_job_deadline_stops_ep_pass_when_flag_on(shared_deadline):
    request = problem([package("A"), package("B")], time_limit_sec=5)
    result = OptimizationClient().solve_in_process(request, job_deadline=time.monotonic() - 1)
    assert result.placements == []
    assert all("OPTIMIZATION_TIME_LIMIT_REACHED" in u.violated_constraints for u in result.unplaced)


def test_solve_candidates_gives_every_ep_pass_the_same_job_deadline(monkeypatch):
    # Lượt EP của bộ dựng cũ (đường lùi khi bộ dựng lmai của M9 không dùng được; cờ M9 bật mặc định từ 27/11/2026).
    monkeypatch.setattr(settings, "OPTIMIZATION_LMAI_BUILDER_ENABLED", False)
    seen = []
    real = OptimizationClient.solve_in_process

    def spy(self, request, *args, job_deadline=None, **kwargs):
        seen.append(job_deadline)
        return real(self, request, *args, job_deadline=job_deadline, **kwargs)

    monkeypatch.setattr(OptimizationClient, "solve_in_process", spy)
    request = problem([package("A"), package("B")], time_limit_sec=7)
    before = time.monotonic()
    OptimizationClient().solve_candidates(request)
    assert seen and None not in seen and len(set(seen)) == 1
    assert before + 7 <= seen[0] <= time.monotonic() + 7


def test_ga_sa_decode_is_bounded_by_the_search_end(monkeypatch):
    from app.service.optimize.metaheuristic import _Search
    request = problem([package("A"), package("B", 2)], time_limit_sec=7)
    client = OptimizationClient()
    search = _Search(client, request, seed=1, decode_estimate=0.0)
    search.deadline = time.monotonic() + 1.5
    seen = []
    real = OptimizationClient.solve_in_process

    def spy(self, req, *args, job_deadline=None, **kwargs):
        seen.append(job_deadline)
        return real(self, req, *args, job_deadline=job_deadline, **kwargs)

    monkeypatch.setattr(OptimizationClient, "solve_in_process", spy)
    search.decode(search.seed_genome(search.strategies[0]))
    assert seen == [search.deadline]
