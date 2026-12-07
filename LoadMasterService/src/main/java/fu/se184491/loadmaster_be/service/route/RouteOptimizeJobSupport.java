package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizationJob;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizationJobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

@Service
public class RouteOptimizeJobSupport {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private final RouteOptimizationJobRepository jobRepository;

    public RouteOptimizeJobSupport(RouteOptimizationJobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    static LocalDateTime nowVn() {
        return LocalDateTime.now(VN);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claimRunning(String jobUuid) {
        return jobRepository.claimRunning(
                jobUuid,
                nowVn(),
                RouteOptimizationJobStatus.RUNNING,
                List.of(RouteOptimizationJobStatus.PENDING, RouteOptimizationJobStatus.RETRY)
        ) == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompleted(String jobUuid, String runId) {
        RouteOptimizationJob job = jobRepository.findByJobUuid(jobUuid).orElse(null);
        if (job == null || isTerminal(job.getStatus())) {
            return;
        }
        LocalDateTime now = nowVn();
        job.setStatus(RouteOptimizationJobStatus.COMPLETED);
        job.setRunId(runId);
        job.setFailureCode(null);
        job.setNextAttemptAt(null);
        job.setFinishedAt(now);
        jobRepository.save(job);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markRetryOrFailed(String jobUuid) {
        RouteOptimizationJob job = jobRepository.findByJobUuid(jobUuid).orElse(null);
        if (job == null || isTerminal(job.getStatus())) {
            return;
        }
        LocalDateTime now = nowVn();
        int attempts = (job.getAttemptCount() == null ? 0 : job.getAttemptCount()) + 1;
        job.setAttemptCount(attempts);
        job.setFailureCode(RouteOptimizeBackoff.GOONG_UNAVAILABLE);
        if (RouteOptimizeBackoff.exhausted(attempts, job.getCreatedAt(), now)) {
            job.setStatus(RouteOptimizationJobStatus.FAILED);
            job.setNextAttemptAt(null);
            job.setFinishedAt(now);
        } else {
            job.setStatus(RouteOptimizationJobStatus.RETRY);
            job.setNextAttemptAt(now.plusSeconds(RouteOptimizeBackoff.delaySeconds(attempts)));
            job.setFinishedAt(null);
        }
        jobRepository.save(job);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(String jobUuid, String failureCode) {
        RouteOptimizationJob job = jobRepository.findByJobUuid(jobUuid).orElse(null);
        if (job == null || isTerminal(job.getStatus())) {
            return;
        }
        LocalDateTime now = nowVn();
        job.setStatus(RouteOptimizationJobStatus.FAILED);
        job.setFailureCode(failureCode);
        job.setNextAttemptAt(null);
        job.setFinishedAt(now);
        jobRepository.save(job);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCancelled(String jobUuid) {
        RouteOptimizationJob job = jobRepository.findByJobUuid(jobUuid).orElse(null);
        if (job == null || isTerminal(job.getStatus())) {
            return;
        }
        LocalDateTime now = nowVn();
        job.setStatus(RouteOptimizationJobStatus.CANCELLED);
        job.setNextAttemptAt(null);
        job.setFinishedAt(now);
        jobRepository.save(job);
    }

    static boolean isTerminal(RouteOptimizationJobStatus status) {
        return status == RouteOptimizationJobStatus.COMPLETED
                || status == RouteOptimizationJobStatus.FAILED
                || status == RouteOptimizationJobStatus.CANCELLED;
    }
}
