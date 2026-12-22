"""A / B / C là ba cách xếp khác nhau khi job có đủ cách xếp (04/12/2026, quyết định của chủ sản phẩm: hội đồng phải thấy
ba phương án khác nhau). Hồ sơ nào có cách xếp tốt nhất đã thuộc nhãn đứng trước thì lấy cách tốt nhất kế tiếp theo chính
hồ sơ đó — ưu tiên cách đủ kiện; thiếu kiện xem test_phuong_an_it_kien.py — và điểm của nó ghi lại nhãn + J của cách tốt nhất (`best_label`, `best_j`) để màn
nói thật. Không còn cách xếp nào khác thì vẫn ghi `duplicate_of` như trước."""
import pytest

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import EngineOptimizationResponse
from app.service.optimize import plan_score as PS
from app.service.optimize.candidate_plans import pick_candidates
from tests.test_plan_score_j import at, hand_example, pkg  # noqa: F401


@pytest.fixture(autouse=True)
def j_on(monkeypatch):
    monkeypatch.setattr(settings, "PLAN_SCORE_J", True)


def layouts_one_winner():
    """Bốn cách xếp đủ 3 kiện của bài tính tay (kiện C và B đổi chỗ). J theo hồ sơ A / B / C (04/12/2026):
      good  72,92 / 58,08 / 62,23   — thắng ở cả ba hồ sơ;
      mid   71,34 / 55,58 / 45,81   — nhì theo A và B;
      rear  69,10 / 17,92 / 51,53   — nhì theo C;
      wide  63,09 / 39,75 / −3,94   — chỉ hồ sơ B còn chấp nhận."""
    problem, _ = hand_example()
    a, b, c = problem.packages
    return problem, {
        "good": [at(a), at(b, x=280, y=100), at(c, x=0, y=100)],
        "mid": [at(a), at(b, x=280, y=100), at(c, x=100, y=100)],
        "rear": [at(a), at(b, x=300, y=100), at(c, x=100)],
        "wide": [at(a), at(b, x=280, y=100), at(c, x=200, y=100)],
    }


def j_of(problem, placements, code):
    return PS.score(problem, placements, PS.profiles()[code]).j


def ranked(problem, named, code):
    return sorted(named, key=lambda n: -j_of(problem, named[n], code))


def name_of(named, candidate):
    got = [(p.package_id, p.x, p.y, p.z) for p in candidate.result.placements]
    return next(n for n, pls in named.items() if [(p.package_id, p.x, p.y, p.z) for p in pls] == got)


def test_precondition_one_layout_wins_every_profile():
    problem, named = layouts_one_winner()
    assert ranked(problem, named, "A") == ["good", "mid", "rear", "wide"]
    assert ranked(problem, named, "B") == ["good", "mid", "wide", "rear"]
    assert ranked(problem, named, "C") == ["good", "rear", "mid", "wide"]
    assert j_of(problem, named["good"], "B") == pytest.approx(58.08, abs=0.01)   # số ở docstring là số đã chạy


def test_three_different_layouts_when_one_wins_every_profile():
    problem, named = layouts_one_winner()
    out = pick_candidates([EngineOptimizationResponse(placements=named[n]) for n in ("rear", "mid", "good")],
                          problem.vehicle, problem)
    picked = [name_of(named, c) for c in out]
    assert picked == ["good", "mid", "rear"]      # B lấy nhì theo B, C lấy nhì theo C
    assert [c.duplicate_of for c in out] == [None, None, None]


def test_alternative_keeps_its_own_score_and_names_the_winner():
    problem, named = layouts_one_winner()
    out = pick_candidates([EngineOptimizationResponse(placements=named[n]) for n in ("rear", "mid", "good")],
                          problem.vehicle, problem)
    a, b, c = (x.result.plan_score for x in out)
    assert (a.best_label, a.best_j) == (None, None)
    for code, score, cand in (("B", b, out[1]), ("C", c, out[2])):
        assert score.profile == code
        assert score.j == pytest.approx(j_of(problem, cand.result.placements, code))
        assert score.best_label == "A"
        assert score.best_j == pytest.approx(j_of(problem, named["good"], code))
        assert score.best_j > score.j


def test_no_other_layout_left_is_still_a_duplicate():
    problem, named = layouts_one_winner()
    out = pick_candidates([EngineOptimizationResponse(placements=named[n]) for n in ("mid", "good")],
                          problem.vehicle, problem)
    assert [name_of(named, c) for c in out] == ["good", "mid", "good"]
    assert [c.duplicate_of for c in out] == [None, None, "A"]
    assert out[2].result.plan_score.best_label is None


def test_same_placements_twice_is_not_another_layout():
    problem, named = layouts_one_winner()
    out = pick_candidates([EngineOptimizationResponse(placements=named["good"]),
                           EngineOptimizationResponse(placements=list(named["good"]))], problem.vehicle, problem)
    assert [c.duplicate_of for c in out] == [None, "A", "A"]


def test_limit_zero_never_places_fewer_packages(monkeypatch):
    monkeypatch.setattr(settings, "PLAN_ALTERNATIVE_MAX_FEWER", 0)
    problem, named = layouts_one_winner()
    out = pick_candidates([EngineOptimizationResponse(placements=named["good"][:2]),
                           EngineOptimizationResponse(placements=named["good"])], problem.vehicle, problem)
    assert all(len(c.result.placements) == 3 for c in out)
    assert [c.duplicate_of for c in out] == [None, "A", "A"]


def test_profile_with_its_own_best_layout_has_no_winner_note():
    """Không có `good`: A chọn `mid`; B cũng thích `mid` nhất nên lấy `wide`; C thích `rear` nhất và `rear` còn trống —
    C không phải phương án thay thế, không có gì để ghi."""
    problem, named = layouts_one_winner()
    out = pick_candidates([EngineOptimizationResponse(placements=named[n]) for n in ("wide", "rear", "mid")],
                          problem.vehicle, problem)
    assert [name_of(named, c) for c in out] == ["mid", "wide", "rear"]
    assert [c.result.plan_score.best_label for c in out] == [None, "A", None]
    assert [c.duplicate_of for c in out] == [None, None, None]
