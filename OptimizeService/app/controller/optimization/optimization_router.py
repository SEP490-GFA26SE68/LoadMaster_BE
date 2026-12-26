from typing import List, Any
from fastapi import APIRouter, Depends, BackgroundTasks, status, HTTPException
from sqlalchemy.orm import Session

from app.config.database import get_db
from app.config.diagnostics import mark
from app.dto.api_response import ApiResponse
from app.dto.optimization.engine.problem_request import PinnedData
from app.dto.request.optimization_request import OptimizationJobRequest
from app.exception.app_exception import AppException
from app.exception.error_code import ErrorCode
from app.dto.response.load_plan_response import LoadPlanResponse
from app.dto.response.optimization_job_response import OptimizationJobResponse
from app.dto.response.optimization_dispatch_response import OptimizationDispatchResponse
from app.service.optimize.authorized_job_dispatch import require_authorized_job
from app.service.auth.auth_dependency import require_optimization_service
from app.service.optimize.async_optimization_runner import AsyncOptimizationRunner
from app.service.optimize.load_plan_service import LoadPlanService
from app.service.optimize.optimization_job_service import OptimizationJobService
from app.service.optimize.pinned_set_validator import pinned_set_issues

router = APIRouter(prefix="/api/v1/optimization", tags=["Optimization"])


def get_optimization_job_service() -> OptimizationJobService:
    return OptimizationJobService()


def get_load_plan_service() -> LoadPlanService:
    return LoadPlanService()


def get_async_runner() -> AsyncOptimizationRunner:
    mark("runner_dependency_initialization")
    runner = AsyncOptimizationRunner()
    mark("runner_dependency_ready")
    return runner


@router.post(
    "/jobs",
    status_code=status.HTTP_202_ACCEPTED,
    response_model=ApiResponse[Any],
)
async def submit_job(
    request: OptimizationJobRequest,
    background_tasks: BackgroundTasks,
    db: Session = Depends(get_db),
    job_service: OptimizationJobService = Depends(get_optimization_job_service),
    runner: AsyncOptimizationRunner = Depends(get_async_runner),
        service_claims: dict = Depends(require_optimization_service),
) -> ApiResponse[Any]:
    """
    Tạo và khởi chạy tác vụ tối ưu xếp hàng (bất đồng bộ).
    Trả về 202 Accepted kèm job_id.
    """
    if not request.job_uuid:
        raise HTTPException(status_code=422, detail="Spring-reserved job_uuid is required")
    mark("authorization_started", job_uuid=request.job_uuid, trip_id=request.trip_id)
    job = require_authorized_job(request.job_uuid, request.trip_id, db)
    mark("authorization_completed")
    if getattr(job, "execution_generation", None) is not None:
        raise HTTPException(status_code=409, detail="V2 job requires the V2 dispatch protocol")
    if request.pinned_placements:
        # RERUN is not admitted/billed by Spring yet. Never turn INITIAL into an unreserved rerun.
        raise AppException(ErrorCode.UNAUTHORIZED)
    if job.status == "PENDING":
        mark("packing_profile_validation_started")
        runner.validate_trip_profile_orientations(request.trip_id, db)
        mark("packing_profile_validation_completed")
        if request.smaller_vehicle_id is None:
            background_tasks.add_task(runner.run, job.job_uuid)
        else:   # Review 3 giai đoạn 5, lớp 3
            background_tasks.add_task(runner.run, job.job_uuid, smaller_vehicle_id=request.smaller_vehicle_id)
        mark("background_task_scheduled")
        dispatch_state = "ACCEPTED"
    elif job.status == "RUNNING":
        dispatch_state = "ALREADY_RUNNING"
    else:
        dispatch_state = "ALREADY_TERMINAL"
    mark("ack_202_prepared")
    return ApiResponse.ok(data=OptimizationDispatchResponse(
        job_id=job.job_uuid, status=job.status, dispatch_state=dispatch_state),
        message="Reserved optimization job acknowledged")


@router.get(
    "/jobs/{id}",
    response_model=ApiResponse[OptimizationJobResponse],
)
async def get_job(
    id: str,
    db: Session = Depends(get_db),
    job_service: OptimizationJobService = Depends(get_optimization_job_service),
        service_claims: dict = Depends(require_optimization_service),
) -> ApiResponse[OptimizationJobResponse]:
    """
    Lấy thông tin và trạng thái hiện tại của job theo ID hoặc UUID.
    """
    job = job_service.get_job(id, db)
    job_response = OptimizationJobResponse(
        id=job.id,
        job_uuid=job.job_uuid,
        trip_id=job.trip_id,
        objective=job.objective,
        time_limit_sec=job.time_limit_sec,
        status=job.status,
        computation_ms=job.computation_ms,
        created_at=job.created_at,
    )
    return ApiResponse.ok(
        data=job_response,
        message="Thông tin tác vụ tối ưu",
    )


@router.get(
    "/jobs/{id}/plans",
    response_model=ApiResponse[List[LoadPlanResponse]],
)
async def get_job_plans(
    id: str,
    db: Session = Depends(get_db),
    load_plan_service: LoadPlanService = Depends(get_load_plan_service),
        service_claims: dict = Depends(require_optimization_service),
) -> ApiResponse[List[LoadPlanResponse]]:
    """
    Lấy danh sách các phương án xếp hàng (LoadPlan) được sinh ra từ job.
    """
    plans = load_plan_service.get_plans_for_job(id, db)
    return ApiResponse.ok(
        data=plans,
        message="Danh sách kế hoạch xếp hàng",
    )
