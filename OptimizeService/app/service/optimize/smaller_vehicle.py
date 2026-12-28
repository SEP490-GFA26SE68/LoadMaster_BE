"""
Review 3 giai đoạn 5 — lớp 3: thử xe nhỏ hơn liền trước trong job Ultimate (E:/SEP490/_fix/r3/gd5/thiet-ke.md G9, G10).

Java chọn xe (xe lớn nhất trong các xe nhỏ hơn xe của chuyến, rảnh ở kho xuất phát, qua lớp 1) và gửi `smaller_vehicle_id`
khi tạo job (chỉ gói ULTIMATE, không ghim kiện). Bài với xe đó được dựng cùng lúc với bài của job (V2: nằm
trong bản chụp `problem_json`, khoá "smaller_vehicle"; `ProblemRequest.model_validate_json` bỏ qua khoá lạ nên phần
chính đọc đúng bài như trước).

Chạy SAU phần chính, trên một bản sao bài đổi xe; KHÔNG đổi kết quả chính. Ngân sách thêm `R3_ULTIMATE_SMALLER_SEC`
(M9 + bước 4.4 + một chuỗi Lumo Ultimate không kho, như phần tìm kiếm của gói Ultimate), bỏ qua khi giờ còn lại của job
(mốc `time_limit_sec` kể từ lúc bắt đầu giải) ít hơn mốc đó. Xếp đủ thì thêm một mục vào cột `data_warnings` của job:
{"code": "SMALLER_VEHICLE_FITS", "package_ids": [], "vehicle_id": "<id>", "placed": n, "total": n}. Không lưu phương án.
"""
from __future__ import annotations

import json
import logging
import time
from typing import Optional

from pydantic import BaseModel

from app.config.settings import settings
from app.dto.optimization.engine.problem_request import ProblemRequest, VehicleData
from app.service.optimize import job_progress

logger = logging.getLogger(__name__)

WARNING_CODE = "SMALLER_VEHICLE_FITS"
KEY = "smaller_vehicle"
ULTIMATE_ALGORITHM = "EP_DBLF_GA_AI"

# Chỉ cho test: chuỗi Lumo Ultimate dừng sau từng ấy lượt thay vì theo giờ (tất định). None: theo giờ.
MAX_EVALS: Optional[int] = None


class SmallerVehicleData(BaseModel):
    vehicle_id: str
    vehicle: VehicleData


class ProblemWithSmallerVehicle(ProblemRequest):
    """Bài của job kèm xe nhỏ hơn — chỉ để mang qua bản chụp V2; phần chính luôn giải trên `ProblemRequest` thuần."""
    smaller_vehicle: Optional[SmallerVehicleData] = None


def attach(problem: ProblemRequest, smaller: Optional[SmallerVehicleData]) -> ProblemRequest:
    if smaller is None:
        return problem
    return ProblemWithSmallerVehicle(**{name: getattr(problem, name) for name in ProblemRequest.model_fields},
                                     smaller_vehicle=smaller)


def split(problem: ProblemRequest) -> tuple[ProblemRequest, Optional[SmallerVehicleData]]:
    """(bài thuần của phần chính, xe nhỏ hơn hoặc None)."""
    if not isinstance(problem, ProblemWithSmallerVehicle):
        return problem, None
    base = ProblemRequest(**{name: getattr(problem, name) for name in ProblemRequest.model_fields})
    return base, problem.smaller_vehicle


def from_json(problem_json: Optional[str]) -> Optional[SmallerVehicleData]:
    """Xe nhỏ hơn trong bản chụp V2; không có hoặc hỏng → None (lớp 3 không bao giờ làm hỏng job)."""
    if not problem_json or f'"{KEY}"' not in problem_json:
        return None
    try:
        data = json.loads(problem_json).get(KEY)
        return SmallerVehicleData.model_validate(data) if data else None
    except Exception as exc:  # noqa: BLE001
        logger.warning("Lớp 3: không đọc được xe nhỏ hơn trong bản chụp: %s", type(exc).__name__)
        return None


def applies(problem: ProblemRequest, smaller: Optional[SmallerVehicleData], client) -> bool:
    """Gói Ultimate, không ghim kiện, bộ giải nội bộ (engine ngoài không chạy lmai ở đây)."""
    return (smaller is not None and problem.algorithm_name == ULTIMATE_ALGORITHM
            and not problem.pinned and getattr(client, "http_client", None) is None
            and not getattr(client, "engine_url", None))


def try_smaller(problem: ProblemRequest, smaller: SmallerVehicleData, client, end: float,
                max_evals: Optional[int] = None) -> dict:
    """Xếp thử bài trên xe nhỏ hơn tới `end` (time.monotonic): M9 (+ bước 4.4) rồi, khi chưa đủ, một chuỗi Lumo
    Ultimate không kho (`review3_plans.run_chain`). Mọi cách xếp đều qua luật của service. Trả
    {"vehicle_id", "placed", "total", "fits"}."""
    from app.ml.lmai import r3_plan
    from app.service.optimize import review3_plans
    from app.service.optimize.lmai_builder import build_layouts

    problem_s = problem.model_copy(update={"vehicle": smaller.vehicle})
    total = len(problem_s.packages)
    out = {"vehicle_id": smaller.vehicle_id, "placed": 0, "total": total, "fits": False}
    if not total or r3_plan.unfit_reasons(review3_plans.lm_problem(problem_s)):
        return out
    built = build_layouts(problem_s, client, end)
    layouts = list(built.layouts)
    if built.lm_results and time.monotonic() < end:
        layouts += review3_plans.improved_layouts(client, problem_s, built, end)
    placed = max((len(layout.placements or []) for layout in layouts), default=0)
    if placed < total and built.lm_results and (max_evals is not None or time.monotonic() < end):
        meta = review3_plans.run_chain(problem_s, client, built, end, "lumo-u", max_evals=max_evals)
        placed = max([placed] + [len(layout.placements or []) for layout in meta.layouts])
    out["placed"] = placed
    out["fits"] = placed >= total
    return out


def check(problem: ProblemRequest, smaller: Optional[SmallerVehicleData], client, solve_started: float,
          job_uuid: str = "") -> Optional[dict]:
    """Lớp 3 sau phần chính của job. Trả mục `data_warnings` khi xe nhỏ hơn xếp đủ, không thì None. Không bao giờ ném."""
    try:
        if not applies(problem, smaller, client):
            return None
        need = float(settings.R3_ULTIMATE_SMALLER_SEC)
        now = time.monotonic()
        remaining = solve_started + max(int(problem.time_limit_sec or 60), 1) - now
        if remaining < need:
            logger.info("Lớp 3 job=%s: bỏ qua, còn %.1fs < %.1fs", job_uuid, remaining, need)
            return None
        t0 = time.monotonic()
        # Chỉ báo việc đang làm: số của lượt thử thuộc xe khác nên không vào tiến độ của lần chạy.
        job_progress.activity(job_progress.SMALLER_VEHICLE)
        try:
            found = try_smaller(problem, smaller, client, now + need, max_evals=MAX_EVALS)
        finally:
            job_progress.activity(None)
        logger.info("Lớp 3 job=%s xe=%s: %d/%d kiện, %.1fs", job_uuid, smaller.vehicle_id, found["placed"],
                    found["total"], time.monotonic() - t0)
        if not found["fits"]:
            return None
        return {"code": WARNING_CODE, "package_ids": [], "vehicle_id": str(smaller.vehicle_id),
                "placed": int(found["placed"]), "total": int(found["total"])}
    except Exception as exc:  # noqa: BLE001 — lớp 3 hỏng không được làm hỏng job
        logger.warning("Lớp 3 job=%s lỗi: %s", job_uuid, exc)
        return None
