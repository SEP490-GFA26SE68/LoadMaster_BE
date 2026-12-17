"""
Lý do đặt và số đo của từng chỗ đặt (spec 7.3) — dữ liệu cho màn hình và trợ lý Lumo giải thích, không để mô hình ngôn
ngữ đoán. Review 3: dùng cho mọi phương án (review3_plans.finish).

Mọi mã và số SUY TỪ PHƯƠNG ÁN CUỐI (không phải nhật ký của bộ giải):
  BOTTOM_HIGH_CAPACITY   kiện đang đỡ kiện khác;
  HEAVY_LOW              kiện nằm sàn và thuộc 25 % kiện nặng nhất của phương án;
  PINNED                 kiện ghim.
Số đo: tỉ lệ đỡ = diện tích đáy được đỡ / diện tích đáy (1 khi nằm sàn), khoảng cách tới cửa = L − (x + l).
Review 3 không vùng điểm giao, không luật kiện bắt buộc, không áp lực kg/m²: không mã ZONE_STOP_n / OUT_OF_ZONE_NO_SPACE /
MUST_LOAD; `stack_pressure_kg_m2`, `top_load_capacity_kg_m2` luôn None (trường giữ cho hợp đồng với Java).
"""
from __future__ import annotations

from app.dto.optimization.engine.engine_response import PlacementData
from app.service.optimize.constraint_engine import ConstraintEngine

EPS = ConstraintEngine.EPSILON


def _transfer(placements, weights, obstacles):
    """(tải nhận từ trên, diện tích mặt trên chịu tải cm², diện tích đáy được đỡ cm²)."""
    n = len(placements)
    received = [0.0] * n
    loaded_area = [0.0] * n
    supported_area = [0.0] * n
    for top_idx in sorted(range(n), key=lambda i: float(placements[i].z), reverse=True):
        top = placements[top_idx]
        if float(top.z) <= EPS:
            continue
        supports = []
        for bottom_idx, bottom in enumerate(placements):
            if bottom_idx == top_idx or abs(float(bottom.z) + float(bottom.packed_h) - float(top.z)) > EPS:
                continue
            ox = max(0.0, min(float(top.x + top.packed_l), float(bottom.x + bottom.packed_l)) - max(float(top.x), float(bottom.x)))
            oy = max(0.0, min(float(top.y + top.packed_w), float(bottom.y + bottom.packed_w)) - max(float(top.y), float(bottom.y)))
            if ox * oy > EPS:
                supports.append((bottom_idx, ox * oy))
        for obstacle in obstacles or []:
            if not obstacle.load_bearing or abs(obstacle.z + obstacle.height - top.z) > EPS:
                continue
            dx = max(0.0, min(top.x + top.packed_l, obstacle.x + obstacle.length) - max(top.x, obstacle.x))
            dy = max(0.0, min(top.y + top.packed_w, obstacle.y + obstacle.width) - max(top.y, obstacle.y))
            if dx * dy > EPS:
                supports.append((None, dx * dy))
        total = sum(a for _, a in supports)
        supported_area[top_idx] = total
        if total <= 0:
            continue
        load = weights[top_idx] + received[top_idx]
        for bottom_idx, area in supports:
            if bottom_idx is not None:
                received[bottom_idx] += load * area / total
                loaded_area[bottom_idx] += area
    return received, loaded_area, supported_area


def annotate_placements(problem, placements: list[PlacementData]) -> list[PlacementData]:
    if not placements:
        return []
    vt = problem.vehicle
    pk = {str(p.id): p for p in problem.packages}
    weights = [float(pk[str(p.package_id)].weight) for p in placements]
    received, _, supported_area = _transfer(placements, weights, vt.obstacles)
    heavy = sorted(weights)[int(0.75 * (len(weights) - 1))] if weights else 0.0
    out = []
    for i, p in enumerate(placements):
        codes = []
        if p.pinned:
            codes.append("PINNED")
        if received[i] > EPS:
            codes.append("BOTTOM_HIGH_CAPACITY")
        if float(p.z) <= EPS and weights[i] >= heavy and len(weights) >= 4:
            codes.append("HEAVY_LOW")
        base = float(p.packed_l) * float(p.packed_w)
        out.append(p.model_copy(update={
            "reason_codes": codes,
            "stack_pressure_kg_m2": None,
            "top_load_capacity_kg_m2": None,
            "support_ratio": 1.0 if float(p.z) <= EPS else round(min(supported_area[i] / base, 1.0), 4),
            "distance_to_door_cm": round(float(vt.inner_l) - (float(p.x) + float(p.packed_l)), 3),
        }))
    return out
