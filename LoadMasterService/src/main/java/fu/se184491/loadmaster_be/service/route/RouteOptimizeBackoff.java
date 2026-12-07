package fu.se184491.loadmaster_be.service.route;

import java.time.LocalDateTime;

/** Backoff replay khi Goong sập: 15s, 45s, 2 phút, trần 15 phút. */
public final class RouteOptimizeBackoff {

    public static final String GOONG_UNAVAILABLE = "GOONG_UNAVAILABLE";
    public static final int MAX_ATTEMPTS = 10;
    public static final int DEADLINE_MINUTES = 15;
    static final int[] BACKOFF_SECONDS = {15, 45, 120, 900};

    private RouteOptimizeBackoff() {
    }

    public static int delaySeconds(int attemptCount) {
        int index = Math.max(0, attemptCount - 1);
        if (index >= BACKOFF_SECONDS.length) {
            return BACKOFF_SECONDS[BACKOFF_SECONDS.length - 1];
        }
        return BACKOFF_SECONDS[index];
    }

    public static boolean pastDeadline(LocalDateTime createdAt, LocalDateTime now) {
        return createdAt != null && !now.isBefore(createdAt.plusMinutes(DEADLINE_MINUTES));
    }

    public static boolean exhausted(int attemptCount, LocalDateTime createdAt, LocalDateTime now) {
        return attemptCount >= MAX_ATTEMPTS || pastDeadline(createdAt, now);
    }
}
