package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Dữ liệu dùng chung của các test thẻ: lượt của điều phối viên, chuyến, điểm giao và đọc JSON của thẻ. */
final class CardTestSupport {

    static final long COMPANY = 3L;
    static final long TRIP_ID = 77L;
    static final String TRIP_CODE = "TRIP-2026-0914";
    static final LocalDateTime DEPARTURE = LocalDateTime.of(2026, 11, 28, 7, 30);
    /** Như ObjectMapper của ứng dụng: không đặt gì về trường {@code null}. */
    static final JsonMapper JSON = JsonMapper.builder().build();

    private CardTestSupport() {
    }

    /** Lượt của điều phối viên trên ứng dụng khai {@code proposal_v2}, đang xem chuyến {@link #TRIP_CODE}. */
    static AssistantTurn turn() {
        return new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withCards(), "vi", null, false, null, List.of(), null,
                TRIP_CODE, null);
    }

    static Trip trip(TripStatus status) {
        return Trip.builder().id(TRIP_ID).tripCode(TRIP_CODE).tripName("Chuyến sáng thứ Bảy").status(status)
                .departureTime(DEPARTURE).vehicle(Vehicle.builder().name("Hino 500").licensePlate("51C-123.45").build())
                .build();
    }

    static DeliveryStop stop(long id, int sequence, boolean withCoordinates) {
        return DeliveryStop.builder().id(id).stopSequence(sequence)
                .latitude(withCoordinates ? new BigDecimal("10.7769") : null)
                .longitude(withCoordinates ? new BigDecimal("106.7009") : null).build();
    }

    static List<DeliveryStop> stops(int count) {
        List<DeliveryStop> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            out.add(stop(900L + i, i, true));
        }
        return out;
    }

    static String json(ActionProposal proposal) {
        return JSON.writeValueAsString(proposal);
    }

    static JsonNode node(ActionProposal proposal) {
        return JSON.readTree(json(proposal));
    }

    /** JSON của thẻ với mã thẻ ngẫu nhiên đổi thành {@code k_X}: so được với chữ cố định. */
    static String stableJson(ActionProposal proposal) {
        return json(proposal).replaceAll("\"id\":\"k_[A-Za-z0-9_-]{22}\"", "\"id\":\"k_X\"");
    }
}
