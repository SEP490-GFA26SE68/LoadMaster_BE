package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.constant.billing.SubscriptionTier;
import fu.se184491.loadmaster_be.constant.optimization.*;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.exception.*;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.optimization.*;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
@RequiredArgsConstructor
public class OptimizationAdmissionService {
    private final CurrentUserService currentUser;
    private final CompanyRepository companies;
    private final TripRepository trips;
    private final LoadPlanRepository plans;
    private final OptimizationJobRepository jobs;
    private final OptimizationEntitlementService entitlements;
    private final CreditService credits;
    private final OptimizationOrientationPreflight orientationPreflight;
    private final fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheckService capacityCheck;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    @org.springframework.beans.factory.annotation.Value("${app.optimization.lifecycle-v2.enabled:false}")
    private boolean lifecycleV2;
    @org.springframework.beans.factory.annotation.Value("${app.optimization.lifecycle-v2.dispatch-deadline-seconds:120}")
    private long dispatchDeadlineSeconds;

    /** Phương án của các job ở các trạng thái này là "lần chạy thành công" để cho phép chạy lại. */
    private static final List<OptimizationJobStatus> FINISHED_WITH_PLANS =
            List.of(OptimizationJobStatus.COMPLETED, OptimizationJobStatus.PARTIAL);

    @Transactional
    public OptimizationJob reserve(Long tripId, Long parentPlanId, OptimizationObjective objective,
                                   int seconds, Integer seed, String key) {
        return admit(tripId, parentPlanId, objective, seconds, seed, false, key);
    }

    /**
     * "Chạy lại tối ưu": như lần chạy đầu nhưng máy chủ tự sinh seed (int dương) cho job — OptimizeService đọc seed
     * của job nên các chuỗi tìm kiếm đi đường khác lần trước — và giá {@code RERUN_OPTIMIZATION_CREDIT_COST}
     * (CreditServiceImpl nhận ra job chạy lại qua seed khác null). Chỉ khi chuyến Đã lập kế hoạch và đã có phương án
     * còn hiệu lực của một job COMPLETED / PARTIAL; không thì 409 {@code OPTIMIZATION_RERUN_NOT_AVAILABLE}, không
     * tạo job, không trừ credit. Lặp cùng Idempotency-Key trả đúng job cũ (seed cũ), không sinh seed mới.
     */
    @Transactional
    public OptimizationJob reserveRerun(Long tripId, OptimizationObjective objective, int seconds, String key) {
        return admit(tripId, null, objective, seconds, null, true, key);
    }

    private OptimizationJob admit(Long tripId, Long parentPlanId, OptimizationObjective objective,
                                  int seconds, Integer seed, boolean rerun, String key) {
        if (key == null || key.isBlank() || key.length() > 128 || seconds < 10 || seconds > 600) {
            throw new AppException(ErrorCode.VALIDATION_ERROR);
        }
        Long companyId = currentUser.getCurrentCompanyId();
        if (companyId == null) throw new AccessDeniedException("Company is required");
        // Khoá chuyến trước khi khoá công ty, cùng thứ tự với lệnh đổi thứ tự điểm giao: lần chạy mới hoặc được lệnh đó thấy và kết
        // thúc, hoặc nhận việc sau và xếp theo thứ tự mới. Chuyến không có hay của công ty khác thì các phép kiểm bên dưới trả lời.
        trips.findByIdAndCompanyIdForUpdate(tripId, companyId).ifPresent(entityManager::refresh);
        var company = companies.findByIdForUpdate(companyId)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));
        // A user lookup may already have loaded Company into the first-level cache before this lock.
        // Refresh under the held row lock so a concurrent suspension cannot leave a stale ACTIVE value.
        entityManager.refresh(company);
        if (company.getStatus() != fu.se184491.loadmaster_be.constant.company.CompanyStatus.ACTIVE) {
            throw new AccessDeniedException("Only an ACTIVE company may reserve an optimization action");
        }
        var trip = trips.findById(tripId)
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
        if (trip.getCompany() == null || !companyId.equals(trip.getCompany().getId())) {
            throw new AccessDeniedException("Trip belongs to another company");
        }
        if (parentPlanId != null) {
            var parent = plans.findById(parentPlanId)
                    .orElseThrow(() -> new AppException(ErrorCode.LOAD_PLAN_NOT_FOUND));
            if (parent.getJob() == null || parent.getJob().getTrip() == null
                    || !tripId.equals(parent.getJob().getTrip().getId())
                    || parent.getJob().getTrip().getCompany() == null
                    || !companyId.equals(parent.getJob().getTrip().getCompany().getId())) {
                throw new AccessDeniedException("Parent plan belongs to another trip/company");
            }
        }
        // Company-scoped key identifies the ACTION, not the button or trip. New key = new action.
        String uuid = UUID.nameUUIDFromBytes(("loadmaster-optimization-v1:" + companyId + ":" + key)
                .getBytes(StandardCharsets.UTF_8)).toString();
        var existing = jobs.findByJobUuid(uuid);
        if (existing.isPresent()) {
            var j = existing.get();
            if (j.getTrip() == null || !tripId.equals(j.getTrip().getId())
                    || !companyId.toString().equals(j.getCompanyId())
                    || !Objects.equals(parentPlanId, j.getParentPlanId()) || j.getObjective() != objective
                    // Không so giới hạn thời gian: máy chủ tự tính nó theo số kiện của chuyến lúc gửi, không phải
                    // tham số của người gọi. Lặp cùng khoá sau khi số kiện đổi vẫn là hành động cũ và nhận job cũ
                    // (giữ giới hạn đã ghi), không phải xung đột.
                    // Chạy lại: seed do máy chủ sinh lúc tạo job, lần lặp chỉ cần job cũ cũng là job chạy lại.
                    || (rerun ? j.getSeed() == null : !Objects.equals(seed, j.getSeed()))) {
                throw new AppException(ErrorCode.OPTIMIZATION_IDEMPOTENCY_CONFLICT);
            }
            credits.deductCredit(companyId, uuid); // verifies committed USAGE under lock; cannot charge twice.
            return j;
        }
        if (rerun) {
            if (trip.getStatus() != fu.se184491.loadmaster_be.constant.trip.TripStatus.PLANNED
                    || plans.countFreshPlansOfTrip(tripId, FINISHED_WITH_PLANS) == 0) {
                throw new AppException(ErrorCode.OPTIMIZATION_RERUN_NOT_AVAILABLE);
            }
            seed = newRerunSeed();
        } else if (trip.getStatus() == fu.se184491.loadmaster_be.constant.trip.TripStatus.DRAFT) {
            // Thứ tự dỡ (LIFO) lấy từ thứ tự điểm giao, nên chỉ cần chuyến đã chốt thứ tự; không đòi chuyến có tuyến.
            throw new AppException(ErrorCode.PLAN_TRIP_NOT_PLANNED,
                    "Chuyến chưa chốt thứ tự điểm giao nên chưa chạy tối ưu xếp hàng được");
        } else if (trip.getStatus() != fu.se184491.loadmaster_be.constant.trip.TripStatus.PLANNED) {
            // Kho đã bắt đầu xếp, xe đã chạy hay chuyến đã đóng: phương án mới không duyệt được nữa, không nhận và không trừ credit.
            throw new AppException(ErrorCode.TRIP_LOCKED,
                    "Chuyến không ở trạng thái Đã lập kế hoạch nên không chạy tối ưu xếp hàng được");
        }
        // Hành động mới: kiện có hướng đặt sai định dạng thì OptimizeService từ chối cả lần chạy. Báo ngay, kèm mã
        // kiện, trước khi tạo job hay trừ credit. Lặp lại một hành động đã giữ chỗ (nhánh trên) không kiểm lại.
        orientationPreflight.check(tripId);
        // Hàng bắt buộc xếp vượt xe trên tổng số: không cách xếp nào chở đủ, không giữ job, không trừ credit.
        capacityCheck.requireNoBlocking(trip);
        var sub = entitlements.requireActive(companyId);
        SubscriptionTier tier = sub.getPlan().getTier();
        var job = OptimizationJob.builder().trip(trip).jobUuid(uuid).parentPlanId(parentPlanId).vehicleId(OptimizationJob.vehicleIdOf(trip))
                .companyId(companyId.toString()).subscriptionTier(tier).algorithmTier(tier.name())
                .algorithmName(OptimizationAlgorithm.valueOf(sub.getPlan().getAlgorithmTier().name()))
                .objective(objective).timeLimitSec(seconds).seed(seed).status(OptimizationJobStatus.PENDING).build();
        if (lifecycleV2) {
            if (dispatchDeadlineSeconds <= 0) throw new IllegalStateException("Invalid dispatch deadline");
            job.setExecutionGeneration(0L);
            java.time.Instant databaseNow = (java.time.Instant) entityManager
                    .createNativeQuery("select clock_timestamp()", java.time.Instant.class).getSingleResult();
            job.setDispatchExpiresAt(databaseNow.plusSeconds(dispatchDeadlineSeconds));
        }
        jobs.saveAndFlush(job);
        credits.deductCredit(companyId, uuid);
        // Job + account + USAGE commit together, before any network/solver call.
        return job;
    }

    /** Seed của một lần chạy lại: int dương ngẫu nhiên (OptimizeService dựng hạt giống từng chuỗi từ nó). */
    static int newRerunSeed() {
        return java.util.concurrent.ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE);
    }
}
