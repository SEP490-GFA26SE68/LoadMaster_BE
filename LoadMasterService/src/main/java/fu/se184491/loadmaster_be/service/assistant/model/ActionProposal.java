package fu.se184491.loadmaster_be.service.assistant.model;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Thẻ đề xuất một thao tác mà trợ lý soạn sẵn ({@code proposal} trong câu trả lời). Trợ lý không ghi gì: ứng dụng vẽ thẻ,
 * người dùng kiểm rồi bấm Xác nhận, và chính ứng dụng gọi API thao tác bằng token của người dùng. Vì vậy thẻ mang mã số
 * ({@code tripId}, {@code requirementId}) đủ để gọi API; mã này chỉ nằm trong câu trả lời gửi ứng dụng của người hỏi,
 * không bao giờ trong kết quả công cụ đưa cho mô hình.
 *
 * @param type        loại thao tác; hiện chỉ {@link #ASSIGN_REQUIREMENTS}
 * @param backToDraft chuyến đang Đã lập kế hoạch và việc thêm điểm giao sẽ đưa nó về Nháp (bỏ tuyến đã tối ưu)
 * @param items       các dòng của thẻ, tối đa {@value #MAX_ITEMS}
 */
public record ActionProposal(String type, Long tripId, String tripCode, boolean backToDraft, List<Item> items) {

    /** Đưa các yêu cầu giao vào chuyến: mỗi dòng ứng với một lần {@code POST /api/trips/{tripId}/delivery-requirements/{requirementId}}. */
    public static final String ASSIGN_REQUIREMENTS = "ASSIGN_REQUIREMENTS";
    public static final int MAX_ITEMS = 5;

    public ActionProposal {
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** Một yêu cầu giao trong thẻ; {@code packages} là số kiện dự kiến (đã nhận đủ). */
    public record Item(Long requirementId, String customerName, String destination, LocalDateTime deadline,
                       Integer packages) {
    }
}
