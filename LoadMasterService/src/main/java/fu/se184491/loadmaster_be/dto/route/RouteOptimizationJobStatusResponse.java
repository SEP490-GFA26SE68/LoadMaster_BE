package fu.se184491.loadmaster_be.dto.route;

import java.time.LocalDateTime;

/** GET job tối ưu tuyến. `runId` có khi COMPLETED; FE đọc A · B · C qua route-plans. */
public class RouteOptimizationJobStatusResponse {

    private final String jobUuid;
    private final String status;
    private final String runId;
    private final String failureCode;
    private final LocalDateTime nextAttemptAt;
    private final int attemptCount;

    public RouteOptimizationJobStatusResponse(
            String jobUuid,
            String status,
            String runId,
            String failureCode,
            LocalDateTime nextAttemptAt,
            int attemptCount
    ) {
        this.jobUuid = jobUuid;
        this.status = status;
        this.runId = runId;
        this.failureCode = failureCode;
        this.nextAttemptAt = nextAttemptAt;
        this.attemptCount = attemptCount;
    }

    public String getJobUuid() {
        return jobUuid;
    }

    public String getStatus() {
        return status;
    }

    public String getRunId() {
        return runId;
    }

    public String getFailureCode() {
        return failureCode;
    }

    public LocalDateTime getNextAttemptAt() {
        return nextAttemptAt;
    }

    public int getAttemptCount() {
        return attemptCount;
    }
}
