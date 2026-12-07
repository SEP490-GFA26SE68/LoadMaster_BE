package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizationJob;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizationJobRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/** Republish job RETRY khi tới hạn. Probe Goong trước; không cần event “Goong restored”. */
@Component
@Slf4j
public class RouteOptimizeRetryScheduler {

    private final RouteOptimizationJobRepository jobRepository;
    private final RouteOptimizationJobService jobService;
    private final RouteOptimizeJobSupport jobSupport;
    private final GoongMapsClient goongMapsClient;

    public RouteOptimizeRetryScheduler(
            RouteOptimizationJobRepository jobRepository,
            RouteOptimizationJobService jobService,
            RouteOptimizeJobSupport jobSupport,
            GoongMapsClient goongMapsClient
    ) {
        this.jobRepository = jobRepository;
        this.jobService = jobService;
        this.jobSupport = jobSupport;
        this.goongMapsClient = goongMapsClient;
    }

    @Scheduled(fixedDelayString = "${app.route-optimize.retry.poll-ms:5000}")
    @org.springframework.transaction.annotation.Transactional
    public void republishDueRetries() {
        LocalDateTime now = RouteOptimizeJobSupport.nowVn();
        List<RouteOptimizationJob> due = jobRepository.findDueRetries(RouteOptimizationJobStatus.RETRY, now);
        if (due.isEmpty()) {
            return;
        }
        boolean goongUp = goongMapsClient.isReachable();
        for (RouteOptimizationJob job : due) {
            if (job.getStatus() != RouteOptimizationJobStatus.RETRY) {
                continue;
            }
            if (RouteOptimizeBackoff.exhausted(
                    job.getAttemptCount() == null ? 0 : job.getAttemptCount(),
                    job.getCreatedAt(),
                    now
            )) {
                jobSupport.markFailed(job.getJobUuid(), RouteOptimizeBackoff.GOONG_UNAVAILABLE);
                continue;
            }
            if (!goongUp) {
                continue;
            }
            jobService.enqueueRetry(job);
        }
    }
}
