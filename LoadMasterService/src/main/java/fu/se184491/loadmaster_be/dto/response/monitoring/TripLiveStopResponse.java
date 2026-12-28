package fu.se184491.loadmaster_be.dto.response.monitoring;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class TripLiveStopResponse {

    private String stopId;
    private Integer number;
    /** ISO-8601 estimated arrival; vắng khi điểm chưa có toạ độ */
    private String eta;
    /** ISO-8601: giờ đến kế hoạch của tuyến; chuyến không có tuyến thì hạn giao của khách; vắng khi không có cả hai */
    private String deadline;
    /** Vắng khi điểm không có hạn, hoặc chưa có toạ độ mà hạn chưa qua */
    private String deadlineStatus;
    private Boolean arrived;
}
