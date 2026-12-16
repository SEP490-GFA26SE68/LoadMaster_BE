"""Review 3, giai đoạn 2 — bộ dựng không vùng (KE-HOACH-CODE-LAI-REVIEW3 mục 8).

(1) Lỗi vùng giả `__bay__` (bước 0.8): phương án không chia vùng theo điểm giao thì số dỡ-xếp lại là 0, không kiện nào
    mang mã vùng (`ZONE_STOP_n`, `OUT_OF_ZONE_NO_SPACE`), `stop_zone_id` không bao giờ là `"__bay__"` — ở mọi giá trị cờ.
(2) Nhánh EP dự phòng theo thứ tự ba cấp khi PACKING_REVIEW3 bật.
(3) fill_remaining xếp nốt trên cả thùng.
(5) LIFO phía backend (UnloadFeasibilityValidator, cờ bật) trên phương án dựng tay.
(6) Một chuyến chạy trọn qua solve_in_process / solve_candidates với cờ bật.
"""
from __future__ import annotations

import pytest

from app.config.settings import settings
from app.dto.optimization.engine.engine_response import (
    EngineOptimizationResponse,
    MetricsData,
    PlacementData,
    UnplacedData,
)
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData, VehicleData
from app.service.optimize import plan_score
from app.service.optimize.fill_remaining import fill_remaining
from app.service.optimize.optimization_client import OptimizationClient
from tests.review3_bai import bai

BAY = "__bay__"
ZONE_CODES = ("OUT_OF_ZONE_NO_SPACE", "ZONE_STOP_")


@pytest.fixture
def flags(monkeypatch):
    def set_flags(review3=False, v2=False, j=False, lmai=True):
        monkeypatch.setattr(settings, "PACKING_REVIEW3", review3)
        monkeypatch.setattr(settings, "PHYSICS_RULES_V2", v2)
        monkeypatch.setattr(settings, "PLAN_SCORE_J", j)
        monkeypatch.setattr(settings, "OPTIMIZATION_LMAI_BUILDER_ENABLED", lmai)
    set_flags()
    return set_flags


def _client():
    return OptimizationClient(engine_url="")


def _bai_20():
    """Bài như bước 0.8: 20 kiện, 3 điểm giao."""
    return bai(808, n=20, stops=3)


def _no_zone_traces(result):
    assert result.metrics.rehandling_count == 0
    for p in result.placements:
        assert p.stop_zone_id != BAY
        for code in p.reason_codes or []:
            assert not code.startswith(ZONE_CODES), code


FLAG_SETS = [
    dict(),
    dict(j=True),
    dict(v2=True, j=True),
    dict(review3=True),
    dict(review3=True, v2=True, j=True),
]


# ---------- (1) lỗi __bay__ ----------

@pytest.mark.parametrize("kw", FLAG_SETS, ids=[str(k) for k in FLAG_SETS])
def test_ep_khong_con_vung_gia(flags, kw):
    flags(**kw)
    problem = _bai_20()
    res = _client().solve_in_process(problem)
    assert res.placements
    _no_zone_traces(res)
    assert all(p.stop_zone_id is None for p in res.placements)


@pytest.mark.parametrize("lmai", [True, False])
@pytest.mark.parametrize("kw", FLAG_SETS, ids=[str(k) for k in FLAG_SETS])
def test_solve_candidates_khong_con_vung_gia(flags, kw, lmai):
    flags(lmai=lmai, **kw)
    problem = _bai_20()
    res = _client().solve_candidates(problem)
    assert res.placements
    for r in [res] + [c.result for c in res.candidates]:
        _no_zone_traces(r)
        if not lmai:
            assert all(p.stop_zone_id is None for p in r.placements)


@pytest.mark.parametrize("review3", [False, True])
def test_plan_score_s1_bang_0(flags, review3):
    flags(review3=review3, j=True)
    problem = _bai_20()
    res = _client().solve_in_process(problem)
    assert plan_score.rehandling_count(problem, res.placements) == 0
    s1 = next(c for c in plan_score.to_data(plan_score.score(problem, res.placements)).components if c.code == "S1")
    assert s1.value == 0


def test_stop_groups_khong_tra_vung_gia(flags):
    _, zones, package_stop = OptimizationClient._stop_groups(_bai_20())
    assert all(str(z.stop_id) != BAY for z in zones.zones)
    assert set(package_stop.values()) == {"S1", "S2", "S3"}


@pytest.mark.parametrize("review3", [False, True])
def test_fill_remaining_khong_dem_do_xep_lai(flags, review3):
    flags(review3=review3)
    problem = _bai_20()
    client = _client()
    full = client.solve_in_process(problem)
    keep, drop = full.placements[:10], full.placements[10:]
    partial = full.model_copy(update={
        "placements": keep,
        "unplaced": [UnplacedData(package_id=p.package_id, reason="CONSTRAINT_VIOLATED",
                                  violated_constraints=["OPTIMIZATION_TIME_LIMIT_REACHED"]) for p in drop],
    })
    import time
    out = fill_remaining(problem, partial, client, time.monotonic() + 30)
    assert out is not None and len(out.placements) > len(keep)
    assert out.metrics.rehandling_count == 0
    assert all(p.stop_zone_id != BAY for p in out.placements)
