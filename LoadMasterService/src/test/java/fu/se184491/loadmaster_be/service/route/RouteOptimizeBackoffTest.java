package fu.se184491.loadmaster_be.service.route;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RouteOptimizeBackoffTest {

    @Test
    void backoffStepsThenCapsAtFifteenMinutes() {
        assertEquals(15, RouteOptimizeBackoff.delaySeconds(1));
        assertEquals(45, RouteOptimizeBackoff.delaySeconds(2));
        assertEquals(120, RouteOptimizeBackoff.delaySeconds(3));
        assertEquals(900, RouteOptimizeBackoff.delaySeconds(4));
        assertEquals(900, RouteOptimizeBackoff.delaySeconds(10));
    }

    @Test
    void exhaustedAfterMaxAttemptsOrDeadline() {
        LocalDateTime created = LocalDateTime.of(2026, 12, 7, 8, 0);
        assertFalse(RouteOptimizeBackoff.exhausted(1, created, created.plusMinutes(1)));
        assertTrue(RouteOptimizeBackoff.exhausted(10, created, created.plusMinutes(1)));
        assertTrue(RouteOptimizeBackoff.exhausted(1, created, created.plusMinutes(15)));
    }
}
