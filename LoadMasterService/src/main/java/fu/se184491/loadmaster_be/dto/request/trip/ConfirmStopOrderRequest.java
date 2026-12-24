package fu.se184491.loadmaster_be.dto.request.trip;

import java.util.List;

/**
 * Thứ tự điểm giao mà điều phối viên chốt: mã số của mọi điểm giao thuộc chuyến, mỗi điểm đúng một lần, theo thứ tự giao.
 * Thiếu, trùng, lạ hay rỗng đều là {@code STOP_ORDER_INVALID} nên không gắn ràng buộc kiểm dữ liệu ở đây.
 */
public record ConfirmStopOrderRequest(List<Long> stopIds) {
}
