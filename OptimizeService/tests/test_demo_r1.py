"""Năm bài demo của spec mục 11 (phần ràng buộc cứng) với luật mới PHYSICS_RULES_V2.

Bài nằm ở tests/fixtures/demo_r1/*.json (sinh bằng LoadMaster_AI/do-b0/m4/tao_demo_r1.py; mỗi file có `_ghi_chu`
ghi kết quả mong đợi). Test chạy một lượt bộ dựng (solve_in_process, cách xếp mặc định) để không chạm hạn thời gian:
kết quả không phụ thuộc tốc độ máy.
"""
import json
import time
from pathlib import Path

import pytest

from app.constant.optimization import violation_codes as VC
from app.dto.optimization.engine.engine_response import PlacementData
from app.dto.optimization.engine.problem_request import ProblemRequest
from app.service.optimize.constraint_engine import ConstraintEngine as CE
from app.service.optimize.load_balance_search import validate_plan
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator

DEMO = Path(__file__).parent / "fixtures" / "demo_r1"


def load(name):
    data = json.loads((DEMO / f"{name}.json").read_text(encoding="utf-8"))
    data.pop("_ghi_chu")
    return ProblemRequest(**data)


def solve(request):
    started = time.monotonic()
    result = OptimizationClient().solve_in_process(request)
    assert time.monotonic() - started < request.time_limit_sec / 2, "demo must not depend on the deadline"
    return result


def assert_valid(result, request):
    packages = {str(p.id): p for p in request.packages}
    assert validate_plan(result.placements, request.vehicle, packages, time.monotonic() + 60) == []
    placed = {str(p.package_id) for p in result.placements}
    assert placed | {str(u.package_id) for u in result.unplaced} == set(packages)
    return packages


def test_demo1_mixed_sizes_all_loaded():
    request = load("1-hon-hop-nhieu-co")
    result = solve(request)
    assert_valid(result, request)
    assert len(result.placements) == 30 and result.unplaced == []


def test_demo3_five_stops_unload_in_order():
    request = load("3-nam-diem-giao")
    result = solve(request)
    packages = assert_valid(result, request)
    assert len(result.placements) == 20
    unload = UnloadFeasibilityValidator.validate(result.placements, packages, request.vehicle)
    assert unload.passed
    stop = {str(p.id): p.stop_index for p in request.packages}
    order = [stop[k] for k in unload.unload_sequence]
    assert order == sorted(order)  # dỡ theo thứ tự điểm giao 1 → 5 (ca bị chặn → LIFO_BLOCKED: test_luat_vat_ly_v2)


# ---------------------------------------------------------------------------------------------- J (M6, spec 6 + 11)
# Số chốt bằng máy trên phương án một lượt ở trên, hồ sơ "default" (trọng số chốt 26/11/2026, Q-D4). Đổi bộ dựng thì chạy lại và
# cập nhật cùng lúc với số kiện ở các test trên.
DEMO_J = {
    "1-hon-hop-nhieu-co": (0.0, 0.164005, 58.071831),
    "2-nang-va-sigma-thap": (0.0, 0.220879, 145.289754),
    "3-nam-diem-giao": (0.0, 0.172766, 48.69098),
    "4-don-lech": (0.0, 0.147756, 51.480428),
    "5-vuot-suc-chua": (0.0, 0.147619, 46.782737),
}

