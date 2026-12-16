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


# ---------- (2) thứ tự ba cấp ở nhánh EP dự phòng ----------

from app.service.optimize.build_order import NO_TOP_LOAD, review3_build_key, top_load_rank  # noqa: E402
from app.service.optimize.constraint_engine import ConstraintEngine  # noqa: E402


def _pk(pid, stop, l=50.0, w=50.0, h=50.0, weight=10.0, **kw):
    return PackageData(id=pid, l=l, w=w, h=h, weight=weight, stop_index=stop, allowed_rotations=[0],
                       rotation_allowed=False, **kw)


def test_khoa_ba_cap():
    pkgs = [
        _pk("nho-s1", 1, 30, 30, 30, 5, max_stack_weight_kg=500),
        _pk("yeu-nang-s2", 2, 60, 60, 60, 90),                         # không khai tải trên: đứng sau kiện chịu tải
        _pk("vo-s2", 2, 60, 60, 60, 90, max_stack_weight_kg=900, fragile=True),
        _pk("nen-s2", 2, 40, 40, 40, 20, max_stack_weight_kg=300),
        _pk("nen-nang-s2", 2, 40, 40, 40, 30, max_stack_weight_kg=300),
        _pk("rong-s2", 2, 80, 60, 20, 30, max_stack_weight_kg=300),   # cùng tải, cùng khối lượng, đáy rộng hơn
        _pk("cung-co-b", 3, 50, 40, 30, 10, max_stack_weight_kg=100),
        _pk("cung-co-a", 3, 40, 50, 30, 10, max_stack_weight_kg=100),  # cùng bộ ba kích thước: đi liền nhau theo mã
        _pk("khac-co", 3, 45, 45, 30, 10, max_stack_weight_kg=100),
    ]
    order = [p.id for p in sorted(pkgs, key=review3_build_key)]
    assert order == ["khac-co", "cung-co-a", "cung-co-b",   # đáy 45×45 > 50×40
                     "rong-s2", "nen-nang-s2", "nen-s2", "vo-s2", "yeu-nang-s2",
                     "nho-s1"]
    assert top_load_rank(pkgs[1]) == top_load_rank(pkgs[2]) == NO_TOP_LOAD


def _trial_order(monkeypatch, problem):
    seen = []
    orig = ConstraintEngine.check_all.__func__

    def spy(cls, placement, context):
        if str(placement.package_id) not in seen:
            seen.append(str(placement.package_id))
        return orig(cls, placement, context)

    monkeypatch.setattr(ConstraintEngine, "check_all", classmethod(spy))
    _client().solve_in_process(problem)
    monkeypatch.undo()
    return seen


def test_ep_co_bat_xet_kien_theo_khoa_ba_cap(flags, monkeypatch):
    problem = bai(31, n=24, stops=3)
    flags(review3=True)
    seen = _trial_order(monkeypatch, problem)
    expected = [str(p.id) for p in sorted(problem.packages, key=review3_build_key)]
    assert seen[:len(expected)] == expected


def test_ep_co_tat_giu_thu_tu_cu(flags, monkeypatch):
    problem = bai(31, n=24, stops=3)
    seen = _trial_order(monkeypatch, problem)
    old = [str(p.id) for p in sorted(problem.packages, key=lambda p: (int(p.stop_index or 0), p.l * p.w * p.h, p.weight),
                                     reverse=True)]
    assert seen[:len(old)] == old


# ---------- (5) LIFO phía backend: mô phỏng dỡ trên phương án dựng tay, cờ bật ----------
# Quy ước: X = 0 vách trước, X = L cửa sau; Y ngang thùng; Z từ sàn. Cửa giữa bề rộng thùng: y ∈ [40; 200] khi
# thùng rộng 240, cửa rộng 160. Điểm giao 1 giao trước.

from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator  # noqa: E402

LIFO_CODES = {"LIFO_BLOCKED", "MULTI_DROP_LIFO_VIOLATION"}


def _xe_rong():
    return VehicleData(inner_l=400.0, inner_w=240.0, inner_h=200.0, door_w=160.0, door_h=200.0, max_payload_kg=3000.0)


def _box(pid, stop, x, y, z, l=60.0, w=60.0, h=60.0):
    pkg = _pk(pid, stop, l, w, h, 20.0, max_stack_weight_kg=500.0)
    pl = PlacementData(package_id=pid, x=x, y=y, z=z, packed_l=l, packed_w=w, packed_h=h, rotation_type=0,
                       step_sequence=1)
    return pkg, pl


def _check(boxes):
    pkgs = {p.id: p for p, _ in boxes}
    placements = [pl for _, pl in boxes]
    return UnloadFeasibilityValidator.validate(placements, pkgs, _xe_rong())


def _evaluate(boxes):
    problem = ProblemRequest(vehicle=_xe_rong(), packages=[p for p, _ in boxes],
                             stops=[StopData(id=f"S{s}", sequence=s) for s in (1, 2)], time_limit_sec=30)
    return _client().evaluate_fixed_layout(problem, [pl for _, pl in boxes], "TEST")


@pytest.mark.parametrize("v2", [False, True])
def test_lifo_a_kien_giao_truoc_nam_tren_kien_giao_sau_hop_le(flags, v2):
    flags(review3=True, v2=v2)
    boxes = [_box("SAU", 2, 0.0, 40.0, 0.0), _box("TRUOC", 1, 0.0, 40.0, 60.0)]
    assert _check(boxes).passed
    plan, reason = _evaluate(boxes)
    assert reason is None and len(plan.placements) == 2


@pytest.mark.parametrize("v2", [False, True])
def test_lifo_b_kien_giao_sau_nam_tren_kien_giao_truoc_bi_chan(flags, v2):
    flags(review3=True, v2=v2)
    boxes = [_box("TRUOC", 1, 0.0, 40.0, 0.0), _box("SAU", 2, 0.0, 40.0, 60.0)]
    res = _check(boxes)
    assert not res.passed and res.violation_code in LIFO_CODES
    plan, reason = _evaluate(boxes)
    assert plan is None and reason in LIFO_CODES


@pytest.mark.parametrize("v2", [False, True])
def test_lifo_c_kien_giao_sau_chan_duong_ra_cua_bi_chan(flags, v2):
    flags(review3=True, v2=v2)
    # Kiện giao sau phủ trọn khung cửa (y 40–200), cao 150: kiện giao trước phía sau nó không dịch ngang tránh được,
    # nâng tối đa 50 cm (cửa 200 − cao 150) vẫn chạm.
    boxes = [_box("TRUOC", 1, 0.0, 40.0, 0.0, h=150.0), _box("SAU", 2, 60.0, 40.0, 0.0, w=160.0, h=150.0)]
    res = _check(boxes)
    assert not res.passed and res.violation_code in LIFO_CODES
    plan, reason = _evaluate(boxes)
    assert plan is None and reason in LIFO_CODES


@pytest.mark.parametrize("v2", [False, True])
def test_lifo_d_kien_sat_vach_ngoai_khung_cua_van_do_duoc(flags, v2):
    flags(review3=True, v2=v2)
    # Kiện giao trước nằm hẳn ngoài khung cửa (y 0–40, sát vách trái), gần cửa; kiện giao sau sâu bên trong.
    boxes = [_box("SAU", 2, 0.0, 40.0, 0.0), _box("TRUOC", 1, 300.0, 0.0, 0.0, l=60.0, w=40.0, h=60.0)]
    res = _check(boxes)
    assert res.passed, res.detail
    plan, reason = _evaluate(boxes)
    assert reason is None and len(plan.placements) == 2


# ---------- (6) một chuyến chạy trọn với cờ bật ----------

def _bai_rong(seed=61, n=30, stops=3):
    """Bài rộng chỗ: thùng 400 × 240 × 200 cm, cửa 160 cm (khung cửa y 40–200), kiện chịu tải 500 kg, không dễ vỡ."""
    problem = bai(seed, n=n, stops=stops)
    packages = [p.model_copy(update={"max_stack_weight_kg": 500.0, "fragile": False}) for p in problem.packages]
    return problem.model_copy(update={"vehicle": _xe_rong(), "packages": packages})


def _ngoai_khung_cua(result):
    return [p for p in result.placements if p.y < 40.0 - 1e-6 or p.y + p.packed_w > 200.0 + 1e-6]


def _tron_ven(problem, result):
    assert len(result.placements) == len(problem.packages)
    assert not result.unplaced
    assert result.metrics.rehandling_count == 0
    assert all(p.stop_zone_id != BAY for p in result.placements)
    for p in result.placements:
        for code in p.reason_codes or []:
            assert not code.startswith(ZONE_CODES)
    pkgs = {str(p.id): p for p in problem.packages}
    assert UnloadFeasibilityValidator.validate(list(result.placements), pkgs, problem.vehicle).passed
    # Không vi phạm: kiểm lại cả phương án bằng đúng bước kiểm của service.
    plan, reason = _client().evaluate_fixed_layout(problem, sorted(result.placements, key=lambda p: p.step_sequence),
                                                   "TEST")
    assert reason is None, reason


@pytest.mark.parametrize("v2", [False, True])
def test_chuyen_tron_ven_nhanh_ep_du_phong(flags, v2):
    flags(review3=True, v2=v2)
    problem = _bai_rong()
    res = _client().solve_in_process(problem)
    _tron_ven(problem, res)
    assert all(p.stop_zone_id is None for p in res.placements)
    assert _ngoai_khung_cua(res)   # dùng cả bề rộng thùng, không chỉ khung cửa


# Bộ dựng lmai (bản chép app/ml/lmai) còn xếp trong bề rộng khung cửa (cờ thí nghiệm LMAI_NGOAI_KHUNG_CUA của
# lmai/state.py), nên bài thùng rộng hơn cửa có thể thiếu kiện. Phần lmai của giai đoạn 2 sửa; tới lúc đó không chặt.
LMAI_KHUNG_CUA = pytest.mark.xfail(strict=False, reason="lmai còn giới hạn theo khung cửa — phần lmai giai đoạn 2")


@pytest.mark.parametrize("lmai", [pytest.param(True, marks=LMAI_KHUNG_CUA), False])
@pytest.mark.parametrize("v2,j", [(False, False), (True, True)])
def test_chuyen_tron_ven_qua_solve_candidates(flags, lmai, v2, j):
    flags(review3=True, v2=v2, j=j, lmai=lmai)
    problem = _bai_rong()
    res = _client().solve_candidates(problem)
    for r in [res] + [c.result for c in res.candidates]:
        _tron_ven(problem, r)


@pytest.mark.parametrize("v2,j", [(False, False), (True, True)])
def test_chuyen_tron_ven_duong_lmai_cua_bang_long_thung(flags, v2, j):
    """Đường lmai (mặc định) với cửa bằng lòng thùng: đủ kiện, hợp lệ, không dỡ-xếp lại, không mã vùng."""
    flags(review3=True, v2=v2, j=j, lmai=True)
    problem = _bai_rong()
    problem = problem.model_copy(update={"vehicle": problem.vehicle.model_copy(update={"door_w": 240.0})})
    res = _client().solve_candidates(problem)
    assert res.algorithm_name
    for r in [res] + [c.result for c in res.candidates]:
        _tron_ven(problem, r)
