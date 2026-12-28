package fu.se184491.loadmaster_be.dto.response.trip;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Kết quả chốt thứ tự điểm giao.
 *
 * @param status                trạng thái chuyến sau lệnh, luôn là {@code PLANNED}
 * @param orderChanged          thứ tự vừa chốt khác thứ tự đang lưu
 * @param loadPlansMarkedStale  có ít nhất một phương án xếp hàng vừa thành lỗi thời; thứ tự không đổi thì luôn {@code false}
 * @param routeAvailable        tính được quãng đường và giờ đến cho đúng thứ tự vừa chốt
 * @param stops                 các điểm theo thứ tự vừa chốt
 * @param warnings              vì sao chưa có tuyến: {@code MISSING_STOP_COORDINATES}, {@code ROUTE_SERVICE_UNAVAILABLE}
 */
public record ConfirmStopOrderResponse(
        Long tripId,
        TripStatus status,
        boolean orderChanged,
        boolean loadPlansMarkedStale,
        boolean routeAvailable,
        List<Stop> stops,
        List<String> warnings
) {
    /** {@code plannedArrival} là giờ Việt Nam, {@code null} khi chưa có tuyến. */
    public record Stop(Long stopId, Integer stopSequence, LocalDateTime plannedArrival) {
    }
}
