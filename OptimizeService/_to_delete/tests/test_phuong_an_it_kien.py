"""Phương án thay thế được thiếu kiện (07/12/2026, quyết định của chủ sản phẩm): khi không còn cách xếp nào đủ số kiện của
cách tốt nhất, B / C lấy cách xếp tốt nhất theo hồ sơ của mình trong các cách thiếu tối đa PLAN_ALTERNATIVE_MAX_FEWER kiện
(mặc định 2), không bao giờ bỏ kiện bắt buộc mà cách tốt nhất đã xếp. Cách đủ kiện luôn được ưu tiên. Không còn cách nào
thì vẫn `duplicate_of` như trước. Màn tự so số kiện của ba phương án để nói "ít hơn n kiện"."""
import pytest

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse
from app.service.optimize.candidate_plans import pick_candidates
from tests.test_phuong_an_khac_nhau import j_of, layouts_one_winner, name_of


@pytest.fixture(autouse=True)
def j_on(monkeypatch):
    monkeypatch.setattr(settings, "PLAN_SCORE_J", True)


def run(problem, *placements):
    return pick_candidates([EngineOptimizationResponse(placements=p) for p in placements], problem.vehicle, problem)


def test_default_allows_two_fewer_packages():
    assert settings.PLAN_ALTERNATIVE_MAX_FEWER == 2


def test_fewer_layout_fills_b_when_no_full_alternative():
    problem, named = layouts_one_winner()
    good = named["good"]
    out = run(problem, good, good[:2])
    assert [len(c.result.placements) for c in out] == [3, 2, 3]
    assert [c.duplicate_of for c in out] == [None, None, "A"]
    b = out[1].result.plan_score
    assert b.best_label == "A"
    assert b.j == pytest.approx(j_of(problem, good[:2], "B"))
    assert b.best_j == pytest.approx(j_of(problem, good, "B"))


def test_full_alternative_beats_fewer_layout():
    problem, named = layouts_one_winner()
    out = run(problem, named["good"], named["good"][:2], named["mid"])
    assert name_of(named, out[1]) == "mid"
    assert [len(c.result.placements) for c in out] == [3, 3, 2]


def test_more_than_limit_fewer_is_not_offered(monkeypatch):
    monkeypatch.setattr(settings, "PLAN_ALTERNATIVE_MAX_FEWER", 1)
    problem, named = layouts_one_winner()
    out = run(problem, named["good"], named["good"][:1])
    assert [len(c.result.placements) for c in out] == [3, 3, 3]
    assert [c.duplicate_of for c in out] == [None, "A", "A"]


def test_limit_zero_keeps_old_rule(monkeypatch):
    monkeypatch.setattr(settings, "PLAN_ALTERNATIVE_MAX_FEWER", 0)
    problem, named = layouts_one_winner()
    out = run(problem, named["good"], named["good"][:2])
    assert [c.duplicate_of for c in out] == [None, "A", "A"]


def test_never_drops_a_must_load_package_the_best_layout_placed():
    problem, named = layouts_one_winner()
    good = named["good"]
    dropped = next(p for p in problem.packages if p.id == good[2].package_id)
    dropped.must_load = True
    out = run(problem, good, good[:2])
    assert [c.duplicate_of for c in out] == [None, "A", "A"]
    keep_must = [good[0], good[2]]
    out = run(problem, good, keep_must)
    assert [len(c.result.placements) for c in out] == [3, 2, 3]
