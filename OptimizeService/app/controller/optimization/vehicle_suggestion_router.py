from typing import Any

from fastapi import APIRouter, Depends
from sqlalchemy.orm import Session

from app.config.database import get_db
from app.controller.optimization.optimization_router import get_async_runner
from app.dto.api_response import ApiResponse
from app.dto.request.vehicle_suggestion_request import VehicleSuggestionRequest
from app.exception.app_exception import AppException
from app.exception.error_code import ErrorCode
from app.service.auth.auth_dependency import require_optimization_service
from app.service.optimize import review3_plans, vehicle_suggestions

router = APIRouter(prefix="/api/v2/optimization", tags=["Optimization V2"])


def _ids_ok(ids) -> bool:
    return bool(ids) and all(i > 0 for i in ids) and len(set(ids)) == len(ids)


@router.post("/vehicle-suggestions", response_model=ApiResponse[Any])
def suggest_vehicles(request: VehicleSuggestionRequest, claims=Depends(require_optimization_service),
                     db: Session = Depends(get_db), runner=Depends(get_async_runner)) -> ApiResponse[Any]:
    """Gợi ý xe, lớp 2 (Review 3 giai đoạn 5): xếp thử từng loại xe, không tạo job, không ghi DB, không trừ credit."""
    if not review3_plans.active():
        raise AppException(ErrorCode.PACKING_REVIEW3_DISABLED)
    if (request.trip_id is None) == (request.requirement_ids is None):
        raise AppException(ErrorCode.INVALID_INPUT, "Cần đúng một trong trip_id và requirement_ids")
    if request.requirement_ids is not None and not _ids_ok(request.requirement_ids):
        raise AppException(ErrorCode.INVALID_INPUT, "requirement_ids rỗng hoặc trùng")
    if not _ids_ok(request.vehicle_ids):
        raise AppException(ErrorCode.INVALID_INPUT, "vehicle_ids rỗng hoặc trùng")
    try:
        data = vehicle_suggestions.suggest(db, runner, runner.optimization_client, request.company_id,
                                           request.vehicle_ids, trip_id=request.trip_id,
                                           requirement_ids=request.requirement_ids,
                                           time_budget_sec=request.time_budget_sec)
    except ValueError as exc:   # dữ liệu chuyến / yêu cầu chưa dựng được bài (thiếu kiện, kích thước…)
        raise AppException(ErrorCode.INVALID_INPUT, str(exc)) from exc
    return ApiResponse.ok(data=data)
