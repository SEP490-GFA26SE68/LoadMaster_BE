"""Cờ OPTIMIZATION_PARALLEL_WORKERS: các việc độc lập của một job tối ưu (chuỗi Lumo Ultimate A/B/C, chuỗi SA lmai A/B/C,
các lượt dựng M9) chạy ở nhóm tiến trình dùng chung (app/service/optimize/parallel_pool.py) mà kết quả giống hệt chạy lần
lượt; cờ 0 không tạo tiến trình nào; hết chỗ thì chạy tại chỗ; tiến trình phụ chết thì chạy lại tại chỗ và nhóm được tạo
lại; không vượt hạn của bước.

Tương đương so ở chế độ max_evals (mỗi chuỗi dừng theo số lượt, không theo giờ — như LumoUltimate.solve) để bỏ yếu tố thời
gian. Cả module dùng chung một nhóm tiến trình (spawn tốn 1–2 s mỗi tiến trình trên Windows); test cần nhóm sạch thì tự
đóng nó."""
import asyncio
import functools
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
from app.service.optimize import lmai_sa as LS
from app.service.optimize import lmai_ultimate as LU
from app.service.optimize import parallel_pool, plan_score
from app.service.optimize.optimization_client import OptimizationClient
from tests.test_lmai_builder import _random_problem
from tests.test_lmai_obstacles import _obstacle_problem
from tests.song_song_helpers import die, hang

N = 3
U_EVALS = 10    # Lumo Ultimate: 6 điểm xuất phát (cách M9 tốt nhất + 5 lời giải đầu của kho) + 4 lượt tìm kiếm
SA_EVALS = 6    # SA lmai: 1 lần dựng PRESET_J + 5 lượt tìm kiếm


# ------------------------------------------------------------------ fixture

@pytest.fixture(scope="module", autouse=True)
def _close_pool_after_module():
    yield
    parallel_pool.shutdown()


@pytest.fixture
def flags(monkeypatch):
    for name, value in {
        "OPTIMIZATION_LMAI_BUILDER_ENABLED": True, "OPTIMIZATION_LMAI_SA_ENABLED": True,
        "OPTIMIZATION_LUMO_ULTIMATE_ENABLED": True, "PHYSICS_RULES_V2": True, "PLAN_SCORE_J": True,
        "LUMO_ULTIMATE_SEC_PER_PROFILE": 10.0, "OPTIMIZATION_PARALLEL_WORKERS": 0,
    }.items():
        monkeypatch.setattr(settings, name, value)
    monkeypatch.setattr(LU, "_model", None)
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


def _built(kind, s):
    """M9 dựng lần lượt (cờ 0), dùng chung cho test Lumo Ultimate và SA của cùng bài."""
    key = (kind, s)
    if key not in _built_cache:
        request = _problem(kind, s)
        _built_cache[key] = (request, LB.build_layouts(request, OptimizationClient(), time.monotonic() + 120))
    return _built_cache[key]


def _dump(layouts):
    return [layout.model_dump(mode="json", exclude={"metrics": {"computation_ms"}}) for layout in layouts]


def _j(request, layouts):
    return [[plan_score.selection_scalar(request, layout.placements, plan_score.profiles()[code])
             for code in plan_score.CANDIDATE_PROFILES] for layout in layouts]


def _same_meta(request, seq, par):
    assert par.tried == seq.tried
    assert par.evaluations == seq.evaluations
    assert _dump(par.layouts) == _dump(seq.layouts)
    assert _j(request, par.layouts) == _j(request, seq.layouts)


# ------------------------------------------------------------------ cờ

def test_flag_default_off_and_documented():
    assert Settings.model_fields["OPTIMIZATION_PARALLEL_WORKERS"].default == 0
    example = (pathlib.Path(__file__).resolve().parents[2] / ".env.prod.example").read_text(encoding="utf-8")
    assert "OPTIMIZATION_PARALLEL_WORKERS=" in example


def test_flag_zero_creates_no_process(monkeypatch, flags, submits):
    """Cờ 0: job PRO và ULTIMATE chạy đúng đường lần lượt, không tạo nhóm, không tiến trình phụ nào."""
    created = []
    monkeypatch.setattr(parallel_pool, "ProcessPoolExecutor", lambda *a, **k: created.append((a, k)))
    monkeypatch.setattr(settings, "LMAI_SA_BUDGET_SEC", 1.8)   # 3 chuỗi × 0,6 s
    monkeypatch.setattr(settings, "LUMO_ULTIMATE_SEC_PER_PROFILE", 0.6)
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


# ------------------------------------------------------------------ tương đương (chế độ max_evals)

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


@pytest.mark.parametrize("kind,s", PROBLEMS)
def test_lumo_ultimate_same_in_parallel(monkeypatch, flags, submits, kind, s):
    request, built = _built(kind, s)
    client = OptimizationClient()
    seq = LU.run_lumo_ultimate(request, client, built, time.monotonic() + 600, max_evals=U_EVALS)
    _workers(monkeypatch, N)
    _settle()
    par = LU.run_lumo_ultimate(request, client, built, time.monotonic() + 600, max_evals=U_EVALS)
    _same_meta(request, seq, par)
    if built.lm_problem is not None:
        assert seq.tried == [P.LUMO_ULTIMATE.value]
        assert len(_pooled(submits, "ultimate_chain")) == len(plan_score.CANDIDATE_PROFILES)


@pytest.mark.parametrize("kind,s,j", [(k, s, True) for k, s in PROBLEMS]
                         + [("ngau-nhien", 0, False), ("ngau-nhien", 3, False), ("vat-can", 1, False)])
def test_lmai_sa_same_in_parallel(monkeypatch, flags, submits, kind, s, j):
    monkeypatch.setattr(settings, "PLAN_SCORE_J", j)
    request, built = _built(kind, s)
    client = OptimizationClient()
    seq = LS.run_lmai_sa(request, client, built, time.monotonic() + 600, max_evals=SA_EVALS)
    _workers(monkeypatch, N)
    _settle()
    par = LS.run_lmai_sa(request, client, built, time.monotonic() + 600, max_evals=SA_EVALS)
    _same_meta(request, seq, par)
    if built.lm_problem is not None:
        assert seq.tried == [P.SA.value]
        assert len(_pooled(submits, "sa_chain")) == (len(plan_score.CANDIDATE_PROFILES) if j else 1)


@pytest.mark.parametrize("tier,kind,s", [
    ("PRO", "ngau-nhien", 0), ("PRO", "vat-can", 1), ("PRO", "ngau-nhien", 5),
    ("ULTIMATE", "ngau-nhien", 1), ("ULTIMATE", "vat-can", 2), ("ULTIMATE", "ngau-nhien", 6),
])
def test_job_same_in_parallel(monkeypatch, flags, submits, tier, kind, s):
    """Cả job (M9 → SA hoặc Lumo Ultimate → chọn A / B / C): cùng phương án, cùng J, cùng mã thuật toán."""
    monkeypatch.setattr(LU, "run_lumo_ultimate", functools.partial(LU.run_lumo_ultimate, max_evals=U_EVALS))
    monkeypatch.setattr(LS, "run_lmai_sa", functools.partial(LS.run_lmai_sa, max_evals=SA_EVALS))
    request = _problem(kind, s).model_copy(update={"algorithm_name": tier, "time_limit_sec": 120})
    seq = OptimizationClient().solve_candidates(request)
    _workers(monkeypatch, N)
    _settle()
    par = OptimizationClient().solve_candidates(request)
    assert par.algorithms_tried == seq.algorithms_tried
    assert (P.LUMO_ULTIMATE.value if tier == "ULTIMATE" else P.SA.value) in seq.algorithms_tried
    assert len(par.candidates) == len(seq.candidates) == 3
    for a, b in zip(seq.candidates, par.candidates):
        assert (b.label, b.profile, b.duplicate_of, b.result.algorithm_name) == (
            a.label, a.profile, a.duplicate_of, a.result.algorithm_name)
        assert b.result.plan_score.j == a.result.plan_score.j
        assert _dump([b.result]) == _dump([a.result])
    chain = "ultimate_chain" if tier == "ULTIMATE" else "sa_chain"
    assert _pooled(submits, chain) and _pooled(submits, "build_timed")


# ------------------------------------------------------------------ hết chỗ, tiến trình phụ chết, hạn chót

@pytest.mark.parametrize("taken", [N, N - 1])
def test_no_free_slot_runs_chains_inline(monkeypatch, flags, submits, taken):
    """Job khác đang giữ chỗ: chuỗi không xin được chỗ chạy tại chỗ ngay (không chờ), kết quả vẫn như lần lượt."""
    request, built = _built("ngau-nhien", 2)
    client = OptimizationClient()
    seq = LU.run_lumo_ultimate(request, client, built, time.monotonic() + 600, max_evals=U_EVALS)
    _workers(monkeypatch, N)
    _settle()
    _, slots = parallel_pool._state()
    held = [slots.take() for _ in range(taken)]
    try:
        assert all(held) and parallel_pool.busy() == taken
        par = LU.run_lumo_ultimate(request, client, built, time.monotonic() + 600, max_evals=U_EVALS)
    finally:
        for _ in held:
            slots.give()
    _same_meta(request, seq, par)
    assert len(_pooled(submits, "ultimate_chain")) == N - taken
    _settle()


@pytest.mark.parametrize("worker", ["ultimate_chain", "sa_chain", "build_timed"])
def test_dead_worker_reruns_inline_and_pool_is_recreated(monkeypatch, flags, submits, worker):
    request, built = _built("vat-can", 3)
    client = OptimizationClient()

    def run():
        if worker == "ultimate_chain":
            return LU.run_lumo_ultimate(request, client, built, time.monotonic() + 600, max_evals=U_EVALS)
        if worker == "sa_chain":
            return LS.run_lmai_sa(request, client, built, time.monotonic() + 600, max_evals=SA_EVALS)
        return LB.build_layouts(request, client, time.monotonic() + 120)

    seq = run()
    _workers(monkeypatch, N)
    _settle()
    old_pool, _ = parallel_pool._state()
    real = getattr(lmai_worker, worker)
    monkeypatch.setattr(lmai_worker, worker, die)
    crashed = run()
    monkeypatch.setattr(lmai_worker, worker, real)
    assert _pooled(submits, "die")                      # đã gửi thật vào nhóm rồi tiến trình phụ chết
    if worker == "build_timed":
        assert _dump(crashed.layouts) == _dump(seq.layouts) and list(crashed.lm_results) == list(seq.lm_results)
    else:
        _same_meta(request, seq, crashed)
    _settle()
    submits.clear()
    again = run()                                        # job sau: nhóm mới, chạy song song bình thường
    new_pool, _ = parallel_pool._state()
    assert new_pool is not old_pool
    done = _pooled(submits, worker)
    assert done and all(f.exception() is None for f in done)
    if worker != "build_timed":
        _same_meta(request, seq, again)


def test_parallel_chains_respect_step_deadline(monkeypatch, flags):
    """Ngân sách mỗi chuỗi lớn hơn hạn: chuỗi ở tiến trình phụ dừng theo số giây còn lại, bước không vượt hạn."""
    monkeypatch.setattr(settings, "LUMO_ULTIMATE_SEC_PER_PROFILE", 60.0)
    monkeypatch.setattr(settings, "LMAI_SA_BUDGET_SEC", 60.0)
    request = _random_problem(9, n=25)
    client = OptimizationClient()
    built = LB.build_layouts(request, client, time.monotonic() + 60)
    _workers(monkeypatch, N)
    _settle()
    t0 = time.monotonic()
    out = LU.run_lumo_ultimate(request, client, built, t0 + 3.0)
    assert time.monotonic() - t0 < 3.0 + 1.0
    assert out.tried == [P.LUMO_ULTIMATE.value]
    _settle()
    t0 = time.monotonic()
    LS.run_lmai_sa(request, client, built, t0 + 2.5)
    assert time.monotonic() - t0 < 2.5 + 1.0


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


def test_hung_worker_is_abandoned_at_step_deadline(monkeypatch, flags, submits):
    """Tiến trình phụ treo: bước trả về ở hạn của nó (không chờ), chuỗi muộn bị bỏ; đóng nhóm giết tiến trình treo."""
    request, built = _built("ngau-nhien", 4)
    client = OptimizationClient()
    _workers(monkeypatch, N)
    _settle()
    monkeypatch.setattr(lmai_worker, "ultimate_chain", hang)
    try:
        t0 = time.monotonic()
        out = LU.run_lumo_ultimate(request, client, built, t0 + 4.0)
        assert time.monotonic() - t0 < 4.0 + 0.5
        assert len(_pooled(submits, "hang")) == len(plan_score.CANDIDATE_PROFILES)
        assert out.tried == [P.LUMO_ULTIMATE.value] and out.layouts == []
        assert parallel_pool.busy() == len(plan_score.CANDIDATE_PROFILES)   # chỗ chỉ trả khi việc treo thật sự dừng
    finally:
        parallel_pool.shutdown()
