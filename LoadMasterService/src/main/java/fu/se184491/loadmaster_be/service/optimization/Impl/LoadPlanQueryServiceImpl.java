package fu.se184491.loadmaster_be.service.optimization.Impl;

import fu.se184491.loadmaster_be.client.OptimizationClient;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobStatusResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.TripLoadPlansResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.UnplacedPackageResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanReadRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanReadRepository.JobOwner;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanReadRepository.PlanWithCompany;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import fu.se184491.loadmaster_be.service.optimization.manual.StopZoneResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
@Slf4j
public class LoadPlanQueryServiceImpl implements LoadPlanQueryService {

    private final LoadPlanReadRepository readRepository;
    private final TripRepository tripRepository;
    private final CurrentUserService currentUserService;
    private final OptimizationClient optimizationClient;
    private final StopZoneResolver stopZoneResolver;
    private final InterruptedOptimizationJobService interruptedJobs;
    private final PlatformTransactionManager transactionManager;

    @Override
    @Transactional(readOnly = true)
    public TripLoadPlansResponse getTripLoadPlans(Long tripId) {
        Long companyId = currentUserService.getCurrentCompanyId();
        tripRepository.findByIdAndCompanyId(tripId, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));

        List<LoadPlanDetailResponse> plans = withItems(readRepository.findPlansByTrip(tripId));
        Long approvedPlanId = plans.stream()
                .filter(plan -> Boolean.TRUE.equals(plan.getApproved()))
                .map(LoadPlanDetailResponse::getId)
                .max(Comparator.naturalOrder())
                .orElse(null);

        return TripLoadPlansResponse.builder()
                .tripId(tripId)
                .approvedPlanId(approvedPlanId)
                .plans(plans)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public LoadPlanDetailResponse getPlan(Long planId) {
        return withItems(List.of(ownedPlan(planId))).get(0);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LoadPlanDetailResponse> getJobPlans(String jobUuid) {
        JobOwner owner = requireOwnedJob(jobUuid);
        return withItems(readRepository.findPlansByJob(owner.jobId()));
    }

    @Override
    @Transactional(readOnly = true)
    public OptimizationJobStatusResponse getJobStatus(String jobUuid) {
        JobOwner owner = requireOwnedJob(jobUuid);
        OptimizationJobStatusResponse status = readRepository.findJobStatus(owner.jobId())
                .orElseThrow(() -> new AppException(ErrorCode.OPTIMIZATION_JOB_NOT_FOUND));
        // One Spring transaction so JPA (user/company) and JdbcTemplate share the Hikari connection.
        // Polling this endpoint with open-in-view plus a second checkout exhausted DB_MAX_POOL_SIZE=3.
        return status;
    }

    @Override
    public JobOwner requireOwnedJob(String jobUuid) {
        Long companyId = currentUserService.getCurrentCompanyId();
        return readRepository.findJobOwner(jobUuid)
                .filter(owner -> Objects.equals(owner.companyId(), companyId))
                .orElseThrow(() -> new AppException(ErrorCode.OPTIMIZATION_JOB_NOT_FOUND));
    }

    @Override
    public void requireOwnedPlan(Long planId) {
        ownedPlan(planId);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public LoadPlanDetailResponse approvePlan(Long planId) {
        LoadPlanDetailResponse plan = ownedPlan(planId);
        if (Boolean.TRUE.equals(plan.getApproved())) {
            throw new AppException(ErrorCode.PLAN_ALREADY_APPROVED);
        }
        if (Boolean.TRUE.equals(plan.getStale())) {
            throw new AppException(ErrorCode.PLAN_STALE);
        }
        // Python rechecks and locks Trip -> Plan in its committing transaction.
        // Do not hold a Java Trip lock across HTTP: the Python writer needs that same row.
        tripRepository.findById(plan.getTripId())
                .filter(trip -> trip.getStatus() == TripStatus.PLANNED)
                .orElseThrow(() -> new AppException(ErrorCode.PLAN_TRIP_NOT_PLANNED));
        User approver = currentUserService.getCurrentUser();
        optimizationClient.approvePlan(planId, approver.getId());
        // Self-invocation of getPlan does not apply its read-only transaction annotation.
        // Assemble the DTO (including lazy vehicle/type and stop data) only after HTTP ends.
        var readback = new TransactionTemplate(transactionManager);
        readback.setReadOnly(true);
        return readback.execute(status -> getPlan(planId));
    }

    private LoadPlanDetailResponse ownedPlan(Long planId) {
        Long companyId = currentUserService.getCurrentCompanyId();
        return readRepository.findPlan(planId)
                .filter(found -> Objects.equals(found.companyId(), companyId))
                .map(PlanWithCompany::plan)
                .orElseThrow(() -> new AppException(ErrorCode.LOAD_PLAN_NOT_FOUND));
    }

    /**
     * Gắn kiện đã xếp và kiện không xếp được vào từng phương án (hai câu truy vấn cho cả danh sách), rồi vùng theo điểm giao
     * khi dựng lại được ({@link StopZoneResolver#attach}).
     */
    private List<LoadPlanDetailResponse> withItems(List<LoadPlanDetailResponse> plans) {
        Map<Long, LoadPlanDetailResponse> byId = new LinkedHashMap<>();
        for (LoadPlanDetailResponse plan : plans) {
            plan.setPlacements(new ArrayList<>());
            plan.setUnplaced(new ArrayList<>());
            byId.put(plan.getId(), plan);
        }
        if (byId.isEmpty()) {
            return plans;
        }
        for (LoadPlanReadRepository.PlacementRow row : readRepository.findPlacements(byId.keySet())) {
            LoadPlanDetailResponse plan = byId.get(row.planId());
            if (plan != null) {
                List<PlacementDetailResponse> placements = plan.getPlacements();
                placements.add(row.placement());
            }
        }
        for (LoadPlanReadRepository.UnplacedRow row : readRepository.findUnplaced(byId.keySet())) {
            LoadPlanDetailResponse plan = byId.get(row.planId());
            if (plan != null) {
                List<UnplacedPackageResponse> unplaced = plan.getUnplaced();
                unplaced.add(row.unplaced());
            }
        }
        Map<Long, Integer> innerLengthByTrip = new HashMap<>();
        for (LoadPlanDetailResponse plan : plans) {
            if (plan.getTripId() == null) {
                continue;
            }
            if (!innerLengthByTrip.containsKey(plan.getTripId())) {
                innerLengthByTrip.put(plan.getTripId(), tripRepository.findById(plan.getTripId())
                        .map(Trip::getVehicle)
                        .map(vehicle -> vehicle.getVehicleType())
                        .map(VehicleType::getInnerLength)
                        .orElse(null));
            }
            Integer innerLength = innerLengthByTrip.get(plan.getTripId());
            stopZoneResolver.attach(plan, innerLength);
        }
        return plans;
    }
}
