"""Chạy lại tối ưu: seed của job (Java chỉ đặt cho lần chạy lại) đổi hạt giống của từng chuỗi SA lmai, Lumo Ultimate.
Job không có seed thì chuỗi thứ i vẫn nhận i + 1 như trước — lần chạy thường không đổi."""
import time
from types import SimpleNamespace

import pytest

from app.service.optimize import lmai_sa as LS
from app.service.optimize import lmai_ultimate as LU
from app.service.optimize import plan_score
from app.service.optimize.run_seed import chain_seed

CODES = list(plan_score.CANDIDATE_PROFILES)


def test_chain_seed_without_job_seed_keeps_old_values():
    assert [chain_seed(None, i) for i in range(3)] == [1, 2, 3]


def test_chain_seed_is_deterministic_and_differs_between_job_seeds():
    a = [chain_seed(123_456, i) for i in range(3)]
    b = [chain_seed(123_457, i) for i in range(3)]
    assert a == [chain_seed(123_456, i) for i in range(3)]
    assert len(set(a)) == 3 and not set(a) & set(b)
    assert not set(a) & {1, 2, 3}
    assert all(s > 0 for s in [chain_seed(2**31 - 1, i) for i in range(3)])


def _sa_seeds(monkeypatch, job_seed, parallel=False):
    """Hạt giống mà SA lmai đưa cho từng chuỗi (anneal giả, không giải gì)."""
    from app.ml.lmai import sa as lsa

    seeds = []

    def fake_anneal(problem, profile, deadline, starts=(), seed=0, **k):
        seeds.append(seed)
        return None, None, lsa.SAStats()

    sent = []

    def fake_submit(fn, *args):
        sent.append(args[6])    # (lm_problem, profile, seconds, hard, wall, starts, seed, env_cfg, max_evals)
        return None             # hết chỗ → các chuỗi chạy tại chỗ

    monkeypatch.setattr(LS.parallel_pool, "enabled", lambda: parallel)
    monkeypatch.setattr(LS.parallel_pool, "submit", fake_submit)
    lm_problem = SimpleNamespace(seed=job_seed)
    if parallel:
        LS._anneal_parallel(fake_anneal, lm_problem, CODES, [], 0.1, time.monotonic() + 5, time.monotonic() + 5,
                            None, None)
        return sent[:1]         # submit trả None ở chuỗi đầu thì dừng gửi
    LS._anneal_inline(fake_anneal, lm_problem, CODES, range(len(CODES)), [], 0.1, time.monotonic() + 5, None, None)
    return seeds


def test_sa_chains_keep_old_seeds_without_job_seed(monkeypatch):
    first = _sa_seeds(monkeypatch, None)
    assert first == [i + 1 for i in range(len(CODES))]
    assert _sa_seeds(monkeypatch, None) == first


def test_sa_chains_follow_job_seed(monkeypatch):
    a = _sa_seeds(monkeypatch, 4242)
    b = _sa_seeds(monkeypatch, 4243)
    assert a == [chain_seed(4242, i) for i in range(len(CODES))]
    assert set(a).isdisjoint(b)


def test_sa_parallel_chains_receive_job_seed(monkeypatch):
    assert _sa_seeds(monkeypatch, 4242, parallel=True) == [chain_seed(4242, 0)]
    assert _sa_seeds(monkeypatch, None, parallel=True) == [1]


def _ultimate_seeds(monkeypatch, job_seed, parallel=False):
    seeds = []

    def fake_search_one(model, lm_problem, profile, deadline, starts, seed, max_evals):
        seeds.append(seed)
        return None, 0

    sent = []

    def fake_submit(fn, *args):
        sent.append(args[7])    # (model, lm_problem, profile, seconds, hard, wall, starts, seed, max_evals)
        return None

    monkeypatch.setattr(LU, "_search_one", fake_search_one)
    monkeypatch.setattr(LU.parallel_pool, "submit", fake_submit)
    lm_problem = SimpleNamespace(seed=job_seed)
    end = time.monotonic() + 30
    if parallel:
        LU._search_parallel(None, lm_problem, CODES, [], end, 2.0, end, None)
        return sent[:1], seeds
    LU._search_inline(None, lm_problem, CODES, range(len(CODES)), [], end, 2.0, None)
    return seeds


def test_ultimate_chains_keep_old_seeds_without_job_seed(monkeypatch):
    first = _ultimate_seeds(monkeypatch, None)
    assert first == [i + 1 for i in range(len(CODES))]
    assert _ultimate_seeds(monkeypatch, None) == first


def test_ultimate_chains_follow_job_seed(monkeypatch):
    a = _ultimate_seeds(monkeypatch, 99)
    b = _ultimate_seeds(monkeypatch, 100)
    assert a == [chain_seed(99, i) for i in range(len(CODES))]
    assert set(a).isdisjoint(b)


def test_ultimate_parallel_chains_receive_job_seed(monkeypatch):
    sent, inline = _ultimate_seeds(monkeypatch, 99, parallel=True)
    assert sent == [chain_seed(99, 0)]
    assert inline == [chain_seed(99, i) for i in range(len(CODES))]   # submit trả None → chạy tại chỗ, cùng seed


@pytest.mark.parametrize("job_seed", [None, 31337])
def test_problem_request_carries_job_seed(monkeypatch, job_seed):
    from app.service.optimize.async_optimization_runner import AsyncOptimizationRunner

    runner = AsyncOptimizationRunner.__new__(AsyncOptimizationRunner)
    job = SimpleNamespace(trip_id=7, objective="MAX_VOLUME_UTIL", time_limit_sec=60, algorithm_name="EP_DBLF",
                          seed=job_seed)
    runner.job_service = SimpleNamespace(get_job=lambda uuid, db: job)
    got = {}

    def fake_build(trip_id, objective, time_limit_sec, db, algorithm_name=None, seed=None):
        got["seed"] = seed
        return "problem"

    monkeypatch.setattr(runner, "build_problem_request_for_trip", fake_build)
    assert runner.build_problem_request("uuid", None) == "problem"
    assert got["seed"] == job_seed

