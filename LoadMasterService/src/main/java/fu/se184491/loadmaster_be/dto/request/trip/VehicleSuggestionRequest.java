package fu.se184491.loadmaster_be.dto.request.trip;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Gợi ý xe trước khi có chuyến (Review 3 giai đoạn 5): kho xuất phát và các yêu cầu giao còn chờ, theo thứ tự giao.
 * Thiếu kho, danh sách rỗng hay trùng → 400 {@code INVALID_INPUT} (service kiểm, không qua bean validation để giữ đúng mã).
 * {@code departureTime} (giờ Việt Nam) tuỳ chọn: có thì xe trùng lịch được cảnh báo và xếp sau, không gửi thì bỏ qua lịch.
 */
public record VehicleSuggestionRequest(Long originWarehouseId, List<Long> requirementIds,
                                       LocalDateTime departureTime) {
}
