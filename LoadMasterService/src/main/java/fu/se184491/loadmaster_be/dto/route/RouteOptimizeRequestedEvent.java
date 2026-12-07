package fu.se184491.loadmaster_be.dto.route;

/** Payload Kafka `route.optimize.requested`. Nhỏ: không nhét ma trận khoảng cách. */
public record RouteOptimizeRequestedEvent(
        String jobUuid,
        Long tripId,
        Long companyId,
        String requestedAt
) {
}
