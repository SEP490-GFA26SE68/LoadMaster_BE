package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.client.OptimizationClient;
import fu.se184491.loadmaster_be.client.OptimizationDispatchRejectedException;
import fu.se184491.loadmaster_be.client.OptimizationDispatchAcknowledgement;
import fu.se184491.loadmaster_be.constant.optimization.*;
import fu.se184491.loadmaster_be.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class OptimizationSubmissionService {
    private final OptimizationAdmissionService admission;
    private final OptimizationClient client;
    private final OptimizationTimeLimitPolicy timeLimits;
    /** Lớp 3 của gợi ý xe (Review 3 giai đoạn 5). Vắng (test dựng tay) = không gửi xe nhỏ hơn. */
    private SmallerVehicleFinder smallerVehicles;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSmallerVehicles(SmallerVehicleFinder smallerVehicles) {
        this.smallerVehicles = smallerVehicles;
    }

    public ApiResponse<Map<String, String>> submitInitial(Long tripId, String key) {
        // Separate proxied service: transaction commits here before Python can see the job.
        int seconds = timeLimits.secondsForTrip(tripId);
        return dispatch(tripId, admission.reserve(tripId, null, OptimizationObjective.MAX_VOLUME, seconds, null, key));
    }

    /** "Chạy lại tối ưu": job có seed do máy chủ sinh (1 credit), rồi gửi sang OptimizeService như lần chạy đầu. */
    public ApiResponse<Map<String, String>> submitRerun(Long tripId, String key) {
        int seconds = timeLimits.secondsForTrip(tripId);
        return dispatch(tripId, admission.reserveRerun(tripId, OptimizationObjective.MAX_VOLUME, seconds, key));
    }

    private ApiResponse<Map<String, String>> dispatch(Long tripId, fu.se184491.loadmaster_be.entity.optimization.OptimizationJob job) {
        long dispatchStarted = System.nanoTime();
        String dispatch = "ALREADY_ACCEPTED";
        if (job.getStatus() == OptimizationJobStatus.PENDING) {
            log.info("optimization_submission job_uuid={} trip_id={} stage=dispatch_started", job.getJobUuid(), tripId);
            try {
                var request = new java.util.HashMap<String, Object>();
                request.put("trip_id", tripId); request.put("job_uuid", job.getJobUuid());
                // OptimizeService đọc seed của job trong DB; gửi kèm để yêu cầu nói rõ đây là lần chạy lại.
                if (job.getSeed() != null) request.put("seed", job.getSeed());
                boolean v2 = job.getExecutionGeneration() != null;
                if (v2) request.put("protocol_version", 2);
                Long smaller = smallerVehicleOf(job);
                if (smaller != null) request.put("smaller_vehicle_id", smaller);
                var response = client.createJob(request);
                var acknowledgedStatus = v2 ? OptimizationDispatchAcknowledgement.verifyV2(response, job.getJobUuid())
                        : OptimizationDispatchAcknowledgement.verify(response, job.getJobUuid());
                dispatch = acknowledgedStatus == null || acknowledgedStatus == OptimizationJobStatus.PENDING
                        ? "ACCEPTED" : "ALREADY_ACCEPTED";
            } catch (OptimizationDispatchRejectedException ex) {
                // Only this attempt was rejected. A concurrent ACK may still be waiting to claim PENDING.
                // Preserve the committed job/ledger and existing AppException HTTP contract; do not refund.
                log.warn("optimization_submission job_uuid={} trip_id={} stage=dispatch_rejected error_code={}",
                        job.getJobUuid(), tripId, ex.getErrorCode().name());
                // This identifies the reserved action, not a promise that remote terminal commit/refund happened.
                ex.setDetails(Map.of("job_id", job.getJobUuid(), "trip_id", tripId));
                throw ex;
            } catch (RuntimeException ex) {
                // Response loss is ambiguous: Python may already own RUNNING. Never refund/recreate here.
                // PENDING is durable and can be submitted again with the SAME key.
                log.warn("optimization_submission job_uuid={} trip_id={} stage=dispatch_unknown exception_type={}",
                        job.getJobUuid(), tripId, ex.getClass().getSimpleName());
                dispatch = "UNKNOWN";
            }
        }
        log.info("optimization_submission job_uuid={} trip_id={} stage=dispatch_finished dispatch_status={} elapsed_ms={}",
                job.getJobUuid(), tripId, dispatch, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - dispatchStarted));
        return ApiResponse.success("Optimization action reserved", Map.of(
                "job_id", job.getJobUuid(), "dispatch_status", dispatch));
    }

    /** Xe nhỏ hơn liền trước cho job Ultimate (G9); mọi lỗi → null, không bao giờ cản việc gửi job. */
    private Long smallerVehicleOf(fu.se184491.loadmaster_be.entity.optimization.OptimizationJob job) {
        if (smallerVehicles == null) return null;
        try {
            return smallerVehicles.forJob(job);
        } catch (RuntimeException ex) {
            log.warn("optimization_submission job_uuid={} stage=smaller_vehicle_skipped exception_type={}",
                    job.getJobUuid(), ex.getClass().getSimpleName());
            return null;
        }
    }
}
