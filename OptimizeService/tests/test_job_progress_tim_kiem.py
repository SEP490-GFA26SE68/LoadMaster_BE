"""
Tiến độ trong lúc tìm kiếm: các khoá thêm vào optimization_jobs.progress (`layouts_planned`, `best_used_length_cm`,
`activity`, `search`, `trace` — OptimizeService/docs/progress.md).

Seams: ProgressReporter.snapshot(), SearchProgress (móc `tick` của chuỗi lmai), lmai_builder.build_layouts(on_layout),
OptimizationClient.solve_candidates (có hay không có bộ báo vẫn ra đúng một kết quả), smaller_vehicle.check.
Đơn vị: cm, kg.
"""
import json
import time
from unittest.mock import Mock

import pytest

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse, MetricsData, PlacementData
from app.dto.optimization.engine.problem_request import PinnedData
from app.service.optimize import job_progress, lmai_builder, smaller_vehicle
from app.service.optimize.job_progress import BUILDING, IMPROVING, SELECTING, ProgressReporter
from app.service.optimize.optimization_client import OptimizationClient
from tests.review3_bai import bai, xe
from tests.review3_gd3_chup import CASES, SEARCH_EVALS, dump, patch_search, run, set_case_flags

OLD_KEYS = {"stage", "algorithm", "layouts_tried", "total_packages", "best_placed_count", "best_volume_percent"}
CASE = {case[0]: case for case in CASES}


class Clock:
    """Đồng hồ giả: chỉ chạy khi test bảo."""

    def __init__(self):
        self.now = 100.0

    def __call__(self):
        return self.now

    def advance(self, sec):
        self.now += sec


def _layout(placed, length, ratio=0.5):
    """Cách xếp `placed` kiện, kiện sát cửa nhất kết thúc ở `length` cm."""
    boxes = [PlacementData(package_id=f"P{i}", x=0 if i else length - 50, y=0, z=0, packed_l=50, packed_w=40,
                           packed_h=30) for i in range(placed)]
    return EngineOptimizationResponse(placements=boxes, metrics=MetricsData(
        packed_count=placed, volume_utilization=ratio, weight_utilization=0, computation_ms=0))


def _sample(evaluations=0, placed=None, volume=None, length=None, elapsed=0, budget=8):
    return {"evaluations": evaluations, "elapsed_sec": elapsed, "budget_sec": budget,
            "placed": placed, "volume_percent": volume, "used_length_cm": length}


def _reporter(total=10):
    clock = Clock()
    reporter = ProgressReporter(total, clock=clock)
    reporter.stage(BUILDING, "EP_DBLF")
    return reporter, clock


def _with_reporter(reporter, action):
    token = job_progress.activate(reporter)
    try:
        return action()
    finally:
        job_progress.deactivate(token)


def _broken_reporter():
    broken = Mock(spec=ProgressReporter)
    for name in ("stage", "layout_done", "layouts_planned", "activity", "search"):
        getattr(broken, name).side_effect = RuntimeError("bộ báo hỏng")
    return broken


# ------------------------------------------------------------------------------------------------------- bản chụp
def test_new_keys_are_absent_until_they_have_a_value():
    reporter, _ = _reporter()

    assert set(reporter.snapshot()) == OLD_KEYS


def test_a_checked_layout_reports_its_used_length_and_starts_the_trace():
    reporter, clock = _reporter()

    clock.advance(1.3)
    reporter.layout_done(_layout(8, 412.5, ratio=0.5126))

    snap = reporter.snapshot()
    assert snap["best_used_length_cm"] == 412.5
    assert snap["trace"] == [[1.3, 8, 51.3, 412.5]]


def test_the_trace_gets_a_point_only_when_the_layout_is_better():
    """Khá hơn = nhiều kiện hơn; bằng số kiện thì dùng ít chiều dài hơn (thứ tự so sánh của r3_plan)."""
    reporter, clock = _reporter()

    for placed, length in [(8, 400), (8, 420), (8, 390), (7, 100), (9, 500)]:
        clock.advance(1)
        reporter.layout_done(_layout(placed, length))

    snap = reporter.snapshot()
    assert snap["trace"] == [[1, 8, 50, 400], [3, 8, 50, 390], [5, 9, 50, 500]]
    assert snap["best_used_length_cm"] == 500   # của cách nhiều kiện nhất, không phải số ngắn nhất từng thấy


def test_the_trace_keeps_forty_points_with_the_first_and_the_last():
    reporter, clock = _reporter(total=200)

    for placed in range(1, 121):
        clock.advance(1)
        reporter.layout_done(_layout(placed, 300))

    trace = reporter.snapshot()["trace"]
    assert len(trace) == 40
    assert trace[0][:2] == [1, 1] and trace[-1][:2] == [120, 120]
    assert [point[1] for point in trace] == sorted({point[1] for point in trace})
    # 120 giây cho 40 điểm: vệt thưa đều, không dồn điểm về một đầu.
    assert max(after[0] - before[0] for before, after in zip(trace, trace[1:])) <= 6


def test_the_new_keys_add_at_most_1500_bytes():
    reporter, clock = _reporter(total=1000)
    reporter.layouts_planned(6)
    reporter.activity(job_progress.SMALLER_VEHICLE)
    for i in range(120):
        clock.advance(1.3)
        reporter.layout_done(_layout(1, 1234.5))
        reporter.search(_sample(123456 + i, 800 + i, 61.3, 1234.5, elapsed=28.4, budget=30))

    snap = reporter.snapshot()
    extra = {key: value for key, value in snap.items() if key not in OLD_KEYS}
    assert set(extra) == {"layouts_planned", "best_used_length_cm", "activity", "search", "trace"}
    assert len(json.dumps(extra)) <= 1500


def test_a_search_sample_is_published_and_extends_the_trace():
    reporter, clock = _reporter()
    reporter.layout_done(_layout(8, 400))
    reporter.stage(IMPROVING, "SA")

    clock.advance(2)
    reporter.search(_sample())
    assert reporter.snapshot()["search"] == _sample()
    assert len(reporter.snapshot()["trace"]) == 1     # mẫu chưa có số thì không thêm điểm

    reporter.search(_sample(40, 9, 55.5, 380))
    snap = reporter.snapshot()
    assert snap["search"] == _sample(40, 9, 55.5, 380)
    assert snap["trace"][-1] == [2, 9, 55.5, 380]
    # Chuỗi chưa qua luật của dịch vụ: các số đã kiểm giữ nguyên.
    assert (snap["best_placed_count"], snap["best_used_length_cm"]) == (8, 400)


def test_a_new_search_clears_the_previous_sample():
    reporter, _ = _reporter()
    reporter.stage(IMPROVING, "LUMO_ULTIMATE")
    reporter.search(_sample(10, 9, 55, 380))

    reporter.stage(IMPROVING, "SA")

    assert "search" not in reporter.snapshot()


def test_selecting_settles_the_trace_on_the_best_checked_layout():
    """Số của chuỗi có thể bị luật của dịch vụ từ chối: vệt được phép lùi đúng một lần, lúc sang chọn phương án."""
    reporter, clock = _reporter()
    reporter.layout_done(_layout(8, 400))
    reporter.stage(IMPROVING, "SA")
    clock.advance(1)
    reporter.search(_sample(40, 10, 60, 450))
    clock.advance(1)

    reporter.stage(SELECTING)
    reporter.stage(SELECTING)

    assert reporter.snapshot()["trace"] == [[0, 8, 50, 400], [1, 10, 60, 450], [2, 8, 50, 400]]
    assert reporter.snapshot()["search"]["evaluations"] == 40


def test_activity_takes_only_a_known_name():
    reporter, _ = _reporter()

    reporter.activity("DANCING")
    assert "activity" not in reporter.snapshot()
    reporter.activity(job_progress.SMALLER_VEHICLE)
    assert reporter.snapshot()["activity"] == "SMALLER_VEHICLE"
    reporter.activity(None)
    assert "activity" not in reporter.snapshot()


def test_planned_layouts_are_counted_from_those_already_tried():
    """Bộ dựng lmai hỏng giữa chừng thì bộ dựng cũ khai lại: đã thử 2, còn 3 → 5."""
    reporter, _ = _reporter()

    reporter.layouts_planned(6)
    assert reporter.snapshot()["layouts_planned"] == 6
    reporter.layout_done(_layout(8, 400))
    reporter.layout_done(_layout(8, 400))
    reporter.layouts_planned(3)

    assert reporter.snapshot()["layouts_planned"] == 5


@pytest.mark.parametrize("name, args", [
    ("stage", (BUILDING, "EP_DBLF")), ("layout_done", (object(),)), ("layouts_planned", (6,)),
    ("activity", ("SMALLER_VEHICLE",)), ("search", (_sample(),)),
])
def test_reporting_is_silent_without_a_reporter_and_with_a_broken_one(name, args):
    assert job_progress.current() is None
    getattr(job_progress, name)(*args)

    broken = _broken_reporter()
    _with_reporter(broken, lambda: getattr(job_progress, name)(*args))
    getattr(broken, name).assert_called_once()


# ----------------------------------------------------------------------------------------------- móc của chuỗi tìm kiếm
@pytest.fixture
def serial(monkeypatch):
    monkeypatch.setattr(settings, "OPTIMIZATION_PARALLEL_WORKERS", 0)


def _client():
    return OptimizationClient(engine_url="")


def _build(problem, **kw):
    return lmai_builder.build_layouts(problem, _client(), time.monotonic() + 60, **kw)


def test_the_best_plan_is_read_at_most_once_per_second(serial):
    from app.service.optimize.search_progress import SearchProgress

    plan = next(iter(_build(bai(24)).lm_results.values()))
    clock, samples, reads = Clock(), [], []

    def best():
        reads.append(clock.now)
        return plan

    progress = SearchProgress(samples.append, 8.0, clock=clock)
    for i in range(1000):          # 1.000 lượt trong 10 giây
        clock.advance(0.01)
        progress.tick(best, i)

    assert 8 <= len(reads) <= 10
    assert samples[0] == _sample()   # mẫu mở đầu: có ngân sách, chưa có số nào
    assert samples[-1]["placed"] == len(plan.placements) and samples[-1]["evaluations"] > 800
    assert [s["elapsed_sec"] for s in samples] == sorted(s["elapsed_sec"] for s in samples)


def test_sample_numbers_match_the_layout_checked_by_the_service(serial):
    from app.service.optimize.search_progress import SearchProgress

    problem = bai(24)
    for plan in _build(problem).lm_results.values():
        layout, reason = _client().evaluate_fixed_layout(
            problem, lmai_builder._to_placements(plan), "EP_DBLF", started_at=time.time(),
            deadline=time.monotonic() + 60)
        assert layout is not None, reason
        samples = []
        SearchProgress(samples.append, 8.0, clock=Clock()).finish(plan, 7)

        reporter, _ = _reporter(16)
        reporter.layout_done(layout)
        checked = reporter.snapshot()["trace"][0]
        assert [samples[-1][key] for key in ("placed", "volume_percent", "used_length_cm")] == checked[1:]
        assert samples[-1]["evaluations"] == 7


def test_a_failing_callback_or_plan_never_escapes_the_hook():
    from app.service.optimize.search_progress import SearchProgress

    def broken(*_):
        raise RuntimeError("hỏng")

    clock, samples = Clock(), []
    for progress in (SearchProgress(broken, 8.0, clock=clock), SearchProgress(samples.append, 8.0, clock=clock)):
        clock.advance(2)
        progress.tick(broken, 1)
        progress.finish(object(), 2)
        progress.finish(None, 3)

    assert samples[-1]["placed"] is None       # chuỗi không có phương án nào: không bịa số


# ------------------------------------------------------------------------------------------------- từng lượt dựng
def test_each_checked_layout_is_reported_before_the_next_build(serial, monkeypatch):
    events, build = [], lmai_builder._build
    monkeypatch.setattr(lmai_builder, "_build", lambda problem, name: (events.append("build"), build(problem, name))[1])

    built = _build(bai(24), on_layout=events.append)

    reported = [event for event in events if not isinstance(event, str)]
    assert len(reported) == len(built.layouts) and all(a is b for a, b in zip(reported, built.layouts))
    assert events[0] == "build" and events[1] is built.layouts[0] and events[2] == "build"


def test_a_failing_layout_callback_loses_no_layout(serial):
    def broken(_layout):
        raise RuntimeError("hỏng")

    plain = _build(bai(24))
    assert [layout.placements for layout in _build(bai(24), on_layout=broken).layouts] == [
        layout.placements for layout in plain.layouts]


# --------------------------------------------------------------------------------- cả lần chạy: báo không đổi kết quả
def _search_case(name, monkeypatch):
    from app.service.optimize import search_progress

    set_case_flags(monkeypatch, CASE[name])
    patch_search(monkeypatch)
    monkeypatch.setattr(search_progress, "SAMPLE_SECONDS", 0.0)   # đọc cách tốt nhất ở mọi lượt, không chờ 1 giây
    return CASE[name]


@pytest.mark.parametrize("name", ["pro-v1", "ultimate-j"])
def test_reporting_the_search_never_changes_the_result(name, monkeypatch):
    case = _search_case(name, monkeypatch)
    plain = dump(run(case))
    reporter = ProgressReporter(16)

    assert dump(_with_reporter(reporter, lambda: run(case))) == plain

    snap = reporter.snapshot()
    assert snap["layouts_planned"] == len(lmai_builder.BUILDS)
    assert snap["search"]["evaluations"] >= SEARCH_EVALS and snap["search"]["placed"]
    assert snap["search"]["budget_sec"] > 0
    assert snap["trace"] and snap["best_used_length_cm"] > 0
    assert snap["trace"][-1][3] == snap["best_used_length_cm"]   # điểm cuối là cách tốt nhất đã qua kiểm


@pytest.mark.parametrize("name", ["pro-v1", "ultimate-j"])
def test_a_broken_reporter_never_breaks_the_search(name, monkeypatch):
    case = _search_case(name, monkeypatch)
    plain = dump(run(case))
    broken = _broken_reporter()

    assert dump(_with_reporter(broken, lambda: run(case))) == plain
    assert broken.search.called and broken.layout_done.called and broken.layouts_planned.called


def test_a_pinned_job_still_reports_its_layouts(serial):
    """Kiện ghim không qua bộ dựng lmai: số lượt dự định là của bộ dựng cũ, không có chuỗi nào."""
    pin = PinnedData(package_id="P00", pos_x=0, pos_y=0, pos_z=0, rotation_type=0)
    problem = bai(2, n=6, stops=1).model_copy(update={"pinned": [pin]})
    reporter = ProgressReporter(6)

    _with_reporter(reporter, lambda: _client().solve_candidates(problem))

    snap = reporter.snapshot()
    assert snap["layouts_planned"] == snap["layouts_tried"] >= 1
    assert snap["trace"] and "search" not in snap


# ------------------------------------------------------------------------------------------------------- xe nhỏ hơn
def test_trying_a_smaller_vehicle_changes_only_the_activity(serial, monkeypatch):
    """Lớp 3 dựng và tìm kiếm trên xe khác: số của xe chính không được đổi trong lúc đó (bài của test gợi ý xe)."""
    from app.service.optimize.async_optimization_runner import AsyncOptimizationRunner

    patch_search(monkeypatch)
    monkeypatch.setattr(settings, "OPTIMIZATION_ENGINE_URL", "")
    monkeypatch.setattr(settings, "R3_ULTIMATE_SMALLER_SEC", 120.0)
    monkeypatch.setattr(smaller_vehicle, "MAX_EVALS", 40)
    snaps, try_smaller = [], smaller_vehicle.try_smaller

    def watched(*args, **kwargs):
        snaps.append(job_progress.current().snapshot())
        found = try_smaller(*args, **kwargs)
        snaps.append(job_progress.current().snapshot())
        return found

    monkeypatch.setattr(smaller_vehicle, "try_smaller", watched)
    problem = bai(206, n=14, stops=1, axles=False, algorithm="EP_DBLF_GA_AI", time_limit=300)
    smaller = smaller_vehicle.SmallerVehicleData(vehicle_id="2", vehicle=xe(axles=False, inner_l=139.0))
    runner = AsyncOptimizationRunner.__new__(AsyncOptimizationRunner)
    runner.optimization_client = _client()
    runner.persistence_service = Mock()
    runner.engine_exception_handler = Mock()
    runner.engine_exception_handler.classify_result.return_value = "COMPLETED"
    protocol = Mock(heartbeat_seconds=60)
    protocol.begin.return_value = True

    runner._execute_owned(protocol, "job-v2", 1, smaller_vehicle.attach(problem, smaller).model_dump_json())

    before, after = snaps
    assert before == after
    assert before["activity"] == "SMALLER_VEHICLE" and before["stage"] == SELECTING
    written = protocol.write_progress.call_args.args[2]
    assert "activity" not in written and written["stage"] == "SAVING"
    unchanged = set(before) - {"activity", "stage"}
    assert {key: written[key] for key in unchanged} == {key: before[key] for key in unchanged}


def test_a_failed_smaller_vehicle_try_clears_the_activity(serial, monkeypatch):
    monkeypatch.setattr(settings, "R3_ULTIMATE_SMALLER_SEC", 1.0)
    monkeypatch.setattr(smaller_vehicle, "applies", lambda *_: True)
    monkeypatch.setattr(smaller_vehicle, "try_smaller", Mock(side_effect=RuntimeError("hỏng")))
    reporter, _ = _reporter()

    result = _with_reporter(reporter, lambda: smaller_vehicle.check(
        bai(2), Mock(vehicle_id="2"), _client(), time.monotonic(), "job"))

    assert result is None and "activity" not in reporter.snapshot()
