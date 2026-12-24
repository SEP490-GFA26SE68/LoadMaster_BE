"""
Cách xếp thật gửi kèm tiến độ trong lúc chạy (khoá `layout_seq`, `best_layout` của optimization_jobs.progress —
OptimizeService/docs/progress.md), sau công tắc R3_PROGRESS_LAYOUT_ENABLED.

Seams: LayoutReporter.snapshot(), ProgressWriter.flush(), AsyncOptimizationRunner._execute_owned (công tắc),
OptimizationClient.solve_candidates (gửi hay không gửi vẫn ra đúng một kết quả).
Gói: mỗi kiện `[x, y, z, dài, rộng, cao, điểm giao]`, sáu số đầu theo 0,1 cm. Đơn vị của bộ giải: cm, kg.
"""
import itertools
import json
import threading
from unittest.mock import Mock

import pytest

from app.config.settings import Settings, settings
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse, MetricsData, PlacementData
from app.dto.optimization.engine.problem_request import PackageData
from app.service.optimize import job_progress, progress_layout, search_progress
from app.service.optimize.job_progress import BUILDING, IMPROVING, SAVING, SELECTING, ProgressWriter
from app.service.optimize.progress_layout import MAX_BOXES, LayoutReporter
from tests.review3_bai import bai
from tests.review3_gd3_chup import CASES, dump, patch_search, run, set_case_flags
from tests.test_job_progress import TestRunnerProgress as RunnerHarness
from tests.test_job_progress_tim_kiem import Clock, _sample, _with_reporter

CASE = {case[0]: case for case in CASES}
KEYS = {"layout_seq", "best_layout"}


def _packages(count, stops=2):
    return [PackageData(id=f"P{i}", l=50, w=40, h=30, weight=10, stop_index=1 + i % stops) for i in range(count)]


def _box(name, x=0.0, y=0.0, z=0.0, size=(50, 40, 30)):
    return PlacementData(package_id=name, x=x, y=y, z=z, packed_l=size[0], packed_w=size[1], packed_h=size[2])


def _layout(*boxes, ratio=0.5):
    return EngineOptimizationResponse(placements=list(boxes), metrics=MetricsData(
        packed_count=len(boxes), volume_utilization=ratio, weight_utilization=0, computation_ms=0))


def _row_of(count):
    """`count` kiện xếp thành một hàng dọc thùng."""
    return _layout(*(_box(f"P{i}", x=50 * i) for i in range(count)))


def _reporter(count=4):
    clock = Clock()
    reporter = LayoutReporter(_packages(count), clock=clock)
    reporter.stage(BUILDING, "EP_DBLF")
    return reporter, clock


def _writer(reporter):
    written = []
    writer = ProgressWriter(reporter, lambda payload: written.append(payload) or True, clock=lambda: "bây giờ")
    return writer, written


# ------------------------------------------------------------------------------------------------------- lúc gửi
def test_a_run_that_reports_nothing_still_has_no_progress():
    """Engine từ xa không báo gì: runner dựa vào None để không ghi một SAVING rỗng."""
    assert LayoutReporter(_packages(2)).snapshot() is None


def test_the_first_layout_is_sent_while_still_building():
    """Gói cước Basic chỉ có `BUILDING`: chờ hết giai đoạn đó thì lần chạy đã xong."""
    reporter, _ = _reporter()
    assert not KEYS & set(reporter.snapshot())

    reporter.layout_done(_layout(_box("P0"), _box("P1", x=50, y=12.34, z=30.06, size=(40, 50, 30.5))))

    snap = reporter.snapshot()
    assert snap["stage"] == BUILDING and snap["layout_seq"] == 1
    assert snap["best_layout"] == [[0, 0, 0, 500, 400, 300, 1], [500, 123, 301, 400, 500, 305, 2]]
    assert all(type(number) is int for row in snap["best_layout"] for number in row)


@pytest.mark.parametrize("stage", [BUILDING, IMPROVING, SELECTING])
def test_a_better_layout_is_sent_at_every_stage(stage):
    reporter, clock = _reporter()
    reporter.layout_done(_row_of(2))
    assert reporter.snapshot()["layout_seq"] == 1
    clock.advance(8)
    reporter.layout_done(_row_of(3))
    reporter.stage(stage, "SA")

    snap = reporter.snapshot()

    assert snap["stage"] == stage and snap["layout_seq"] == 2
    assert [row[0] for row in snap["best_layout"]] == [0, 500, 1000]


def test_a_better_layout_waits_until_two_seconds_after_the_last_one():
    """Tới sớm thì đợi, không bị bỏ: lần chạy có thể không còn cách nào tốt hơn nữa."""
    reporter, clock = _reporter()
    reporter.layout_done(_row_of(2))
    reporter.snapshot()
    clock.advance(1.9)
    reporter.layout_done(_row_of(3))

    early = reporter.snapshot()
    clock.advance(0.2)
    late = reporter.snapshot()

    assert (early["layout_seq"], len(early["best_layout"])) == (1, 2)
    assert (late["layout_seq"], len(late["best_layout"])) == (2, 3)


def test_only_the_best_waiting_layout_is_sent():
    """Vài cách tốt hơn tới giữa hai lần gửi: chỉ gửi cách tốt nhất, số thứ tự tăng một."""
    reporter, clock = _reporter()
    reporter.layout_done(_row_of(1))
    reporter.snapshot()
    for count in (2, 4, 3):
        reporter.layout_done(_row_of(count))
    clock.advance(2)

    snap = reporter.snapshot()

    assert snap["layout_seq"] == 2 and len(snap["best_layout"]) == 4


def test_a_layout_that_is_not_better_is_not_sent():
    reporter, clock = _reporter()
    reporter.layout_done(_row_of(3))
    first = reporter.snapshot()
    clock.advance(8)

    reporter.layout_done(_row_of(2))
    reporter.layout_done(_row_of(3))

    snap = reporter.snapshot()
    assert (snap["layout_seq"], snap["best_layout"]) == (1, first["best_layout"])


def test_a_better_search_number_keeps_the_layout():
    """Chuỗi tìm kiếm chỉ báo số, cách xếp của nó chưa qua kiểm: hình vẫn là cách đã gửi."""
    reporter, clock = _reporter()
    reporter.layout_done(_row_of(2))
    reporter.stage(IMPROVING, "SA")
    first = reporter.snapshot()
    clock.advance(8)

    reporter.search(_sample(900, 4, 61, 200, elapsed=8))

    snap = reporter.snapshot()
    assert snap["trace"][-1][1:] == [4, 61, 200]
    assert (snap["layout_seq"], snap["best_layout"]) == (1, first["best_layout"])


# ------------------------------------------------------------------------------------------------------- gói
def test_six_hundred_boxes_are_the_most_that_is_sent():
    assert MAX_BOXES == 600
    allowed, _ = _reporter(600)
    allowed.layout_done(_row_of(600))
    too_many, _ = _reporter(601)
    too_many.layout_done(_row_of(601))

    assert len(allowed.snapshot()["best_layout"]) == 600
    snap = too_many.snapshot()
    assert not KEYS & set(snap) and snap["best_placed_count"] == 601


def test_the_largest_package_stays_under_25_kb():
    reporter, _ = _reporter(600)
    reporter.layout_done(_layout(*(
        _box(f"P{i}", x=1100.1, y=230.2, z=210.3, size=(120.5, 100.5, 110.5)) for i in range(600))))

    assert len(json.dumps(reporter.snapshot()["best_layout"])) <= 25 * 1024


def test_a_package_keeps_its_place_in_the_array():
    """Nơi đọc nhận ra một kiện bằng chỗ của nó trong mảng: kiện còn lại giữ chỗ, kiện mới lấp chỗ trống rồi nối cuối."""
    reporter, clock = _reporter(5)
    reporter.layout_done(_layout(_box("P0", x=0), _box("P1", x=50), _box("P2", x=100)))
    reporter.snapshot()
    clock.advance(8)

    reporter.layout_done(_layout(_box("P4", x=10), _box("P2", x=20), _box("P3", x=30), _box("P0", x=40)))

    snap = reporter.snapshot()
    assert snap["layout_seq"] == 2
    assert [(row[0], row[6]) for row in snap["best_layout"]] == [(400, 1), (100, 1), (200, 1), (300, 2)]


@pytest.mark.parametrize("bad", [
    _box("LẠ", x=50),                       # kiện không có trong bài: không biết điểm giao
    _box("P0", x=50),                       # trùng mã với kiện kia
    _box("P1", x=-3),                       # ngoài lòng thùng
    _box("P1", x=50, size=(0, 40, 30)),
    _box("P1", x=float("nan")),
], ids=["unknown", "duplicate", "negative", "flat", "nan"])
def test_a_layout_with_a_bad_box_is_never_sent(bad):
    """Gói thiếu một kiện là hình khác số kiện đang hiện. Số tiến độ, gói trước và gói sau không bị kéo theo."""
    reporter, clock = _reporter()
    reporter.layout_done(_row_of(1))
    first = reporter.snapshot()
    clock.advance(8)
    reporter.layout_done(_layout(_box("P0"), bad))

    snap = reporter.snapshot()
    reporter.layout_done(_row_of(3))
    after = reporter.snapshot()

    assert snap["layouts_tried"] == 2 and snap["best_placed_count"] == 2
    assert (snap["layout_seq"], snap["best_layout"]) == (1, first["best_layout"])
    assert (after["layout_seq"], len(after["best_layout"])) == (2, 3)


# ------------------------------------------------------------------------------------------------- ghi cùng số của gói
def test_a_new_layout_always_comes_with_its_own_numbers():
    """Bộ giải báo một cách tốt hơn đúng lúc thread ghi đang chụp: số và hình của gói mới vẫn là của một cách."""
    now, while_taking = [0], []

    def clock():                                             # snapshot xem giờ sau khi đã đọc các số, trước khi dựng gói
        if while_taking:
            while_taking.pop()()
        return now[0]

    reporter = LayoutReporter(_packages(4), clock=clock)
    reporter.stage(BUILDING, "EP_DBLF")
    reporter.layout_done(_row_of(2))
    assert reporter.snapshot()["layout_seq"] == 1
    now[0] = 5
    reporter.layout_done(_row_of(3))
    solver = threading.Thread(target=reporter.layout_done, args=(_row_of(4),))
    while_taking.append(lambda: (solver.start(), solver.join(0.2)))

    snap = reporter.snapshot()
    solver.join()

    assert (snap["layout_seq"], len(snap["best_layout"])) == (2, 3)
    assert (snap["best_placed_count"], snap["best_used_length_cm"]) == (3, 150)
    assert snap["trace"][-1][1:] == [3, 50.0, 150]


class _LockThatLetsTheWriterIn:
    """Khoá của bộ báo mà cứ nhả hẳn là thread ghi chụp ngay: lúc sớm nhất nó xen vào được."""

    def __init__(self, lock, write):
        self._lock, self._write, self._depth = lock, write, 0

    def __enter__(self):
        self._lock.acquire()
        self._depth += 1

    def __exit__(self, *_):
        self._depth -= 1
        self._lock.release()
        if self._depth == 0 and self._write is not None:
            write, self._write = self._write, None           # lần chụp cũng lấy khoá này: không gọi lồng nhau
            write()
            self._write = write


def test_the_writer_never_meets_new_numbers_before_their_layout():
    now = itertools.count(step=10)                           # mỗi lần xem giờ đã qua mười giây: lần chụp nào cũng tới hạn
    reporter = LayoutReporter(_packages(4), clock=lambda: next(now))
    reporter.stage(BUILDING, "EP_DBLF")
    written = []
    reporter._lock = _LockThatLetsTheWriterIn(reporter._lock, lambda: written.append(reporter.snapshot()))

    for count in (2, 3, 4):
        reporter.layout_done(_row_of(count))

    assert [(snap["layout_seq"], len(snap["best_layout"]), snap["best_placed_count"], snap["best_used_length_cm"])
            for snap in written] == [(1, 2, 2, 100), (2, 3, 3, 150), (3, 4, 4, 200)]


def test_a_layout_that_failed_to_write_is_written_at_the_next_beat():
    reporter, _ = _reporter()
    results = [False, RuntimeError("mất kết nối"), True]
    written = []

    def write(payload):
        written.append(payload)
        result = results[len(written) - 1]
        if isinstance(result, Exception):
            raise result
        return result

    writer = ProgressWriter(reporter, write, clock=lambda: "bây giờ")
    reporter.layout_done(_row_of(2))

    assert [writer.flush() for _ in range(4)] == [False, False, True, False]
    assert [(payload["layout_seq"], len(payload["best_layout"])) for payload in written] == [(1, 2)] * 3


@pytest.mark.parametrize("flushed", [True, False], ids=["written", "still-waiting"])
def test_saving_drops_the_layout(flushed):
    reporter, _ = _reporter()
    writer, written = _writer(reporter)
    reporter.layout_done(_row_of(2))
    reporter.stage(SELECTING)
    if flushed:
        writer.flush()

    reporter.stage(SAVING)
    writer.flush()

    assert written[-1]["stage"] == SAVING and not KEYS & set(written[-1])
    assert written[-1]["best_placed_count"] == 2


# ------------------------------------------------------------------------------------------------------- công tắc
def _payloads(monkeypatch, enabled):
    """Mọi lần ghi tiến độ của một job đi hết các giai đoạn qua runner thật; ghi ngay sau mỗi bước, không chờ nhịp."""
    if enabled is not None:
        monkeypatch.setattr(settings, "R3_PROGRESS_LAYOUT_ENABLED", enabled)
    protocol = Mock(heartbeat_seconds=5)
    protocol.begin.return_value = True
    protocol.write_progress.return_value = True
    harness = RunnerHarness()

    def solve(problem):
        beat = ProgressWriter(job_progress.current(), lambda payload: protocol.write_progress(None, None, payload))
        for step in (
            lambda: job_progress.stage(BUILDING, "EP_DBLF"),
            lambda: job_progress.layout_done(_layout(_box("1"), _box("2", x=50))),
            lambda: job_progress.stage(IMPROVING, "SA"),
            lambda: job_progress.search(_sample(10, 3, 60, 150)),
            lambda: job_progress.stage(SELECTING),
        ):
            step()
            beat.flush()
        return EngineOptimizationResponse(placements=[])

    harness._run(harness._runner(solve), protocol)
    protocol.finalize.assert_called_once()
    return [call.args[2] for call in protocol.write_progress.call_args_list]


def test_the_switch_is_off_by_default():
    assert Settings.model_fields["R3_PROGRESS_LAYOUT_ENABLED"].default is False


def test_nothing_about_layouts_is_written_while_the_switch_is_off(monkeypatch):
    payloads = _payloads(monkeypatch, enabled=None)

    assert payloads[-1]["stage"] == SAVING
    assert not any(KEYS & set(payload) for payload in payloads)


def test_the_switch_sends_the_layout_and_saving_removes_it(monkeypatch):
    payloads = _payloads(monkeypatch, enabled=True)

    assert payloads[-1]["stage"] == SAVING and not KEYS & set(payloads[-1])
    with_layout = [payload for payload in payloads if "best_layout" in payload]
    assert [payload["stage"] for payload in with_layout] == [BUILDING, IMPROVING, IMPROVING, SELECTING]
    assert with_layout[0]["layout_seq"] == 1
    assert with_layout[0]["best_layout"] == [[0, 0, 0, 500, 400, 300, 2], [500, 0, 0, 500, 400, 300, 1]]


def test_the_switch_adds_two_keys_and_changes_no_number(monkeypatch):
    def numbers(enabled):
        return [{key: [point[1:] for point in value] if key == "trace" else value     # bỏ giờ của từng điểm
                 for key, value in payload.items() if key not in KEYS | {"updated_at"}}
                for payload in _payloads(monkeypatch, enabled)]

    assert numbers(True) == numbers(False)


# --------------------------------------------------------------------------------- cả lần chạy: gửi không đổi kết quả
@pytest.mark.parametrize("name", ["basic-j-chat", "pro-v1", "ultimate-j"])
def test_sending_layouts_never_changes_the_result(name, monkeypatch):
    """Thread ghi chụp liên tục và dựng gói ngay khi có cách tốt hơn, trong lúc bộ giải đang chạy."""
    case = CASE[name]
    set_case_flags(monkeypatch, case)
    patch_search(monkeypatch)
    monkeypatch.setattr(search_progress, "SAMPLE_SECONDS", 0.0)
    plain = dump(run(case))
    monkeypatch.setattr(progress_layout, "MIN_SECONDS", 0.0)
    reporter = LayoutReporter(bai(case[1], **case[2]).packages)
    writer, written = _writer(reporter)
    writer.interval = 0.001
    stop = threading.Event()
    beats = threading.Thread(target=writer.loop, args=(stop,))
    beats.start()
    try:
        sending = dump(_with_reporter(reporter, lambda: run(case)))
    finally:
        stop.set()
        beats.join()

    assert sending == plain
    assert any("best_layout" in payload for payload in written)
    snap = reporter.snapshot()
    placed, length = snap["trace"][-1][1], snap["trace"][-1][3]
    assert snap["layout_seq"] >= 1 and len(snap["best_layout"]) == placed
    assert max(row[0] + row[3] for row in snap["best_layout"]) == pytest.approx(length * 10, abs=1)
