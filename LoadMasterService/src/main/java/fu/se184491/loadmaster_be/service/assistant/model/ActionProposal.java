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
 * @param tripName    tên chuyến ({@code Trip.tripName}, thứ màn danh sách chuyến hiển thị) để người dùng nhận ra chuyến
 *                    trên thẻ; {@code null} khi chuyến chưa đặt tên (JSON vẫn giữ khoá). Chỉ nằm trên thẻ gửi ứng dụng,
 *                    không đi vào kết quả công cụ đưa cho mô hình
 * @param backToDraft chuyến đang Đã lập kế hoạch. Xác nhận một dòng (đúng {@code assignRequirementToTrip}) làm mất công
 *                    của lần lập kế hoạch: bỏ tuyến đã tối ưu (kèm giờ đến dự kiến của các điểm giao), đưa mọi phương án
 *                    xếp của chuyến thành lỗi thời và thôi là bản duyệt ({@code markStaleByTripId}), rồi đưa chuyến về
 *                    Nháp. Phương án phải tối ưu và duyệt lại. Chuyến Nháp thì phương án xếp cũng thành lỗi thời như vậy
 *                    (và tuyến, nếu có, cũng bị bỏ), chỉ không có bước về Nháp.
 * @param items       các dòng của thẻ, tối đa {@value #MAX_ITEMS}
 */
public record ActionProposal(String type, Long tripId, String tripCode, String tripName, boolean backToDraft,
                             List<Item> items) {

    /** Đưa các yêu cầu giao vào chuyến: mỗi dòng ứng với một lần {@code POST /api/trips/{tripId}/delivery-requirements/{requirementId}}. */
    public static final String ASSIGN_REQUIREMENTS = "ASSIGN_REQUIREMENTS";
    public static final int MAX_ITEMS = 5;

    public ActionProposal {
        items = items == null ? List.of() : List.copyOf(items);
    }

    /**
     * Một yêu cầu giao trong thẻ; {@code packages} là số kiện đã nhận, tức số kiện sẽ vào chuyến (không ít hơn số dự
     * kiến, nhưng có thể nhiều hơn). Tên khách, điểm đến và hạn có thể {@code null}; JSON vẫn giữ khoá với giá trị null.
     */
    public record Item(Long requirementId, String customerName, String destination, LocalDateTime deadline,
                       Integer packages) {
    }
}
