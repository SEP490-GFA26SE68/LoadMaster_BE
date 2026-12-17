from __future__ import annotations

import logging
from types import SimpleNamespace
from typing import Optional, Union, Any, Callable
from uuid import UUID
from sqlalchemy.orm import Session, joinedload, selectinload
from sqlalchemy.exc import SQLAlchemyError

from app.config.database import SessionLocal
from app.constant.optimization.job_status import OptimizationJobStatus
from app.dto.optimization.engine.problem_request import (
    ProblemRequest,
    VehicleData,
    ObstacleData,
    PackageData,
    StopData,
    DataWarningData,
)
from app.exception.app_exception import AppException
from app.exception.error_code import ErrorCode
from app.dto.optimization.engine.packing_profile_orientation import parse_profile_orientation
from app.service.optimize import packing_profile_rules as profile_rules
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.engine_exception_handler import EngineExceptionHandler, TerminalStatusPersistenceError
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.optimization_job_service import JobAlreadyFinishedError, OptimizationJobService
from app.service.optimize import job_progress

logger = logging.getLogger(__name__)


class AsyncOptimizationRunner:
    """
    Runner chạy thuật toán tối ưu bất đồng bộ trong background task (S3-08).
    Tương đương với @Async trong Spring Boot.
    """

    def __init__(
        self,
        job_service: Optional[OptimizationJobService] = None,
        optimization_client: Optional[OptimizationClient] = None,
        engine_exception_handler: Optional[EngineExceptionHandler] = None,
        persistence_service: Optional[Any] = None,
        session_factory: Optional[Callable[[], Session]] = None,
        credit_client: Optional[Any] = None,
    ):
        self.job_service = job_service or OptimizationJobService()
        self.optimization_client = optimization_client or OptimizationClient()
        self.engine_exception_handler = engine_exception_handler or EngineExceptionHandler(job_service=self.job_service)
        from app.service.optimize.optimization_result_persistence_service import OptimizationResultPersistenceService
        self.persistence_service = persistence_service or OptimizationResultPersistenceService(job_service=self.job_service)
        self.session_factory = session_factory or SessionLocal
        if credit_client is not None:
            self.credit_client = credit_client
        else:
            from app.client.loadmaster_credit_client import LoadMasterCreditClient
            self.credit_client = LoadMasterCreditClient()

    @staticmethod
    def load_vehicle_obstacles(vehicle_type):
        """Always load the mapped relation; missing/unreadable geometry must fail closed."""
        try:
            rows = vehicle_type.obstacles
            if rows is None:
                raise ValueError("Obstacle relation returned no collection")
            return [ObstacleData(id=o.id, name=o.name, type=o.type, x=o.x, y=o.y, z=o.z,
                                 length=o.length, width=o.width, height=o.height,
                                 load_bearing=o.load_bearing) for o in rows]
        except (SQLAlchemyError, AttributeError, TypeError, ValueError) as exc:
            raise ValueError(f"Unable to load valid fixed obstacles for vehicle type {vehicle_type.id}") from exc

    @staticmethod
    def restrict_profile_rotations(allowed, profile):
        return profile_rules.restrict_rotations(allowed, profile)

    @staticmethod
    def validate_trip_profile_orientations(trip_id, db):
        """Read-only syntax preflight after job authorization, before scheduling/ACK.

        Build also validates defensively if profiles change after the ACK.
        No geometry, billing, status, stackability or load-bearing policy is changed.
        """
        from app.entity.trip_model import (CargoPackagePackingProfile,
            DeliveryRequirement, DeliveryRequirementPackage)
        profiles = (db.query(CargoPackagePackingProfile)
                    .join(DeliveryRequirementPackage,
                          DeliveryRequirementPackage.package_id == CargoPackagePackingProfile.package_id)
                    .join(DeliveryRequirement,
                          DeliveryRequirement.id == DeliveryRequirementPackage.delivery_requirement_id)
                    .filter(DeliveryRequirement.trip_id == trip_id).distinct().all())
        for profile in profiles:
            parse_profile_orientation(profile.orientation)

    def build_problem_request(self, job_uuid: Union[str, UUID], db: Session) -> ProblemRequest:
        """
        Xây dựng ProblemRequest từ Trip, Vehicle, Package lưu trong DB (S5b-04).
        """
        job = self.job_service.get_job(str(job_uuid), db)
        return self.build_problem_request_for_trip(
            job.trip_id,
            job.objective,
            job.time_limit_sec,
            db,
            algorithm_name=getattr(job, "algorithm_name", None),
            # Java chỉ đặt seed cho "chạy lại tối ưu" (job thường: None) — các chuỗi tìm kiếm đi theo đường khác lần trước.
            seed=getattr(job, "seed", None),
        )

    def build_problem_request_for_trip(
        self,
        trip_id: int,
        objective: Optional[str],
        time_limit_sec: Optional[int],
        db: Session,
        algorithm_name: Optional[str] = None,
        seed: Optional[int] = None,
    ) -> ProblemRequest:
        """
        Xây dựng ProblemRequest từ chuyến, không cần job trong DB.
        Lần chạy lại giữ kiện đã ghim dùng lối này: job của Java chưa được commit khi gọi sang.
        """
        from app.entity.trip_model import (
            Trip,
            CargoPackage,
            DeliveryStop,
            DeliveryRequirement,
            DeliveryRequirementPackage,
        )

        job = SimpleNamespace(
            trip_id=trip_id,
            objective=objective,
            time_limit_sec=time_limit_sec,
            # Mã thuật toán của job (EP_DBLF | EP_DBLF_GA | EP_DBLF_GA_AI): quyết định bộ giải chạy những gì.
            algorithm_name=algorithm_name,
        )
        trip = db.query(Trip).filter(Trip.id == job.trip_id).first()
        if not trip:
            raise AppException(ErrorCode.TRIP_NOT_FOUND)

        if not trip.vehicle or not trip.vehicle.vehicle_type:
            raise AppException(ErrorCode.VEHICLE_NOT_FOUND)

        vt = trip.vehicle.vehicle_type
        # Database dimensions and fixed obstacles use cm; do not guess unit conversions.
        inner_l = float(vt.inner_length or 0)
        inner_w = float(vt.inner_width or 0)
        inner_h = float(vt.inner_height or 0)

        payload = float(vt.max_payload_kg or 0)


        vehicle_data = VehicleData(
            obstacles=self.load_vehicle_obstacles(vt),
            inner_l=inner_l,
            inner_w=inner_w,
            inner_h=inner_h,
            max_payload_kg=payload,

            # Cửa khoang hàng, đơn vị cm
            door_w=(
                float(vt.door_width)
                if vt.door_width is not None
                else None
            ),
            door_h=(
                float(vt.door_height)
                if vt.door_height is not None
                else None
            ),

            front_axle_limit_kg=(
                float(vt.front_axle_limit_kg)
                if getattr(vt, "front_axle_limit_kg", None) is not None
                else None
            ),
            rear_axle_limit_kg=(
                float(vt.rear_axle_limit_kg)
                if getattr(vt, "rear_axle_limit_kg", None) is not None
                else None
            ),

            # HC-12: Vị trí hai trục xe (cm).
            front_axle_x=(
                float(vt.front_axle_x)
                if vt.front_axle_x is not None
                else None
            ),

            rear_axle_x=(
                float(vt.rear_axle_x)
                if vt.rear_axle_x is not None
                else None
            ),

            # HC-12: Tải xe rỗng trên từng trục (kg).
            empty_front_axle_load_kg=(
                float(vt.empty_front_axle_load_kg)
                if vt.empty_front_axle_load_kg is not None
                else None
            ),

            empty_rear_axle_load_kg=(
                float(vt.empty_rear_axle_load_kg)
                if vt.empty_rear_axle_load_kg is not None
                else None
            ),

            max_cog_offset_ratio=(
                float(vt.max_cog_offset_ratio)
                if getattr(vt, "max_cog_offset_ratio", None) is not None
                else 0.15
            ),
            # Spec ràng buộc vật lý (V55) — chỉ truyền, ConstraintEngine chưa đọc.
            max_cog_offset_ratio_y=_opt_float(getattr(vt, "max_cog_offset_ratio_y", None)),
            floor_load_capacity_kg_m2=_opt_float(getattr(vt, "floor_load_capacity_kg_m2", None)),
        )


        stops_query = (
            db.query(DeliveryStop)
            .filter(DeliveryStop.trip_id == job.trip_id)
            .order_by(DeliveryStop.stop_sequence)
            .all()
        )
        stops_items = [
            StopData(
                id=str(s.id),
                sequence=s.stop_sequence if s.stop_sequence is not None else (idx + 1),
            )
            for idx, s in enumerate(stops_query)
        ]



        # Trip -> DeliveryRequirement -> Packages
        # DeliveryRequirement -> DeliveryStop -> stop_sequence
        packages_query = (
            db.query(
                CargoPackage,
                DeliveryRequirement,
                DeliveryStop,
            )
            .options(joinedload(CargoPackage.package_type), selectinload(CargoPackage.packing_profile))
            .join(
                DeliveryRequirementPackage,
                DeliveryRequirementPackage.package_id
                == CargoPackage.id,
                )
            .join(
                DeliveryRequirement,
                DeliveryRequirement.id
                == DeliveryRequirementPackage.delivery_requirement_id,
                )
            .join(
                DeliveryStop,
                (DeliveryStop.delivery_requirement_id
                 == DeliveryRequirement.id)
                & (DeliveryStop.trip_id == DeliveryRequirement.trip_id)
                & (
                    (CargoPackage.requirement_destination_id.is_(None))
                    | (DeliveryStop.requirement_destination_id.is_(None))
                    | (CargoPackage.requirement_destination_id
                       == DeliveryStop.requirement_destination_id)
                ),
                )
            .filter(
                DeliveryRequirement.trip_id == job.trip_id
            )
            .order_by(
                DeliveryStop.stop_sequence,
                CargoPackage.id,
            )
            .all()
        )


        # Không âm thầm bỏ sót kiện của Requirement
        # chưa được liên kết với DeliveryStop.
        requirement_ids = {
            row[0]
            for row in (
                db.query(DeliveryRequirement.id)
                .filter(DeliveryRequirement.trip_id == job.trip_id)
                .all()
            )
        }

        mapped_requirement_ids = {
            requirement.id
            for _, requirement, _ in packages_query
        }

        missing_requirements = (
                requirement_ids - mapped_requirement_ids
        )

        if missing_requirements:
            raise ValueError(
                "Trip has DeliveryRequirements without mapped "
                f"packages/DeliveryStops: {sorted(missing_requirements)}"
            )




        review3 = ConstraintEngine.review3()
        package_items: list[PackageData] = []
        missing_sigma: list[str] = []
        missing_type: list[str] = []
        for pkg, requirement, stop in packages_query:
            w = float(pkg.actual_weight_kg or 0)
            pt = pkg.package_type


            def resolve_dimension(actual_value, type_value):
                if actual_value is not None:
                    actual = float(actual_value)
                    if actual <= 0:
                        raise ValueError(
                            f"Package {pkg.id}: actual dimension must be positive"
                        )
                    return actual

                if type_value is not None:
                    fallback = float(type_value)
                    if fallback <= 0:
                        raise ValueError(
                            f"Package {pkg.id}: PackageType dimension must be positive"
                        )
                    return fallback

                raise ValueError(
                    f"Package {pkg.id}: missing dimensions in "
                    "both CargoPackage and PackageType"
                )


            l = resolve_dimension(
                pkg.actual_length,
                pt.length if pt else None,
            )

            width = resolve_dimension(
                pkg.actual_width,
                pt.width if pt else None,
            )

            h = resolve_dimension(
                pkg.actual_height,
                pt.height if pt else None,
            )


            if pt:
                fragile = getattr(pt, "is_fragile", None) or getattr(pt, "fragile", False) or False


                # HC-03: Đọc quyền xoay thực tế từ PackageType.
                # rotation_allowed là công tắc tổng.
                rotation_enabled = pt.rotation_allowed is True

                allow_x = pt.allow_rotate_x is True
                allow_y = pt.allow_rotate_y is True
                allow_z = pt.allow_rotate_z is True

                # HC-03: Sinh các hướng từ những phép xoay được PackageType cho phép.
# Mã hướng giữ tương thích với dữ liệu cũ:
# 0=LWH, 1=WLH, 2=LHW, 3=WHL, 4=HLW, 5=HWL.
#
# Xoay 90 độ quanh trục X/Y/Z của thùng.
# Nếu cho phép nhiều trục, xét cả tổ hợp các phép xoay.

                orientation_to_code = {
                    ("L", "W", "H"): 0,
                    ("W", "L", "H"): 1,
                    ("L", "H", "W"): 2,
                    ("W", "H", "L"): 3,
                    ("H", "L", "W"): 4,
                    ("H", "W", "L"): 5,
                }

                def rotate_x(o):
                    return (o[0], o[2], o[1])

                def rotate_y(o):
                    return (o[2], o[1], o[0])

                def rotate_z(o):
                    return (o[1], o[0], o[2])

                start = ("L", "W", "H")
                orientations = {start}
                pending = [start]

                if rotation_enabled:
                    rotations = []

                    if allow_x:
                        rotations.append(rotate_x)
                    if allow_y:
                        rotations.append(rotate_y)
                    if allow_z:
                        rotations.append(rotate_z)

                    while pending:
                        current = pending.pop()

                        for rotate in rotations:
                            candidate = rotate(current)

                            if candidate not in orientations:
                                orientations.add(candidate)
                                pending.append(candidate)

                allowed_rotations = sorted(
                    orientation_to_code[o] for o in orientations
                )

                rot_allowed = rotation_enabled


                max_stack = getattr(pt, "max_stack_weight_kg", None)

            else:
                fragile = False
                max_stack = None

            # Hồ sơ kiện > loại kiện > mặc định cũ (packing_profile_rules; hồ sơ trống thì y như trước).
            profile = pkg.packing_profile
            if pt:
                # Loại kiện sinh hướng, hồ sơ chỉ thu hẹp.
                allowed_rotations = profile_rules.restrict_rotations(allowed_rotations, profile)
            else:
                # Không loại kiện: hướng theo hồ sơ nếu có, không thì chỉ hướng gốc [0] như cũ.
                allowed_rotations, rot_allowed = profile_rules.rotations_without_type(profile)
            fragile = profile_rules.resolve_fragile(fragile, profile)
            max_stack = profile_rules.resolve_max_stack(max_stack, profile, w)
            if review3:
                # Review 3 (PACKING_REVIEW3, spec SPEC-XEP-HANG-REVIEW3 mục 1): giữ hướng xoay (loại kiện, hồ sơ thu hẹp),
                # stackable và tải trên tối đa [kg] (max_top_load_kg của hồ sơ > max_stack_weight_kg của loại —
                # resolve_max_stack); không đọc số tầng, σ, ρ, bắt buộc xếp, độ ưu tiên, nhóm, mức dễ vỡ 0–5.
                stackable = getattr(profile, "stackable", None)
                fragility_level = None
            else:
                stackable = None
                fragility_level = getattr(profile, "fragility_level", None)
                # Spec ràng buộc vật lý 8.1: không mặc định ngầm (Q-D2).
                sigma = profile_rules.resolve_sigma(getattr(pt, "top_load_capacity_kg_m2", None) if pt else None,
                                                    profile, l, width, w)
                support = _first_float(getattr(profile, "min_support_ratio", None),
                                       getattr(pt, "min_support_ratio", None) if pt else None)
                if sigma is None:
                    missing_sigma.append(str(pkg.id))
            # Cảnh báo "chưa gắn loại kiện nên không xoay": kiện có hướng đặt riêng trong hồ sơ vẫn xoay được.
            if pt is None and not profile_rules.profile_gives_rotations(profile):
                missing_type.append(str(pkg.id))

            package_items.append(
                PackageData(
                    id=str(pkg.id),
                    l=l,
                    w=width,
                    h=h,
                    weight=w,
                    stop_index=stop.stop_sequence,

                    fragile=bool(fragile),

                    # HC-03: Danh sách hướng xoay hợp lệ
                    allowed_rotations=allowed_rotations,
                    rotation_allowed=bool(rot_allowed),

                    max_stack_weight_kg=(
                        float(max_stack)
                        if max_stack is not None
                        else None
                    ),

                    max_layers=None,
                    fragility_level=fragility_level,
                    stackable=stackable,
                    max_top_load_kg=None,
                    top_load_capacity_kg_m2=None,
                    min_support_ratio=None,
                    must_load=False,
                    priority=None,
                    packing_group=None,
                    # Review 3: chỉ số theo loại kiện (mục 9) cần mã loại; cờ tắt thì để trống như trước.
                    package_type_id=(str(pkg.package_type_id)
                                     if review3 and getattr(pkg, "package_type_id", None) is not None else None),
                )
            )

        data_warnings = []
        if missing_sigma:
            data_warnings.append(DataWarningData(code="TOP_LOAD_CAPACITY_MISSING", package_ids=missing_sigma))
        if missing_type:
            data_warnings.append(DataWarningData(code="PACKAGE_TYPE_MISSING", package_ids=missing_type))

        return ProblemRequest(
            vehicle=vehicle_data,
            packages=package_items,
            stops=stops_items,
            objective=job.objective or "MAX_VOLUME_UTIL",
            time_limit_sec=job.time_limit_sec or 60,
            algorithm_name=job.algorithm_name,
            seed=seed,
            data_warnings=data_warnings,
        )

    async def run(
        self,
        job_uuid: Union[str, UUID],
        problem: Optional[ProblemRequest] = None,
        db: Optional[Session] = None,
    ) -> None:
        """
        Thực thi thuật toán tối ưu bất đồng bộ trong BackgroundTasks.
        Flow:
          1. Chuyển status sang RUNNING
          2. Xây dựng ProblemRequest (nếu chưa truyền vào)
          3. Gọi optimization_client.solve(problem)
          4. Lưu kết quả qua persistence_service (nếu có - S3-09)
          5. handle_result qua engine_exception_handler (COMPLETED / PARTIAL / NO_SOLUTION)
          6. Nếu có exception -> engine_exception_handler.handle(exc)
        Credit: giữ 1 credit trước khi chạy (hết credit thì job FAILED, không chạy);
        lần chạy không ra phương án nào (NO_SOLUTION) hoặc lỗi thì hoàn đúng một lần.
        Chỉ lần chạy lưu được phương án (COMPLETED / PARTIAL) giữ lượt trừ.
        """
        job_uuid_str = str(job_uuid)
        session = db
        owns_session = session is None
        if owns_session:
            session = self.session_factory()

        is_credit_deducted = False
        job = None
        company_id = None
        try:
            logger.info(f"Starting async optimization job: {job_uuid_str}")
            job = self.job_service.get_job(job_uuid_str, session)

            from app.service.optimize.authorized_job_dispatch import claim_for_execution
            if not claim_for_execution(job_uuid_str, job.trip_id, session):
                logger.info("Job %s is already running or terminal; skipping duplicate task", job_uuid_str)
                return
            # Spring committed the job and USAGE atomically before dispatch. No second deduction.
            # Preserve the existing exception/refund path for authorized billed jobs.
            is_credit_deducted = True

            if problem is None:
                problem = self.build_problem_request(job_uuid_str, session)
            company_id = job.company_id

            # Do not hold a pooled connection for the engine call (60s+). Java's Hikari pool is
            # only a few slots on the shared Supabase pooler; a stuck checkout blocks GET job status.
            if owns_session:
                session.close()
                session = None

            result = await self.optimization_client.solve(problem)
            from app.dto.optimization.engine.rotation_contract import validate_result_rotations
            validate_result_rotations(problem, result)

            if owns_session:
                session = self.session_factory()

            if self.persistence_service is not None and hasattr(self.persistence_service, "save"):
                self.persistence_service.save(job_uuid_str, result, session)
            save_data_warnings(job_uuid_str, problem, session)

            status = self.engine_exception_handler.handle_result(result, job_uuid_str, session)
            if _status_value(status) == OptimizationJobStatus.NO_SOLUTION.value and is_credit_deducted:
                await self._refund(company_id, job_uuid_str)
                is_credit_deducted = False
            logger.info(f"Finished async optimization job: {job_uuid_str}")

        except JobAlreadyFinishedError as finished:
            # Job đã kết thúc ở nơi khác trong lúc chạy — LoadMasterService đánh dấu FAILED JOB_INTERRUPTED khi job
            # quá hạn. update_status đã rollback nên phương án của kết quả đến muộn không được lưu. Lượt trừ credit
            # của lần chạy này được hoàn qua lối hoàn theo mã job: Java hoàn mỗi mã job đúng một lần, nên nếu Java
            # đã hoàn lúc đánh dấu job thì lượt này không đổi số dư.
            logger.warning(
                "Discarding late optimization result for job %s: job already %s",
                job_uuid_str,
                finished.current_status,
            )
            if is_credit_deducted and company_id:
                await self._refund(company_id, job_uuid_str)
                is_credit_deducted = False

        except TerminalStatusPersistenceError:
            # Commit may have succeeded before refresh failed. Never infer solver failure,
            # retry execution, or refund a possibly committed result from this uncertainty.
            if session is not None:
                try:
                    session.rollback()
                except Exception as rollback_exc:
                    logger.error("Terminal cleanup failed: job=%s exception_type=%s",
                                 job_uuid_str, type(rollback_exc).__name__)
            logger.error("Terminal persistence requires reconciliation: job=%s", job_uuid_str)

        except Exception as exc:
            logger.error(f"Error executing async optimization job {job_uuid_str}: {exc}")
            if session is not None:
                session.rollback()
            if is_credit_deducted and company_id:
                await self._refund(company_id, job_uuid_str)
                is_credit_deducted = False
            if session is None and owns_session:
                session = self.session_factory()
            self.engine_exception_handler.handle(exc, job_uuid_str, session)
        finally:
            if owns_session and session is not None:
                session.close()

    async def run_owned(self, job_uuid, generation, problem_json):
        import asyncio
        import threading
        import httpx
        from app.config.settings import settings
        from app.service.optimize.job_execution_protocol import JobExecutionProtocol, OwnershipLost
        protocol = JobExecutionProtocol(self.session_factory, settings.OPTIMIZATION_LEASE_SECONDS,
            settings.OPTIMIZATION_HEARTBEAT_SECONDS, settings.OPTIMIZATION_EXECUTION_GRACE_SECONDS)
        # The complete worker runs outside the HTTP event loop. Heartbeats use a separate
        # thread and fresh Sessions, including when synchronous solve() blocks its loop.
        await asyncio.to_thread(self._execute_owned, protocol, str(job_uuid), generation, problem_json)

    def _execute_owned(self, protocol, uuid, generation, problem_json):
        import asyncio
        import threading
        import httpx
        from app.service.optimize.job_execution_protocol import OwnershipLost
        from app.dto.optimization.engine.rotation_contract import validate_result_rotations
        stop = threading.Event()
        lost = threading.Event()
        try:
            if not protocol.begin(uuid, generation):
                return
        except OwnershipLost:
            return
        def pulse():
            while not stop.wait(protocol.heartbeat_seconds):
                try:
                    protocol.heartbeat(uuid, generation)
                except Exception:
                    lost.set()
                    return  # DB uncertainty is fail-closed; never publish without a final DB check.
        thread = threading.Thread(target=pulse, name="optimization-lease", daemon=True)
        thread.start()
        # Tiến độ sống (V58) ghi ở thread riêng, nhịp riêng: heartbeat của lease giữ nguyên nhịp và ngữ nghĩa.
        writer = progress_thread = progress_token = None
        try:
            problem = ProblemRequest.model_validate_json(problem_json)
            writer, progress_thread, progress_token = _start_progress(protocol, uuid, generation, problem, stop)
            result = asyncio.run(self.optimization_client.solve(problem))
            # Engine từ xa không báo gì: giữ progress trống, không dựng một SAVING rỗng.
            if writer is not None and writer.reporter.snapshot() is not None and not lost.is_set():
                job_progress.stage(job_progress.SAVING)
                writer.flush()
            validate_result_rotations(problem, result)
            if writer is not None:
                writer.close()
            if lost.is_set():
                return
            status = _status_value(self.engine_exception_handler.classify_result(result))
            ms = result.metrics.computation_ms if result.metrics else None
            def write_result(db):
                self.persistence_service.save(uuid, result, db)
                save_data_warnings(uuid, problem, db)
            protocol.finalize(uuid, generation, status, write_result=write_result, computation_ms=ms)
        except OwnershipLost:
            logger.warning("optimization_execution job_uuid=%s stage=ownership_lost", uuid)
        except Exception as exc:
            logger.error("optimization_execution job_uuid=%s stage=execution_failed exception_type=%s", uuid, type(exc).__name__)
            if not lost.is_set():
                try:
                    protocol.finalize(uuid, generation,
                        "TIMEOUT" if isinstance(exc, httpx.TimeoutException) else "FAILED",
                        failure_code="ENGINE_EXECUTION_FAILED")
                except Exception:
                    logger.warning("optimization_execution job_uuid=%s stage=terminal_not_committed", uuid)
        finally:
            stop.set()
            if writer is not None:
                writer.close()
            if progress_token is not None:
                job_progress.deactivate(progress_token)
            thread.join(timeout=1)
            if progress_thread is not None:
                progress_thread.join(timeout=1)
            # Spring reconciles the durable terminal ledger. Never refund here.

    async def _refund(self, company_id, job_uuid_str: str) -> None:
        """Hoàn credit đã giữ của job (Java bỏ qua lượt hoàn thứ hai cùng mã job)."""
        if self.credit_client is None:
            return
        try:
            await self.credit_client.refund_credit(company_id, job_uuid_str)
        except Exception as ref_err:
            logger.error(f"Error refunding credit for job {job_uuid_str}: {ref_err}")


def _start_progress(protocol, uuid, generation, problem, stop):
    """Bật bộ báo tiến độ cho thread worker này và thread ghi tiến độ. Lỗi ở đây không chặn job:
    trả (None, None, None) và job chạy như khi không báo tiến độ."""
    import threading
    try:
        reporter = job_progress.ProgressReporter(total_packages=len(problem.packages or []))
        writer = job_progress.ProgressWriter(
            reporter, lambda payload: protocol.write_progress(uuid, generation, payload))
        progress_thread = threading.Thread(target=writer.loop, args=(stop,), name="optimization-progress", daemon=True)
        progress_thread.start()
        return writer, progress_thread, job_progress.activate(reporter)
    except Exception as exc:
        logger.warning("optimization_progress job_uuid=%s stage=disabled exception_type=%s", uuid, type(exc).__name__)
        return None, None, None


def _status_value(status) -> Optional[str]:
    return getattr(status, "value", status)


def _opt_float(value) -> Optional[float]:
    return float(value) if value is not None else None


def _first_float(*values) -> Optional[float]:
    for value in values:
        if value is not None:
            return float(value)
    return None


def save_data_warnings(job_uuid: str, problem: ProblemRequest, db) -> None:
    """Ghi cảnh báo dữ liệu của bài vào job (cùng giao dịch với kết quả). Không có job / không có cảnh báo: bỏ qua."""
    warnings = getattr(problem, "data_warnings", None)
    if db is None or not warnings:
        return
    from app.entity.optimization.optimization_job import OptimizationJob
    db.query(OptimizationJob).filter(OptimizationJob.job_uuid == str(job_uuid)).update(
        {OptimizationJob.data_warnings: [w.model_dump() if hasattr(w, "model_dump") else dict(w) for w in warnings]},
        synchronize_session=False,
    )
