package fu.se184491.loadmaster_be.service.warehouse.Impl;

import fu.se184491.loadmaster_be.constant.cargo.LabelMethod;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleBodyStyle;
import fu.se184491.loadmaster_be.dto.request.warehouse.ConfirmPlacementRequest;
import fu.se184491.loadmaster_be.dto.request.warehouse.RecordDeviationRequest;
import fu.se184491.loadmaster_be.dto.request.warehouse.StartLoadingRequest;
import fu.se184491.loadmaster_be.dto.response.trip.TripVehicleConfigResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.CompleteLoadingResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.ConfirmPlacementResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.DeviationResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.PlacementStepResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.StartLoadingResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.VehiclePresenceSummary;
import fu.se184491.loadmaster_be.dto.response.warehouse.WarehouseTaskResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.entity.warehouse.Deviation;
import fu.se184491.loadmaster_be.entity.warehouse.PlacementConfirmation;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.exception.IncompleteLoadingException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.optimization.PackagePlacementRepository;
import fu.se184491.loadmaster_be.repository.optimization.PackagePlacementRepository.PlacementMarksRow;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.warehouse.DeviationRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingDamageRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import fu.se184491.loadmaster_be.repository.warehouse.PlacementConfirmationRepository;
import fu.se184491.loadmaster_be.service.audit.AuditCompany;
import fu.se184491.loadmaster_be.service.cargo.CargoMarks;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseLabelVerifier;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseProgress;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseService;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseSessionLookup;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class WarehouseServiceImpl implements WarehouseService {

    private final WarehouseSessionLookup lookup;
    private final TripRepository tripRepository;
    private final VehicleDepartureEligibility vehicleEligibility;
    private final LoadPlanRepository loadPlanRepository;
    private final LoadingExecutionRepository loadingExecutionRepository;
    private final PackagePlacementRepository packagePlacementRepository;
    private final UserRepository userRepository;
    private final PlacementConfirmationRepository placementConfirmationRepository;
    private final DeviationRepository deviationRepository;
    private final AuditLogRepository auditLogRepository;
    private final CurrentUserService currentUserService;
    private final TripStatusService tripStatusService;
    private final DeliveryStopRepository deliveryStopRepository;
    private final TripPackageResolver tripPackageResolver;
    private final WarehouseProgress warehouseProgress;
    private final LoadingDamageRepository loadingDamageRepository;
    private final VehiclePresenceStore presenceStore;

    /**
     * Nhiệm vụ của kho: chuyến Đã lập kế hoạch của công ty người đăng nhập, có phương án đã
     * duyệt và chưa bắt đầu xếp. {@code companyId}, {@code workerId} chỉ giữ cho client cũ:
     * gửi khác người đăng nhập là bị từ chối. {@code includeAwaitingReplan} thêm chuyến có phiên xếp dừng vì kiện thiếu / hỏng mà điều phối
     * viên chưa duyệt phương án mới ({@code awaitingReplan}: kho chỉ xem, không bắt đầu được).
     */
    @Override
    @Transactional(readOnly = true)
    public List<WarehouseTaskResponse> getTasks(
            Long companyId,
            Long workerId,
            boolean includeAwaitingReplan
    ) {
        User worker = currentUserService.getCurrentUser();
        Long targetCompanyId = companyOf(worker);

        if ((companyId != null && !companyId.equals(targetCompanyId))
                || (workerId != null && !workerId.equals(worker.getId()))) {
            throw new AppException(ErrorCode.UNAUTHORIZED);
        }

        // 1. Load trips by existing status groups
        List<Trip> plannedTrips = tripRepository
                .findByCompanyIdAndStatus(targetCompanyId, TripStatus.PLANNED);

        List<Trip> loadingTrips = tripRepository
                .findByCompanyIdAndStatus(targetCompanyId, TripStatus.LOADING);

        List<Trip> draftTrips = includeAwaitingReplan
                ? tripRepository.findByCompanyIdAndStatus(
                targetCompanyId, TripStatus.DRAFT)
                : List.of();

        // 2. Batch load latest approved plans
        Set<Long> tripIds = new HashSet<>();

        plannedTrips.forEach(trip -> tripIds.add(trip.getId()));
        loadingTrips.forEach(trip -> tripIds.add(trip.getId()));

        Map<Long, LoadPlan> approvedPlanByTrip =
                tripIds.isEmpty()
                        ? Map.of()
                        : loadPlanRepository.findLatestApprovedByTripIds(tripIds)
                        .stream()
                        .collect(Collectors.toMap(
                                plan -> plan.getJob().getTrip().getId(),
                                Function.identity()
                        ));

        // 3. Batch load executions of approved plans
        Set<Long> planIds = approvedPlanByTrip.values()
                .stream()
                .map(LoadPlan::getId)
                .collect(Collectors.toSet());

        Map<Long, LoadingExecution> executionByPlan =
                planIds.isEmpty()
                        ? Map.of()
                        : loadingExecutionRepository.findAllByLoadPlanIds(planIds)
                        .stream()
                        .collect(Collectors.toMap(
                                execution -> execution.getLoadPlan().getId(),
                                Function.identity()
                        ));

        // 4. Collect trips that may be awaiting replanning
        Set<Long> awaitingTripIds = new HashSet<>();

        if (includeAwaitingReplan) {
            plannedTrips.stream()
                    .filter(trip -> !approvedPlanByTrip.containsKey(trip.getId()))
                    .forEach(trip -> awaitingTripIds.add(trip.getId()));

            draftTrips.forEach(trip -> awaitingTripIds.add(trip.getId()));
        }

        // 5. Batch load latest executions for awaiting-replan candidates
        Map<Long, LoadingExecution> latestExecutionByTrip =
                awaitingTripIds.isEmpty()
                        ? Map.of()
                        : loadingExecutionRepository
                        .findLatestByTripIds(awaitingTripIds)
                        .stream()
                        .collect(Collectors.toMap(
                                execution -> execution.getLoadPlan()
                                        .getJob().getTrip().getId(),
                                Function.identity()
                        ));

        List<WarehouseTaskResponse> tasks = new ArrayList<>();

        // 6. PLANNED trips
        for (Trip trip : plannedTrips) {
            LoadPlan approvedPlan = approvedPlanByTrip.get(trip.getId());

            if (approvedPlan == null) {
                if (includeAwaitingReplan) {
                    awaitingReplan(
                            trip,
                            latestExecutionByTrip.get(trip.getId())
                    ).ifPresent(tasks::add);
                }
                continue;
            }

            LoadingExecution execution =
                    executionByPlan.get(approvedPlan.getId());

            if (execution != null) {
                LoadingExecutionStatus status = execution.getStatus();

                if (status == LoadingExecutionStatus.IN_PROGRESS
                        || status == LoadingExecutionStatus.COMPLETED) {
                    continue;
                }
            }

            tasks.add(withVehicle(trip, WarehouseTaskResponse.builder()
                    .tripId(trip.getId())
                    .tripCode(trip.getTripCode())
                    .tripName(blankToNull(trip.getTripName()))
                    .vehicleInfo(formatVehicleInfo(trip.getVehicle()))
                    .totalPackages(approvedPlan.getPackedItemsCount())
                    .loadPlanId(approvedPlan.getId())
                    .departureTime(trip.getDepartureTime())
                    .status(trip.getStatus() != null
                            ? trip.getStatus().name() : "APPROVED")
                    .build()));
        }

        // 7. LOADING trips
        Map<Long, PackagePlacementRepository.LoadingProgressRow> progressByPlan =
                loadingProgress(loadingTrips, approvedPlanByTrip, executionByPlan);

        for (Trip trip : loadingTrips) {
            LoadPlan approvedPlan = approvedPlanByTrip.get(trip.getId());

            if (approvedPlan == null) {
                continue;
            }

            LoadingExecution execution =
                    executionByPlan.get(approvedPlan.getId());

            if (execution == null) {
                continue;
            }

            PackagePlacementRepository.LoadingProgressRow progress =
                    progressByPlan.get(approvedPlan.getId());

            tasks.add(withVehicle(trip, WarehouseTaskResponse.builder()
                    .tripId(trip.getId())
                    .tripCode(trip.getTripCode())
                    .tripName(blankToNull(trip.getTripName()))
                    .vehicleInfo(formatVehicleInfo(trip.getVehicle()))
                    .totalPackages(approvedPlan.getPackedItemsCount())
                    .loadPlanId(approvedPlan.getId())
                    .departureTime(trip.getDepartureTime())
                    .status(TripStatus.LOADING.name())
                    .executionId(execution.getId())
                    .executionStatus(execution.getStatus() != null
                            ? execution.getStatus().name() : null)
                    .stagedPackages(stagedPackages(execution, approvedPlan, progress))
                    .loadedPackages(progress == null ? 0 : progress.getLoaded().intValue())
                    .build()));
        }

        // 8. DRAFT trips awaiting replanning
        if (includeAwaitingReplan) {
            for (Trip trip : draftTrips) {
                awaitingReplan(
                        trip,
                        latestExecutionByTrip.get(trip.getId())
                ).ifPresent(tasks::add);
            }
        }

        log.info("Found {} warehouse tasks for companyId {}",
                tasks.size(), targetCompanyId);

        return tasks;
    }

    /** Tiến độ soạn / xếp của mọi chuyến đang có phiên, đọc bằng đúng một truy vấn. */
    private Map<Long, PackagePlacementRepository.LoadingProgressRow> loadingProgress(
            List<Trip> loadingTrips,
            Map<Long, LoadPlan> approvedPlanByTrip,
            Map<Long, LoadingExecution> executionByPlan
    ) {
        Set<Long> planIds = loadingTrips.stream()
                .map(trip -> approvedPlanByTrip.get(trip.getId()))
                .filter(plan -> plan != null && executionByPlan.containsKey(plan.getId()))
                .map(LoadPlan::getId)
                .collect(Collectors.toSet());

        return planIds.isEmpty()
                ? Map.of()
                : packagePlacementRepository.countLoadingProgress(planIds)
                .stream()
                .collect(Collectors.toMap(
                        PackagePlacementRepository.LoadingProgressRow::getLoadPlanId,
                        Function.identity()
                ));
    }

    /** Phiên không có bước soạn (client cũ) coi như đã soạn đủ, như {@code stagingComplete} của phiên chi tiết. */
    private static Integer stagedPackages(
            LoadingExecution execution,
            LoadPlan plan,
            PackagePlacementRepository.LoadingProgressRow progress
    ) {
        if (Boolean.TRUE.equals(execution.getStagingRequired())) {
            return progress == null ? 0 : progress.getStaged().intValue();
        }
        if (plan.getPackedItemsCount() != null) {
            return plan.getPackedItemsCount();
        }
        return progress == null ? 0 : progress.getTotal().intValue();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** Chuyến chưa có phương án đã duyệt mà phiên xếp gần nhất dừng vì kiện thiếu / hỏng: chờ điều phối viên tối ưu lại. */
    private Optional<WarehouseTaskResponse> awaitingReplan(
            Trip trip,
            LoadingExecution latestExecution
    ) {
        return Optional.ofNullable(latestExecution)
                .filter(execution ->
                        execution.getStatus() == LoadingExecutionStatus.ABORTED
                                && execution.getAbortReason() != null)
                .map(execution -> withVehicle(
                        trip,
                        WarehouseTaskResponse.builder()
                                .tripId(trip.getId())
                                .tripCode(trip.getTripCode())
                                .tripName(blankToNull(trip.getTripName()))
                                .vehicleInfo(formatVehicleInfo(trip.getVehicle()))
                                .departureTime(trip.getDepartureTime())
                                .status(trip.getStatus() != null
                                        ? trip.getStatus().name() : null)
                                .awaitingReplan(true)
                                .replanReason(execution.getAbortReason().name())
                                .build()
                ));
    }

    @Override
    @Transactional
    public StartLoadingResponse startLoading(Long tripId, StartLoadingRequest request) {
        User worker = currentUserService.getCurrentUser();
        if (request != null && request.getWorkerId() != null && !request.getWorkerId().equals(worker.getId())) {
            throw new AppException(ErrorCode.UNAUTHORIZED);
        }
        Trip trip = tripRepository.findByIdAndCompanyIdForUpdate(tripId, companyOf(worker))
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
        lookup.requireOriginAssignment(trip, worker, true);
        if (trip.getStatus() == TripStatus.LOADING) {
            throw new AppException(ErrorCode.TRIP_ALREADY_LOADING);
        }
        if (trip.getStatus() != TripStatus.PLANNED) {
            throw new AppException(ErrorCode.TRIP_NOT_READY_FOR_LOADING);
        }

        // Trip -> Vehicle -> Warehouse -> Plan -> Execution. Reentrant at transitionTo.
        vehicleEligibility.requireLocked(companyOf(worker), trip.getOriginWarehouse() == null ? null : trip.getOriginWarehouse().getId(), trip.getVehicle().getId(), tripId);

        LoadPlan approvedPlan = loadPlanRepository
                .findFirstByJobTripIdAndApprovedTrueOrderByIdDesc(tripId)
                .orElseThrow(() -> new AppException(ErrorCode.NO_APPROVED_LOAD_PLAN));

        if (Boolean.TRUE.equals(approvedPlan.getStale())) {
            throw new AppException(ErrorCode.PLAN_STALE);
        }

        // Mỗi phương án chỉ có một phiên xếp (load_plan_id là duy nhất). Phiên đã dừng của chính phương án này được mở lại từ đầu.
        Optional<LoadingExecution> existing = loadingExecutionRepository.findByLoadPlanId(approvedPlan.getId());
        if (existing.isPresent() && existing.get().getStatus() != LoadingExecutionStatus.ABORTED) {
            throw new AppException(ErrorCode.TRIP_ALREADY_LOADING);
        }
        boolean staging = request != null && Boolean.TRUE.equals(request.getStaging());
        LoadingExecution execution = existing.isPresent()
                ? reopen(existing.get(), worker, staging)
                : LoadingExecution.builder()
                .loadPlan(approvedPlan)
                .worker(worker)
                .status(LoadingExecutionStatus.IN_PROGRESS)
                .startedAt(LocalDateTime.now())
                .totalDeviations(0)
                .stagingRequired(staging)
                .build();

        execution = loadingExecutionRepository.save(execution);
        tripStatusService.transitionTo(tripId, TripStatus.LOADING, worker.getId());

        StartLoadingResponse response = toSession(trip, approvedPlan, execution);
        log.info("Started loading execution {} for trip {} with {} placements",
                execution.getId(), trip.getTripCode(), response.getTotalPackages());
        return response;
    }

    /** Phiên đã dừng của phương án đang duyệt bắt đầu lại từ đầu: bỏ các lần xác nhận vị trí, sai lệch, kiện hỏng của nó. */
    private LoadingExecution reopen(LoadingExecution execution, User worker, boolean staging) {
        Long planId = execution.getLoadPlan().getId();
        placementConfirmationRepository.deleteAll(placementConfirmationRepository.findByPlacementLoadPlanId(planId));
        loadingDamageRepository.deleteAll(loadingDamageRepository.findByPlacementLoadPlanId(planId));
        deviationRepository.deleteAll(deviationRepository.findByPlacementLoadPlanId(planId));
        execution.setWorker(worker);
        execution.setStatus(LoadingExecutionStatus.IN_PROGRESS);
        execution.setStartedAt(LocalDateTime.now());
        execution.setCompletedAt(null);
        execution.setTotalDeviations(0);
        execution.setStagingRequired(staging);
        execution.setSealNumber(null);
        execution.setSealedAt(null);
        execution.setSealedBy(null);
        execution.setAbortReason(null);
        return execution;
    }

    /**
     * Mở lại phiên xếp của chuyến Đang xếp hàng (đang dở hoặc đã xếp xong — chờ xuất phát), kèm
     * trạng thái từng kiện để kho tiếp tục ở kiện chưa xử lý đầu tiên.
     */
    @Override
    @Transactional(readOnly = true)
    public StartLoadingResponse getSession(Long tripId) {
        User worker = currentUserService.getCurrentUser();
        Trip trip = requireCompanyTrip(tripId, worker);
        if (trip.getStatus() != TripStatus.LOADING) {
            throw new AppException(ErrorCode.TRIP_NOT_LOADING);
        }
        LoadPlan approvedPlan = loadPlanRepository
                .findFirstByJobTripIdAndApprovedTrueOrderByIdDesc(tripId)
                .orElseThrow(() -> new AppException(ErrorCode.LOADING_EXECUTION_NOT_FOUND));
        LoadingExecution execution = loadingExecutionRepository.findByLoadPlanId(approvedPlan.getId())
                .orElseThrow(() -> new AppException(ErrorCode.LOADING_EXECUTION_NOT_FOUND));
        return toSession(trip, approvedPlan, execution);
    }

    /** Read-only approved geometry; viewing never creates or reopens a loading execution. */
    @Override
    @Transactional(readOnly = true)
    public StartLoadingResponse getApprovedPlan(Long tripId) {
        Trip trip = requireCompanyTrip(tripId, currentUserService.getCurrentUser());
        if (trip.getStatus() != TripStatus.PLANNED && trip.getStatus() != TripStatus.LOADING) {
            throw new AppException(ErrorCode.TRIP_NOT_LOADING);
        }
        LoadPlan plan = loadPlanRepository.findFirstByJobTripIdAndApprovedTrueOrderByIdDesc(tripId)
                .orElseThrow(() -> new AppException(ErrorCode.LOADING_EXECUTION_NOT_FOUND));
        if (Boolean.TRUE.equals(plan.getStale())) throw new AppException(ErrorCode.PLAN_STALE);
        LoadingExecution execution = loadingExecutionRepository.findByLoadPlanId(plan.getId()).orElse(null);
        if ((trip.getStatus() == TripStatus.LOADING && execution == null)
                || (execution != null && execution.getStatus() != LoadingExecutionStatus.IN_PROGRESS
                    && execution.getStatus() != LoadingExecutionStatus.COMPLETED)) {
            throw new AppException(ErrorCode.LOADING_EXECUTION_NOT_FOUND);
        }
        return toSession(trip, plan, execution);
    }

    private StartLoadingResponse toSession(Trip trip, LoadPlan plan, LoadingExecution execution) {
        List<PlacementMarksRow> rows = packagePlacementRepository.findWithMarksByLoadPlanId(plan.getId());
        List<PackagePlacement> placements = rows.stream().map(PlacementMarksRow::getPlacement).toList();
        Set<Long> confirmed = placementConfirmationRepository.findByPlacementLoadPlanId(plan.getId()).stream()
                .map(confirmation -> confirmation.getPlacement() != null ? confirmation.getPlacement().getId() : null)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<Long> deviated = deviationRepository.findByPlacementLoadPlanId(plan.getId()).stream()
                .map(deviation -> deviation.getPlacement() != null ? deviation.getPlacement().getId() : null)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, DeliveryStop> stops = stopsByPackage(trip.getId());
        WarehouseProgress.State state = warehouseProgress.of(trip.getId(), plan.getId());

        List<PlacementStepResponse> steps = new ArrayList<>();
        int confirmedCount = 0;
        int deviationCount = 0;
        int damagedCount = 0;
        for (PlacementMarksRow row : rows) {
            PackagePlacement placement = row.getPlacement();
            String status;
            if (state.leftOut().contains(placement.getId())) {
                status = PlacementStepResponse.STATUS_DAMAGED;
                damagedCount++;
            } else if (confirmed.contains(placement.getId())) {
                status = PlacementStepResponse.STATUS_CONFIRMED;
                confirmedCount++;
            } else if (deviated.contains(placement.getId())) {
                status = PlacementStepResponse.STATUS_DEVIATION;
                deviationCount++;
            } else {
                status = PlacementStepResponse.STATUS_PENDING;
            }
            DeliveryStop stop = placement.getCargoPackage() != null
                    ? stops.get(placement.getCargoPackage().getId())
                    : null;
            PlacementStepResponse step = mapToStepResponse(placement, stop != null ? stop : placement.getStopZone(), status);
            withProgress(step, placement, state);
            withMarks(step, row.marks());
            steps.add(step);
        }
        boolean stagingRequired = execution != null && Boolean.TRUE.equals(execution.getStagingRequired());

        Vehicle vehicle = trip.getVehicle();
        VehicleType type = vehicle != null ? vehicle.getVehicleType() : null;
        return StartLoadingResponse.builder()
                .executionId(execution != null ? execution.getId() : null)
                .loadPlanId(plan.getId())
                .approved(plan.getApproved())
                .stale(plan.getStale())
                .tripId(trip.getId())
                .tripCode(trip.getTripCode())
                .vehicleInfo(formatVehicleInfo(vehicle))
                .vehicleId(vehicle != null ? vehicle.getId() : null)
                .originWarehouseId(trip.getOriginWarehouse() != null ? trip.getOriginWarehouse().getId() : null)
                .vehiclePresence(presenceOf(trip))
                .licensePlate(vehicle != null ? vehicle.getLicensePlate() : null)
                .vehicleTypeName(type != null ? type.getName() : null)
                .innerLength(type != null ? type.getInnerLength() : null)
                .innerWidth(type != null ? type.getInnerWidth() : null)
                .innerHeight(type != null ? type.getInnerHeight() : null)
                .doorWidth(type != null ? type.getDoorWidth() : null)
                .doorHeight(type != null ? type.getDoorHeight() : null)
                .maxPayloadKg(type != null ? type.getMaxPayloadKg() : null)
                .obstacles(type == null ? List.of()
                        : TripVehicleConfigResponse.of(vehicle).obstacles())
                .bodyStyle(VehicleBodyStyle.nameOf(type))
                .totalPackages(steps.size())
                .confirmedCount(confirmedCount)
                .deviationCount(deviationCount)
                .pendingCount(steps.size() - confirmedCount - deviationCount - damagedCount)
                .status(execution == null ? "NOT_STARTED" : execution.getStatus() != null ? execution.getStatus().name() : null)
                .startedAt(execution != null ? execution.getStartedAt() : null)
                .completedAt(execution != null ? execution.getCompletedAt() : null)
                .placements(steps)
                .stagingRequired(stagingRequired)
                .stagingComplete(execution != null && (!stagingRequired || state.stagingComplete(placements)))
                .stagedCount(state.stagedCount(placements))
                .openShortageCount(state.openShortages())
                .damagedCount(damagedCount)
                .pendingManualCount(state.pendingManual())
                .sealNumber(execution != null ? execution.getSealNumber() : null)
                .sealedAt(execution != null ? execution.getSealedAt() : null)
                .sealedByName(execution != null && execution.getSealedBy() != null ? execution.getSealedBy().getFullName() : null)
                .build();
    }

    /** Soạn hàng, báo thiếu và xác nhận tay của kho với kiện của vị trí này. */
    private static void withProgress(PlacementStepResponse step, PackagePlacement placement, WarehouseProgress.State state) {
        Long packageId = placement.getCargoPackage() != null ? placement.getCargoPackage().getId() : null;
        if (packageId == null) {
            return;
        }
        var staged = state.stagedByPackage().get(packageId);
        step.setStaged(staged != null);
        step.setStagingMethod(staged != null && staged.getMethod() != null ? staged.getMethod().name() : null);
        var shortage = state.shortageByPackage().get(packageId);
        step.setShortageStatus(shortage != null && shortage.getStatus() != null ? shortage.getStatus().name() : null);
        var manual = state.manualByPackage().get(packageId);
        if (manual != null) {
            step.setManualStatus(manual.getStatus() != null ? manual.getStatus().name() : null);
            step.setManualStep(manual.effectiveStep().name());
            step.setManualRejectReason(manual.getDecisionNote());
        }
    }

    /** Dấu hàng của kiện ở vị trí này, cho khung 3D của phiên kho. */
    private static void withMarks(PlacementStepResponse step, CargoMarks marks) {
        step.setHandlingClass(marks.handlingClass());
        step.setFragile(marks.fragile());
        step.setKeepUpright(marks.keepUpright());
        step.setPackagingKind(marks.packagingKind());
    }

    /** Điểm giao thật của từng kiện trong chuyến, đọc qua yêu cầu giao của từng điểm. */
    private Map<Long, DeliveryStop> stopsByPackage(Long tripId) {
        Map<Long, DeliveryStop> byPackage = new HashMap<>();
        for (DeliveryStop stop : deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(tripId)) {
            for (CargoPackage cargoPackage : tripPackageResolver.packagesOfStop(stop.getId())) {
                byPackage.putIfAbsent(cargoPackage.getId(), stop);
            }
        }
        return byPackage;
    }

    @Override
    @Transactional
    public ConfirmPlacementResponse confirmPlacement(Long placementId, Long workerId, ConfirmPlacementRequest request) {
        User worker = currentUserService.getCurrentUser();
        if (workerId != null && !workerId.equals(worker.getId())) {
            throw new AppException(ErrorCode.UNAUTHORIZED);
        }
        if (request == null || request.getTripId() == null) throw new AppException(ErrorCode.VALIDATION_ERROR);
        var session = lookup.activeSessionOfPlacement(placementId, request.getTripId());
        PackagePlacement placement = lookup.placement(session, placementId);
        WarehouseLabelVerifier.requireMatch(placement.getCargoPackage(), request.getMethod(), request.getCode());
        if (deviationRepository.existsByPlacementId(placementId) || warehouseProgress.isLeftOut(placementId))
            throw new AppException(ErrorCode.PLACEMENT_ALREADY_CONFIRMED);

        if (placementConfirmationRepository.existsByPlacementId(placementId)) {
            throw new AppException(ErrorCode.PLACEMENT_ALREADY_CONFIRMED);
        }

        List<PackagePlacement> allPlacements = packagePlacementRepository
                .findByLoadPlanIdOrderByStepSequenceAsc(placement.getLoadPlan().getId());
        requireStaged(placement, allPlacements);
        requireInSequence(placement, allPlacements);

        PlacementConfirmation confirmation = PlacementConfirmation.builder()
                .placement(placement)
                .method(LabelMethod.valueOf(request.getMethod().name()))
                .confirmedBy(worker)
                .confirmedAt(LocalDateTime.now())
                .build();

        confirmation = placementConfirmationRepository.save(confirmation);
        markLoaded(placement);

        // Audit log WAREHOUSE_CONFIRM
        Map<String, Object> newValues = new HashMap<>();
        newValues.put("placementId", placement.getId());
        newValues.put("confirmed", true);
        newValues.put("confirmedAt", confirmation.getConfirmedAt().toString());

        AuditLog auditLog = AuditLog.builder()
                .companyId(AuditCompany.ofPlan(placement.getLoadPlan()))
                .actionType("WAREHOUSE_CONFIRM")
                .entityName("PlacementConfirmation")
                .entityId(String.valueOf(confirmation.getId()))
                .user(worker)
                .newValues(newValues)
                .createdAt(Instant.now())
                .build();
        auditLogRepository.save(auditLog);

        // Find next placement in sequence
        PlacementStepResponse nextPlacement = findNextPlacement(allPlacements, placement.getStepSequence());

        log.info("Confirmed placement {} for load plan {}", placementId, placement.getLoadPlan().getId());

        return ConfirmPlacementResponse.builder()
                .placementId(placement.getId())
                .status("CONFIRMED")
                .confirmedAt(confirmation.getConfirmedAt())
                .nextPlacement(nextPlacement)
                .build();
    }

    @Override
    @Transactional
    public DeviationResponse recordDeviation(Long placementId, RecordDeviationRequest request) {
        User reporter = currentUserService.getCurrentUser();
        if (request.getReportedBy() != null && !request.getReportedBy().equals(reporter.getId())) {
            throw new AppException(ErrorCode.UNAUTHORIZED);
        }
        var session = lookup.activeSessionOfPlacement(placementId, request.getTripId());
        PackagePlacement placement = lookup.placement(session, placementId);
        if (placementConfirmationRepository.existsByPlacementId(placementId) || warehouseProgress.isLeftOut(placementId))
            throw new AppException(ErrorCode.PLACEMENT_ALREADY_CONFIRMED);
        requireInSequence(placement, session.placements());

        if (deviationRepository.existsByPlacementId(placementId)) {
            throw new AppException(ErrorCode.DEVIATION_ALREADY_RECORDED);
        }
        requireStaged(placement, packagePlacementRepository
                .findByLoadPlanIdOrderByStepSequenceAsc(placement.getLoadPlan().getId()));

        Deviation deviation = Deviation.builder()
                .placement(placement)
                .actualPosX(request.getActualPosX())
                .actualPosY(request.getActualPosY())
                .actualPosZ(request.getActualPosZ())
                .reason(request.getReason())
                .reportedBy(reporter)
                .reportedAt(LocalDateTime.now())
                .build();

        deviation = deviationRepository.save(deviation);
        // Sai lệch vị trí vẫn là kiện đã lên xe.
        markLoaded(placement);

        // Increment LoadingExecution.totalDeviations
        int totalDeviations = 1;
        Optional<LoadingExecution> executionOpt = loadingExecutionRepository.findByLoadPlanId(placement.getLoadPlan().getId());
        if (executionOpt.isPresent()) {
            LoadingExecution exec = executionOpt.get();
            int currentCount = exec.getTotalDeviations() != null ? exec.getTotalDeviations() : 0;
            totalDeviations = currentCount + 1;
            exec.setTotalDeviations(totalDeviations);
            loadingExecutionRepository.save(exec);
        }

        // Audit log DEVIATION_RECORDED
        Map<String, Object> newValues = new HashMap<>();
        newValues.put("placementId", placement.getId());
        newValues.put("actualPosX", request.getActualPosX());
        newValues.put("actualPosY", request.getActualPosY());
        newValues.put("actualPosZ", request.getActualPosZ());
        newValues.put("reason", request.getReason());

        AuditLog auditLog = AuditLog.builder()
                .companyId(AuditCompany.ofPlan(placement.getLoadPlan()))
                .actionType("DEVIATION_RECORDED")
                .entityName("Deviation")
                .entityId(String.valueOf(deviation.getId()))
                .user(reporter)
                .newValues(newValues)
                .createdAt(Instant.now())
                .build();
        auditLogRepository.save(auditLog);

        List<PackagePlacement> allPlacements = packagePlacementRepository
                .findByLoadPlanIdOrderByStepSequenceAsc(placement.getLoadPlan().getId());
        PlacementStepResponse nextPlacement = findNextPlacement(allPlacements, placement.getStepSequence());

        log.info("Recorded deviation for placement {} (total deviations: {})", placementId, totalDeviations);

        return DeviationResponse.builder()
                .deviationId(deviation.getId())
                .placementId(placement.getId())
                .actualPosX(deviation.getActualPosX())
                .actualPosY(deviation.getActualPosY())
                .actualPosZ(deviation.getActualPosZ())
                .reason(deviation.getReason())
                .totalDeviations(totalDeviations)
                .reportedAt(deviation.getReportedAt())
                .nextPlacement(nextPlacement)
                .build();
    }

    @Override
    @Transactional
    public CompleteLoadingResponse completeLoading(Long tripId) {
        var session = lookup.activeSession(tripId);
        User worker = session.worker();
        Trip trip = session.trip();
        LoadPlan approvedPlan = session.plan();
        LoadingExecution execution = session.execution();
        List<PackagePlacement> placements = session.placements();
        if (placements.isEmpty()) throw new AppException(ErrorCode.INCOMPLETE_LOADING);
        for (PackagePlacement placement : placements) lookup.placement(session, placement.getId());
        lookup.requireStagingComplete(session);

        List<Long> unhandledPlacementIds = new ArrayList<>();
        List<PackagePlacement> loaded = new ArrayList<>();
        for (PackagePlacement p : placements) {
            if (warehouseProgress.isLeftOut(p.getId())) {
                continue;
            }
            loaded.add(p);
            boolean handled = placementConfirmationRepository.existsByPlacementId(p.getId())
                    || deviationRepository.existsByPlacementId(p.getId());
            if (!handled) {
                unhandledPlacementIds.add(p.getId());
            }
        }

        if (loaded.isEmpty()) throw new AppException(ErrorCode.INCOMPLETE_LOADING);
        if (!unhandledPlacementIds.isEmpty()) {
            throw new IncompleteLoadingException("Quá trình bốc xếp chưa hoàn tất, còn "
                    + unhandledPlacementIds.size() + " kiện hàng chưa được xác nhận hoặc ghi nhận sai lệch");
        }
        WarehouseProgress.State state = warehouseProgress.of(tripId, approvedPlan.getId());
        if ((state != null && state.pendingManual() > 0) || warehouseProgress.hasPendingManual(tripId, approvedPlan.getId())) {
            throw new AppException(ErrorCode.LOADING_MANUAL_CONFIRM_PENDING);
        }

        execution.setStatus(LoadingExecutionStatus.COMPLETED);
        execution.setCompletedAt(LocalDateTime.now());
        loadingExecutionRepository.save(execution);
        loaded.forEach(this::markLoaded);

        // Chuyến ở lại Đang xếp hàng (xếp xong — chờ xuất phát); tài xế bấm xuất phát mới sang
        // Đang vận chuyển (POST /api/driver/trips/{id}/start).

        // Audit log LOADING_COMPLETED
        Map<String, Object> newValues = new HashMap<>();
        newValues.put("tripId", trip.getId());
        newValues.put("status", "COMPLETED");
        newValues.put("tripStatus", trip.getStatus().name());
        newValues.put("completedAt", execution.getCompletedAt().toString());
        if (trip.getDriver() != null) {
            newValues.put("driverId", trip.getDriver().getId());
        }

        AuditLog auditLog = AuditLog.builder()
                .companyId(AuditCompany.ofTrip(trip))
                .actionType("LOADING_COMPLETED")
                .entityName("LoadingExecution")
                .entityId(String.valueOf(execution.getId()))
                .user(worker)
                .newValues(newValues)
                .createdAt(Instant.now())
                .build();
        auditLogRepository.save(auditLog);

        log.info("Completed loading execution {} for trip {}", execution.getId(), trip.getTripCode());

        return CompleteLoadingResponse.builder()
                .executionId(execution.getId())
                .tripId(trip.getId())
                .tripCode(trip.getTripCode())
                .status(execution.getStatus().name())
                .tripStatus(trip.getStatus().name())
                .totalPackages(loaded.size())
                .totalDeviations(execution.getTotalDeviations() != null ? execution.getTotalDeviations() : 0)
                .completedAt(execution.getCompletedAt())
                .build();
    }

    private PlacementStepResponse findNextPlacement(List<PackagePlacement> allPlacements, Integer currentSequence) {
        return allPlacements.stream()
                .filter(p -> p.getStepSequence() > currentSequence)
                .filter(p -> !handled(p))
                .findFirst()
                .map(p -> mapToStepResponse(p, stopOf(p), PlacementStepResponse.STATUS_PENDING))
                .orElse(null);
    }

    /** Vị trí đã xử lý: đã xác nhận, đã ghi sai lệch, hoặc là kiện hỏng bị bỏ lại kho. */
    private boolean handled(PackagePlacement placement) {
        return placementConfirmationRepository.existsByPlacementId(placement.getId())
                || deviationRepository.existsByPlacementId(placement.getId())
                || warehouseProgress.isLeftOut(placement.getId());
    }

    /** Mọi vị trí đứng trước vị trí này theo thứ tự xếp phải đã xử lý. */
    private void requireInSequence(PackagePlacement placement, List<PackagePlacement> allPlacements) {
        for (PackagePlacement p : allPlacements) {
            if (p.getStepSequence() < placement.getStepSequence() && !handled(p)) {
                throw new AppException(ErrorCode.INVALID_SEQUENCE_ORDER);
            }
        }
    }

    /** Phiên có bước soạn hàng: xếp chỉ sau khi soạn đủ. */
    private void requireStaged(PackagePlacement placement, List<PackagePlacement> allPlacements) {
        Trip trip = placement.getLoadPlan().getJob().getTrip();
        loadingExecutionRepository.findByLoadPlanId(placement.getLoadPlan().getId())
                .ifPresent(execution -> warehouseProgress.requireStagingComplete(execution, trip.getId(), allPlacements));
    }

    private DeliveryStop stopOf(PackagePlacement placement) {
        if (placement.getCargoPackage() != null) {
            Optional<DeliveryStop> stop = tripPackageResolver.stopOfPackage(placement.getCargoPackage());
            if (stop.isPresent()) {
                return stop.get();
            }
        }
        return placement.getStopZone();
    }

    private PlacementStepResponse mapToStepResponse(PackagePlacement p, DeliveryStop stop, String status) {
        String packageName = null;
        String barcode = null;
        String packageCode = null;
        String qrToken = null;
        Long packageId = null;
        BigDecimal weightKg = null;

        if (p.getCargoPackage() != null) {
            packageId = p.getCargoPackage().getId();
            barcode = p.getCargoPackage().getTrackingBarcode();
            packageCode = p.getCargoPackage().getPackageCode();
            qrToken = p.getCargoPackage().getQrToken();
            weightKg = p.getCargoPackage().getActualWeightKg();
            if (p.getCargoPackage().getPackageType() != null) {
                packageName = p.getCargoPackage().getPackageType().getName();
                if (weightKg == null) {
                    weightKg = p.getCargoPackage().getPackageType().getWeightKg();
                }
            }
        }
        if (packageName == null) {
            packageName = barcode != null ? barcode : "Kiện hàng #" + p.getId();
        }

        return PlacementStepResponse.builder()
                .placementId(p.getId())
                .packageId(packageId)
                .packageName(packageName)
                .packageCode(packageCode)
                .trackingBarcode(barcode)
                .qrToken(qrToken)
                .posX(p.getPosX())
                .posY(p.getPosY())
                .posZ(p.getPosZ())
                .packedLength(p.getPackedLength())
                .packedWidth(p.getPackedWidth())
                .packedHeight(p.getPackedHeight())
                .rotation(p.getRotationType())
                .weightKg(weightKg)
                .sequence(p.getStepSequence())
                .stopId(stop != null ? stop.getId() : null)
                .stopSequence(stop != null ? stop.getStopSequence() : null)
                .stopName(stop != null ? stop.getStopName() : null)
                .status(status)
                .build();
    }

    private Long companyOf(User user) {
        if (user.getCompany() == null) {
            throw new AppException(ErrorCode.USER_COMPANY_NOT_FOUND);
        }
        return user.getCompany().getId();
    }

    private Trip requireCompanyTrip(Long tripId, User user) {
        return tripRepository.findByIdAndCompanyId(tripId, companyOf(user))
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
    }

    private void markLoaded(PackagePlacement placement) {
        CargoPackage cargoPackage = placement.getCargoPackage();
        if (cargoPackage != null
                && (cargoPackage.getStatus() == PackageStatus.PENDING
                || cargoPackage.getStatus() == PackageStatus.PLANNED)) {
            cargoPackage.setStatus(PackageStatus.LOADED);
        }
    }

    /** Xe, kho xuất phát và nơi xe đang ở của chuyến: kho thấy trước việc tài xế sẽ bị chặn xuất phát. */
    private WarehouseTaskResponse withVehicle(Trip trip, WarehouseTaskResponse task) {
        task.setVehicleId(trip.getVehicle() != null ? trip.getVehicle().getId() : null);
        task.setOriginWarehouseId(trip.getOriginWarehouse() != null ? trip.getOriginWarehouse().getId() : null);
        task.setVehiclePresence(presenceOf(trip));
        return task;
    }

    /** Chỉ đọc nơi xe đang ở theo kho ghi nhận; không ghi gì. */
    private VehiclePresenceSummary presenceOf(Trip trip) {
        if (trip.getVehicle() == null || trip.getVehicle().getId() == null
                || trip.getCompany() == null || trip.getCompany().getId() == null) {
            return null;
        }
        var presence = presenceStore.presence(trip.getVehicle().getId(), trip.getCompany().getId());
        return presence == null ? null : new VehiclePresenceSummary(presence.status(), presence.warehouseId());
    }

    private String formatVehicleInfo(Vehicle vehicle) {
        if (vehicle == null) {
            return "Chưa gán xe";
        }
        String typeName = vehicle.getVehicleType() != null ? vehicle.getVehicleType().getName() : "Không rõ loại";
        return vehicle.getLicensePlate() + " (" + typeName + ")";
    }
}
