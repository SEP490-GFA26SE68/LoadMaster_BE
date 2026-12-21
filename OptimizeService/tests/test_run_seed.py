"""Chạy lại tối ưu: seed của job (Java chỉ đặt cho lần chạy lại) đổi hạt giống của chuỗi tìm kiếm (Review 3: một chuỗi
SA / Lumo Ultimate mỗi job, `review3_plans.run_chain` lấy `chain_seed(seed, 0)`). Job không có seed thì chuỗi thứ i vẫn
nhận i + 1 như trước — lần chạy thường không đổi."""
from types import SimpleNamespace

import pytest

from app.service.optimize.run_seed import chain_seed


def test_chain_seed_without_job_seed_keeps_old_values():
    assert [chain_seed(None, i) for i in range(3)] == [1, 2, 3]


def test_chain_seed_is_deterministic_and_differs_between_job_seeds():
    a = [chain_seed(123_456, i) for i in range(3)]
    b = [chain_seed(123_457, i) for i in range(3)]
    assert a == [chain_seed(123_456, i) for i in range(3)]
    assert len(set(a)) == 3 and not set(a) & set(b)
    assert not set(a) & {1, 2, 3}
    assert all(s > 0 for s in [chain_seed(2**31 - 1, i) for i in range(3)])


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

