"""Bài thử cố định cho các test Review 3 (giai đoạn 1, cờ PACKING_REVIEW3): dựng từ hạt giống, không ngẫu nhiên theo giờ.

`bai(seed, ...)` → ProblemRequest; `chup(result)` → bản tóm gọn để so "trước / sau" (chỗ đặt mọi phương án A / B / C,
số kiện chưa xếp, tải trục, trọng tâm). Đơn vị cm, kg.
"""
from __future__ import annotations

import random

from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, StopData, VehicleData

AXLES = dict(front_axle_x=-100.0, rear_axle_x=330.0, front_axle_limit_kg=2600.0, rear_axle_limit_kg=4400.0,
             empty_front_axle_load_kg=1700.0, empty_rear_axle_load_kg=1100.0)


def xe(axles: bool = True, **kw) -> VehicleData:
    data = dict(inner_l=420.0, inner_w=200.0, inner_h=200.0, door_w=200.0, door_h=200.0, max_payload_kg=3500.0,
                max_cog_offset_ratio=0.15)
    if axles:
        data.update(AXLES)
    data.update(kw)
    return VehicleData(**data)


def bai(seed: int, n: int = 16, stops: int = 3, axles: bool = True, extras: bool = False,
        algorithm: str | None = None, time_limit: int = 30) -> ProblemRequest:
    """`extras`: thêm dữ liệu của các luật Review 3 bỏ (bắt buộc xếp, độ ưu tiên, mức dễ vỡ, σ, ρ, số tầng, nhóm)."""
    rng = random.Random(seed)
    packages = []
    for i in range(n):
        l, w, h = (float(rng.randrange(30, 91, 5)) for _ in range(3))
        weight = float(rng.randrange(8, 60))
        kw = dict(max_stack_weight_kg=float(rng.choice([0, 60, 150, 300])), fragile=rng.random() < 0.1,
                  allowed_rotations=[0, 1] if rng.random() < 0.6 else [0, 1, 2, 3, 4, 5], rotation_allowed=True)
        if extras:
            kw.update(must_load=rng.random() < 0.2, priority=rng.randrange(0, 5), fragility_level=rng.randrange(0, 6),
                      top_load_capacity_kg_m2=float(rng.choice([200, 800, 3000])),
                      min_support_ratio=rng.choice([0.6, 0.8, 0.95]), max_layers=rng.choice([None, 2, 3]),
                      packing_group=rng.choice([None, "g1", "g2"]))
        packages.append(PackageData(id=f"P{i:02d}", l=l, w=w, h=h, weight=weight,
                                    stop_index=1 + i % stops, **kw))
    return ProblemRequest(vehicle=xe(axles), packages=packages,
                          stops=[StopData(id=f"S{s}", sequence=s) for s in range(1, stops + 1)],
                          time_limit_sec=time_limit, algorithm_name=algorithm)


def _plan(result) -> dict:
    m = result.metrics
    return {
        "placements": [[str(p.package_id), round(p.x, 4), round(p.y, 4), round(p.z, 4), int(p.rotation_type)]
                       for p in result.placements],
        "unplaced": sorted([str(u.package_id), *u.violated_constraints] for u in result.unplaced),
        "metrics": [m.packed_count, m.cog_x, m.cog_y, m.front_axle_load, m.rear_axle_load],
    }


def chup(result) -> dict:
    out = _plan(result)
    out["candidates"] = [[c.label, c.duplicate_of, _plan(c.result)] for c in result.candidates]
    return out


# Các ca của test "cờ tắt: y như trước" (chụp trước khi sửa, tests/fixtures/review3_truoc.json):
# (tên, hạt giống, tham số bai(), cờ settings, cách chạy: "candidates" = solve_candidates, "ep" = solve_in_process).
CASES = [
    ("v1-basic-a", 11, {}, {}, "candidates"),
    ("v1-basic-b", 12, {"n": 22, "stops": 2}, {}, "candidates"),
    ("v1-ep", 13, {}, {}, "ep"),
    ("v2j-basic", 14, {"extras": True}, {"PHYSICS_RULES_V2": True, "PLAN_SCORE_J": True}, "candidates"),
    ("v2j-basic-b", 15, {"extras": True, "n": 20}, {"PHYSICS_RULES_V2": True, "PLAN_SCORE_J": True}, "candidates"),
    ("v2-ep", 16, {"extras": True}, {"PHYSICS_RULES_V2": True}, "ep"),
    ("v1-khong-truc", 17, {"axles": False}, {}, "candidates"),
]


def chay(case, client=None):
    """Chạy một ca của CASES (cờ settings đặt bằng monkeypatch ở nơi gọi)."""
    from app.service.optimize.optimization_client import OptimizationClient

    _, seed, kw, _, mode = case
    client = client or OptimizationClient(engine_url="")
    problem = bai(seed, **kw)
    if mode == "ep":
        return _plan(client.solve_in_process(problem))
    return chup(client.solve_candidates(problem))
