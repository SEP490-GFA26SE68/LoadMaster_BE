package fu.se184491.loadmaster_be.dto.response.trip;

import lombok.Builder;

import java.util.List;

/**
 * Chi tiết chuyến.
 *
 * @param loadingCompleted kho đã xếp xong: phiên xếp mới nhất của chuyến đã hoàn tất. Chỉ có nghĩa từ trạng thái LOADING trở
 *                         đi; DRAFT, PLANNED, CANCELLED luôn là false. Chuyến quay về lập kế hoạch rồi xếp lại thì phiên cũ
 *                         không được tính.
 */
@Builder
public record TripDetailResponse(
        TripResponse trip,
        List<TripStopResponse> stops,
        boolean loadingCompleted
) {
}