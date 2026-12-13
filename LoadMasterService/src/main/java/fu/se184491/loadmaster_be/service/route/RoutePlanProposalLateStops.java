package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.dto.response.route.RoutePlanLateStopResponse;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Đọc {@code stopSchedules} / {@code deadlineMissedStops} trong proposal JSON của RoutePlan. */
public final class RoutePlanProposalLateStops {

    private RoutePlanProposalLateStops() {
    }

    public static List<RoutePlanLateStopResponse> build(
            Map<String, Object> proposal,
            List<Long> missedStopIds,
            Map<Long, LocalDateTime> deadlinesByStopId
    ) {
        if (missedStopIds == null || missedStopIds.isEmpty()) {
            return List.of();
        }
        Map<Long, LocalDateTime> arrivals = plannedArrivals(proposal);
        List<RoutePlanLateStopResponse> result = new ArrayList<>();
        for (Long stopId : missedStopIds) {
            if (stopId == null) {
                continue;
            }
            LocalDateTime planned = arrivals.get(stopId);
            LocalDateTime deadline = deadlinesByStopId == null ? null : deadlinesByStopId.get(stopId);
            if (planned == null || deadline == null || !planned.isAfter(deadline)) {
                continue;
            }
            result.add(RoutePlanLateStopResponse.builder()
                    .stopId(stopId)
                    .plannedArrival(planned)
                    .deadline(deadline)
                    .extensionMinutes(extensionMinutes(deadline, planned))
                    .build());
        }
        return result;
    }

    static int extensionMinutes(LocalDateTime deadline, LocalDateTime plannedArrival) {
        long seconds = Duration.between(deadline, plannedArrival).getSeconds();
        if (seconds <= 0) {
            return 0;
        }
        return (int) ((seconds + 59) / 60);
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, LocalDateTime> plannedArrivals(Map<String, Object> proposal) {
        Map<Long, LocalDateTime> arrivals = new HashMap<>();
        if (proposal == null) {
            return arrivals;
        }
        Object raw = proposal.get("stopSchedules");
        if (!(raw instanceof List<?> schedules)) {
            return arrivals;
        }
        for (Object item : schedules) {
            if (!(item instanceof Map<?, ?> schedule)) {
                continue;
            }
            Object stopId = schedule.get("stopId");
            Object planned = schedule.get("plannedArrival");
            if (!(stopId instanceof Number number) || planned == null) {
                continue;
            }
            try {
                arrivals.put(number.longValue(), LocalDateTime.parse(String.valueOf(planned)));
            } catch (RuntimeException ignored) {
                // Bỏ dòng lịch không đọc được — không chặn danh sách điểm trễ còn lại.
            }
        }
        return arrivals;
    }
}