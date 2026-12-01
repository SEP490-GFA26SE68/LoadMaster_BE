"""Review 2 commitment (BM04, WF-04) — state transitions owned by OptimizeService.

OptimizationJob: PENDING → RUNNING (claim_for_execution) → COMPLETED / PARTIAL / NO_SOLUTION (EngineExceptionHandler
classifies the solver result) or FAILED (solver error); a terminal job is never overwritten.
LoadPlan: generated with approved = False → approved = True (LoadPlanService.approve_plan), refused with PLAN_STALE
or PLAN_TRIP_NOT_PLANNED. The LoadPlan entity has no GENERATED/APPROVED status column: "GENERATED" is approved False.

Database: in-memory SQLite only (same pattern as test_authorized_job_dispatch / test_loading_plan_approval_guards).
The solver is a stub returning a fixed EngineOptimizationResponse; persistence of plans is a Mock.
"""
import asyncio
from unittest.mock import AsyncMock, Mock

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from app.config.database import Base
from app.dto.optimization.engine.engine_response import (
    EngineOptimizationResponse, PlacementData, UnplacedData,
)
from app.dto.optimization.engine.problem_request import PackageData, ProblemRequest, VehicleData
from app.entity.common.audit_log import AuditLog
from app.entity.optimization.load_plan import LoadPlan
from app.entity.optimization.optimization_job import OptimizationJob
from app.entity.optimization.package_placement import PackagePlacement
from app.entity.trip_model import Trip
from app.exception.app_exception import AppException
from app.service.optimize.async_optimization_runner import AsyncOptimizationRunner
from app.service.optimize.authorized_job_dispatch import claim_for_execution
from app.service.optimize.engine_exception_handler import EngineExceptionHandler
from app.service.optimize.load_plan_service import LoadPlanService
from app.service.optimize.optimization_job_service import JobAlreadyFinishedError, OptimizationJobService

JOB = "wf04-job"


@pytest.fixture
def db():
    engine = create_engine("sqlite:///:memory:", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    with Session(engine, expire_on_commit=False) as session:
        session.execute(text("CREATE TABLE credit_accounts(id INTEGER PRIMARY KEY, company_id INTEGER)"))
        session.execute(text("CREATE TABLE credit_transactions(reference TEXT, type TEXT, credit_account_id INTEGER,"
                             " refunded BOOLEAN)"))
        session.add(Trip(id=7, company_id=1, status="PLANNED"))
        session.add(OptimizationJob(id=1, trip_id=7, job_uuid=JOB, company_id="1", subscription_tier="BASIC",
                                    algorithm_tier="BASIC", algorithm_name="EP_DBLF", status="PENDING"))
        session.execute(text("INSERT INTO credit_accounts VALUES(1, 1)"))
        session.execute(text(f"INSERT INTO credit_transactions VALUES('{JOB}', 'USAGE', 1, false)"))
        session.commit()
        yield session
    engine.dispose()


def status(db):
    db.expire_all()
    return db.query(OptimizationJob).filter_by(job_uuid=JOB).one().status


def problem():
    return ProblemRequest(vehicle=VehicleData(inner_l=620, inner_w=240, inner_h=250, max_payload_kg=5000),
                          packages=[PackageData(id="1", l=40, w=30, h=25, weight=10),
                                    PackageData(id="2", l=40, w=30, h=25, weight=10)])


def placement(pid, x):
    return PlacementData(package_id=pid, x=x, y=100, z=0, packed_l=40, packed_w=30, packed_h=25, rotation_type=0)


ALL_PLACED = EngineOptimizationResponse(placements=[placement("1", 0), placement("2", 40)])
SOME_PLACED = EngineOptimizationResponse(
    placements=[placement("1", 0)],
    unplaced=[UnplacedData(package_id="2", reason="OVER_WEIGHT", violated_constraints=["WEIGHT_LIMIT_EXCEEDED"])])
NONE_PLACED = EngineOptimizationResponse(
    placements=[],
    unplaced=[UnplacedData(package_id=p, reason="CONSTRAINT_VIOLATED", violated_constraints=["NO_FEASIBLE_SPACE"])
              for p in ("1", "2")])


def runner(solver):
    credit = Mock(deduct_credit=AsyncMock(), refund_credit=AsyncMock())
    handler = EngineExceptionHandler(job_service=OptimizationJobService(), notification_service=Mock(),
                                     credit_client=credit)
    return AsyncOptimizationRunner(job_service=OptimizationJobService(), optimization_client=solver,
                                   engine_exception_handler=handler, persistence_service=Mock(),
                                   credit_client=credit), credit


# --------------------------------------------------------------------------------- OptimizationJob transitions

def test_tc_sm13_pending_job_is_claimed_once_and_becomes_running(db):
    """TC-SM13: PENDING → RUNNING by an atomic claim; a second claim of the same job is refused."""
    assert status(db) == "PENDING"
    assert claim_for_execution(JOB, 7, db) is True
    assert status(db) == "RUNNING"
    assert claim_for_execution(JOB, 7, db) is False
    assert status(db) == "RUNNING"


@pytest.mark.parametrize("result,final,refunded", [
    (ALL_PLACED, "COMPLETED", False),
    (SOME_PLACED, "PARTIAL", False),
    (NONE_PLACED, "NO_SOLUTION", True),
])
def test_tc_sm14_running_job_ends_completed_partial_or_no_solution(db, result, final, refunded):
    """TC-SM14: the job is RUNNING while the solver works, then COMPLETED (all boxes placed), PARTIAL (some
    unplaced) or NO_SOLUTION (nothing placed; the reserved credit is refunded once)."""
    seen = []

    async def solve(_problem):
        seen.append(status(db))
        return result

    run, credit = runner(Mock(solve=AsyncMock(side_effect=solve)))
    asyncio.run(run.run(JOB, problem=problem(), db=db))
    assert seen == ["RUNNING"]
    assert status(db) == final
    assert credit.refund_credit.await_count == (1 if refunded else 0)


def test_tc_sm15_solver_error_ends_failed_and_terminal_state_is_final(db):
    """TC-SM15: RUNNING → FAILED when the solver raises; afterwards a late result cannot overwrite the terminal
    state (JobAlreadyFinishedError) and the job cannot be claimed again."""
    run, credit = runner(Mock(solve=AsyncMock(side_effect=RuntimeError("engine crashed"))))
    asyncio.run(run.run(JOB, problem=problem(), db=db))
    assert status(db) == "FAILED"
    assert credit.refund_credit.await_count >= 1
    with pytest.raises(JobAlreadyFinishedError) as late:
        OptimizationJobService().update_status(JOB, "COMPLETED", db=db)
    assert late.value.current_status == "FAILED"
    assert status(db) == "FAILED"
    assert claim_for_execution(JOB, 7, db) is False


# ------------------------------------------------------------------------------------------ LoadPlan approval

@pytest.fixture
def plan(db):
    db.query(OptimizationJob).filter_by(job_uuid=JOB).update({"status": "COMPLETED"})
    db.add(LoadPlan(id=1, job_id=1, approved=False, stale=False, packed_items_count=1))
    db.flush()
    db.add(PackagePlacement(id=1, load_plan_id=1, package_id=1, step_sequence=1))
    db.commit()
    return db


def test_tc_sm16_generated_plan_is_approved(plan):
    """TC-SM16: a generated plan (approved False) becomes approved True with approver id and a PLAN_APPROVED audit."""
    db = plan
    approved = LoadPlanService().approve_plan(1, 10, db)
    assert approved.approved is True and approved.approved_by_id == 10
    assert db.query(AuditLog).filter_by(action_type="PLAN_APPROVED").count() == 1


def test_tc_sm16_stale_plan_cannot_be_approved(plan):
    """TC-SM16: a stale plan is refused with PLAN_STALE and stays unapproved."""
    db = plan
    db.get(LoadPlan, 1).stale = True
    db.commit()
    with pytest.raises(AppException) as error:
        LoadPlanService().approve_plan(1, 10, db)
    assert error.value.error_code.code == "PLAN_STALE"
    assert db.get(LoadPlan, 1).approved is False


@pytest.mark.parametrize("trip_status", ["DRAFT", "LOADING", "IN_TRANSIT"])
def test_tc_sm16_plan_of_trip_not_planned_cannot_be_approved(plan, trip_status):
    """TC-SM16: approval requires Trip status PLANNED; otherwise PLAN_TRIP_NOT_PLANNED and no change."""
    db = plan
    db.get(Trip, 7).status = trip_status
    db.commit()
    with pytest.raises(AppException) as error:
        LoadPlanService().approve_plan(1, 10, db)
    assert error.value.error_code.code == "PLAN_TRIP_NOT_PLANNED"
    assert db.get(LoadPlan, 1).approved is False
    assert db.query(AuditLog).count() == 0
