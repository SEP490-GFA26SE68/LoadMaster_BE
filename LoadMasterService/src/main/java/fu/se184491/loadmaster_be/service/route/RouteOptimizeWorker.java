package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizationJob;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.MissingCoordinatesException;
import fu.se184491.loadmaster_be.exception.RouteOptimizationUnavailableException;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizationJobRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Chạy Goong + ghi A · B · C. Fail thì không coi là xong: job RETRY, không lưu phương án dở.
 */
@Service
@Slf4j
public class RouteOptimizeWorker {

    private final RouteOptimizationJobRepository jobRepository;
    private final RouteOptimizationJobService jobService;
    private final RouteOptimizationService routeOptimizationService;
    private final RouteOptimizeJobSupport jobSupport;

    public RouteOptimizeWorker(
            RouteOptimizationJobRepository jobRepository,
            RouteOptimizationJobService jobService,
            RouteOptimizationService routeOptimizationService,
            RouteOptimizeJobSupport jobSupport
    ) {
        this.jobRepository = jobRepository;
        this.jobService = jobService;
        this.routeOptimizationService = routeOptimizationService;
        this.jobSupport = jobSupport;
    }

    public void execute(String jobUuid) {
        RouteOptimizationJob snapshot = jobRepository.findByJobUuidWithTrip(jobUuid).orElse(null);
        if (snapshot == null || RouteOptimizeJobSupport.isTerminal(snapshot.getStatus())) {
            return;
        }
        if (snapshot.getStatus() == RouteOptimizationJobStatus.RUNNING) {
            return;
        }
        Long tripId = snapshot.getTrip().getId();
        Long companyId = snapshot.getCompanyId();
        Long actorUserId = snapshot.getRequestedByUserId();
        String expectedFingerprint = snapshot.getStopFingerprint();
        if (!jobSupport.claimRunning(jobUuid)) {
            return;
        }
        try {
            RouteOptimizationJobService.PreparedTrip prepared = jobService.prepare(companyId, tripId);
            String fingerprint = RouteStopFingerprint.of(prepared.trip(), prepared.stops());
            if (!fingerprint.equals(expectedFingerprint)) {
                jobSupport.markCancelled(jobUuid);
                return;
            }
            RouteOptimizationRunResponse run = routeOptimizationService.optimizeRoute(
                    companyId, tripId, actorUserId);
            jobSupport.markCompleted(jobUuid, run.getRunId());
        } catch (RouteOptimizationUnavailableException exception) {
            log.warn("Goong unavailable for route optimize job {}: {}", jobUuid, exception.getMessage());
            jobSupport.markRetryOrFailed(jobUuid);
        } catch (AppException exception) {
            log.warn("Route optimize job {} failed: {}", jobUuid, exception.getErrorCode());
            jobSupport.markFailed(jobUuid, exception.getErrorCode().name());
        } catch (MissingCoordinatesException exception) {
            log.warn("Route optimize job {} missing coordinates", jobUuid);
            jobSupport.markFailed(jobUuid, "MISSING_STOP_COORDINATES");
        } catch (RuntimeException exception) {
            log.error("Route optimize job {} failed unexpectedly", jobUuid, exception);
            jobSupport.markFailed(jobUuid, "INTERNAL_ERROR");
        }
    }
}
