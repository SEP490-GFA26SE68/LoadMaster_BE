package fu.se184491.loadmaster_be.dto.response.route;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Điểm giao dự kiến đến sau hạn trên một phương án tuyến (từ proposal lúc tối ưu). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RoutePlanLateStopResponse {

    private Long stopId;

    private LocalDateTime plannedArrival;

    private LocalDateTime deadline;

    /** Số phút cần gia hạn hạn giao để giờ đến dự kiến không trễ (làm tròn lên). */
    private Integer extensionMinutes;
}