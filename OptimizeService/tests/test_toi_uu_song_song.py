"""Cờ OPTIMIZATION_PARALLEL_WORKERS: các lượt dựng M9 của một job tối ưu chạy ở nhóm tiến trình dùng chung
(app/service/optimize/parallel_pool.py) mà kết quả giống hệt chạy lần lượt; cờ 0 không tạo tiến trình nào; tiến trình phụ
chết thì chạy lại tại chỗ và nhóm được tạo lại. (Review 3: chuỗi SA / Lumo Ultimate một chuỗi mỗi job chạy tại chỗ, không
qua nhóm — các test so chuỗi song song của đường cũ ở _to_delete/tests/test_toi_uu_song_song.py.)

Cả module dùng chung một nhóm tiến trình (spawn tốn 1–2 s mỗi tiến trình trên Windows); test cần nhóm sạch thì tự đóng nó."""
import asyncio
import multiprocessing
import pathlib
import random
import time

import pytest

pytest.importorskip("numpy")

from app.config.settings import Settings, settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm as P
from app.dto.optimization.engine.problem_request import PinnedData
from app.ml import lmai_worker
from app.service.optimize import lmai_builder as LB
from app.service.optimize import parallel_pool
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_lmai_builder import _random_problem
from tests.test_lmai_obstacles import _obstacle_problem
from tests.song_song_helpers import die

N = 3


# ------------------------------------------------------------------ fixture

@pytest.fixture(scope="module", autouse=True)
def _close_pool_after_module():
    yield
    parallel_pool.shutdown()


@pytest.fixture
def flags(monkeypatch):
    for name, value in {
        "OPTIMIZATION_LMAI_BUILDER_ENABLED": True, "OPTIMIZATION_LMAI_SA_ENABLED": True,
        "OPTIMIZATION_LUMO_ULTIMATE_ENABLED": True, "OPTIMIZATION_PARALLEL_WORKERS": 0,
    }.items():
        monkeypatch.setattr(settings, name, value)
    return monkeypatch


@pytest.fixture
def submits(monkeypatch):
    """Mọi lần gửi việc vào nhóm: (tên hàm, Future hoặc None khi không gửi được)."""
    calls = []
    real = parallel_pool.submit

    def spy(fn, *args):
        fut = real(fn, *args)
        calls.append((getattr(fn, "__name__", str(fn)), fut))
        return fut

    monkeypatch.setattr(parallel_pool, "submit", spy)
    return calls


def _workers(monkeypatch, n):
    monkeypatch.setattr(settings, "OPTIMIZATION_PARALLEL_WORKERS", n)


def _pooled(submits, name):
    return [fut for fn, fut in submits if fn == name and fut is not None]


def _settle():
    """Chờ các việc của test trước trả chỗ (chỗ trả trong callback của Future, ngay sau khi kết quả về)."""
    end = time.monotonic() + 10
    while parallel_pool.busy() and time.monotonic() < end:
        time.sleep(0.01)
    assert parallel_pool.busy() == 0


# ------------------------------------------------------------------ bài: ngẫu nhiên, có vật cản, có kiện ghim (≥ 20 bài)

PROBLEMS = [("ngau-nhien", s) for s in range(12)] + [("vat-can", s) for s in range(5)] + [("ghim", s) for s in range(3)]


def _problem(kind, s):
    rng = random.Random(7000 + s)
    if kind == "vat-can":
        return _obstacle_problem(7100 + s, load_bearing=bool(s % 2), n=rng.randint(10, 14))
    request = _random_problem(7000 + s, n=rng.randint(8, 14), stops=rng.randint(1, 3))
    if kind == "ghim":   # lmai không giữ ghim: bộ dựng M9 bỏ bài (PINNED) ở cả hai cách chạy
        pin = PinnedData(package_id="P0", pos_x=0, pos_y=0, pos_z=0, rotation_type=0)
        request = request.model_copy(update={"pinned": [pin]})
    return request


_built_cache = {}


def _dump(layouts):
    return [layout.model_dump(mode="json", exclude={"metrics": {"computation_ms"}}) for layout in layouts]


# ------------------------------------------------------------------ cờ

def test_flag_default_off_and_documented():
    assert Settings.model_fields["OPTIMIZATION_PARALLEL_WORKERS"].default == 0
    example = (pathlib.Path(__file__).resolve().parents[2] / ".env.prod.example").read_text(encoding="utf-8")
    assert "OPTIMIZATION_PARALLEL_WORKERS=" in example


def test_flag_zero_creates_no_process(monkeypatch, flags, submits):
    """Cờ 0: job PRO và ULTIMATE chạy đúng đường lần lượt, không tạo nhóm, không tiến trình phụ nào."""
    created = []
    monkeypatch.setattr(parallel_pool, "ProcessPoolExecutor", lambda *a, **k: created.append((a, k)))
    monkeypatch.setattr(settings, "R3_PRO_SEARCH_SEC", 0.6)
    monkeypatch.setattr(settings, "R3_ULTIMATE_SEARCH_SEC", 0.6)
    before = {p.pid for p in multiprocessing.active_children()}
    for tier in ("PRO", "ULTIMATE"):
        request = _random_problem(41, n=12, stops=2).model_copy(update={"algorithm_name": tier})
        result = OptimizationClient().solve_candidates(request)
        assert result.candidates
    assert P.SA.value in OptimizationClient().solve_candidates(
        _random_problem(42, n=8).model_copy(update={"algorithm_name": "PRO"})).algorithms_tried
    assert created == [] and submits == []
    assert not parallel_pool.enabled() and parallel_pool.warm_up() == []
    assert {p.pid for p in multiprocessing.active_children()} == before


# ------------------------------------------------------------------ tương đương

@pytest.mark.parametrize("kind,s", PROBLEMS)
def test_m9_builds_same_in_parallel(monkeypatch, flags, submits, kind, s):
    request = _problem(kind, s)
    seq = LB.build_layouts(request, OptimizationClient(), time.monotonic() + 120)
    _workers(monkeypatch, N)
    _settle()
    par = LB.build_layouts(request, OptimizationClient(), time.monotonic() + 120)
    assert (par.skipped, par.rejected) == (seq.skipped, seq.rejected)
    assert list(par.lm_results) == list(seq.lm_results)
    assert [LB.signature(r) for r in par.lm_results.values()] == [LB.signature(r) for r in seq.lm_results.values()]
    assert par.signatures == seq.signatures
    assert _dump(par.layouts) == _dump(seq.layouts)
    assert [s for s, _ in par.ep_runs] == [s for s, _ in seq.ep_runs]
    if kind != "ghim":
        assert _pooled(submits, "build_timed")      # có lượt dựng ở tiến trình phụ


def test_dead_worker_reruns_inline_and_pool_is_recreated(monkeypatch, flags, submits):
    request = _problem("vat-can", 3)
    client = OptimizationClient()

    def run():
        return LB.build_layouts(request, client, time.monotonic() + 120)

    seq = run()
    _workers(monkeypatch, N)
    _settle()
    old_pool, _ = parallel_pool._state()
    real = lmai_worker.build_timed
    monkeypatch.setattr(lmai_worker, "build_timed", die)
    crashed = run()
    monkeypatch.setattr(lmai_worker, "build_timed", real)
    assert _pooled(submits, "die")                      # đã gửi thật vào nhóm rồi tiến trình phụ chết
    assert _dump(crashed.layouts) == _dump(seq.layouts) and list(crashed.lm_results) == list(seq.lm_results)
    _settle()
    submits.clear()
    run()                                                # job sau: nhóm mới, chạy song song bình thường
    new_pool, _ = parallel_pool._state()
    assert new_pool is not old_pool
    done = _pooled(submits, "build_timed")
    assert done and all(f.exception() is None for f in done)


def test_child_deadline_counts_time_waiting_to_start():
    """Tiến trình phụ tự tính hạn từ số giây còn lại; thời gian chờ khởi động / trong hàng trừ vào phần trần của bước."""
    deadline = lmai_worker.chain_deadline
    assert deadline(10.0, 20.0, 100.0, now_mono=5.0, now_wall=100.5) == pytest.approx(15.0)    # còn đủ: 10 s
    assert deadline(10.0, 3.0, 100.0, now_mono=5.0, now_wall=101.0) == pytest.approx(7.0)      # trần 3 s, đã chờ 1 s
    assert deadline(10.0, 3.0, 100.0, now_mono=5.0, now_wall=110.0) == pytest.approx(5.0)      # chờ quá trần: dừng ngay
    assert deadline(10.0, 3.0, 100.0, now_mono=5.0, now_wall=90.0) == pytest.approx(8.0)       # đồng hồ lùi: coi như 0


# ------------------------------------------------------------------ vòng đời nhóm

def test_lifespan_warms_up_and_closes_pool(monkeypatch):
    from app import main
    from app.service.optimize import pending_job_recovery

    calls = []

    async def no_recovery(_runner):
        await asyncio.sleep(3600)

    monkeypatch.setattr(pending_job_recovery, "recovery_loop", no_recovery)
    monkeypatch.setattr(parallel_pool, "start_warm_up", lambda: calls.append("warm"))
    monkeypatch.setattr(parallel_pool, "shutdown", lambda: calls.append("close"))

    async def run():
        async with main.lifespan(main.app):
            calls.append("app")

    asyncio.run(run())
    assert calls == ["warm", "app", "close"]


def test_warm_up_starts_workers_and_shutdown_stops_them(monkeypatch):
    _workers(monkeypatch, N)
    _settle()
    parallel_pool.shutdown()                    # nhóm mới, chưa có tiến trình nào
    pids = parallel_pool.warm_up()
    assert len(pids) == N and set(pids) <= {p.pid for p in multiprocessing.active_children()}
    parallel_pool.shutdown()
    end = time.monotonic() + 10
    while set(pids) & {p.pid for p in multiprocessing.active_children()} and time.monotonic() < end:
        time.sleep(0.05)
    assert not set(pids) & {p.pid for p in multiprocessing.active_children()}
