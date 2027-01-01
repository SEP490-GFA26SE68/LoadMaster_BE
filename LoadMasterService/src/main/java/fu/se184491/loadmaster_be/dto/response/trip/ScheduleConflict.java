package fu.se184491.loadmaster_be.dto.response.trip;

import java.time.LocalDateTime;

/** Một chuyến Nháp / Đã lập kế hoạch khác đang gắn cùng xe và xuất phát cùng ngày (giờ Việt Nam). Chỉ để cảnh báo. */
public record ScheduleConflict(String tripCode, LocalDateTime departureTime) {
}
