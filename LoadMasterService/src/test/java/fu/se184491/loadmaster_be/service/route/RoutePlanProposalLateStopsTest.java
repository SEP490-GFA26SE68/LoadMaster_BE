package fu.se184491.loadmaster_be.service.route;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutePlanProposalLateStopsTest {

    @Test
    void buildsLateStopWithRoundedUpExtensionMinutes() {
        var proposal = Map.<String, Object>of(
                "stopSchedules", List.of(
                        Map.of("stopId", 122L, "stopSequence", 2, "plannedArrival", "2026-12-13T15:47:00"),
                        Map.of("stopId", 121L, "stopSequence", 3, "plannedArrival", "2026-12-13T16:10:00")
                )
        );
        var deadlines = Map.of(
                122L, LocalDateTime.of(2026, 12, 13, 15, 30),
                121L, LocalDateTime.of(2026, 12, 13, 16, 30)
        );
        var late = RoutePlanProposalLateStops.build(proposal, List.of(122L, 121L), deadlines);
        assertEquals(1, late.size());
        assertEquals(122L, late.get(0).getStopId());
        assertEquals(17, late.get(0).getExtensionMinutes());
    }

    @Test
    void returnsEmptyWhenProposalMissingSchedules() {
        assertTrue(RoutePlanProposalLateStops.build(Map.of(), List.of(1L), Map.of(1L, LocalDateTime.now())).isEmpty());
    }
}