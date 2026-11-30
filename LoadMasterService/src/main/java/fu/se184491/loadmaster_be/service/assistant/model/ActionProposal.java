package fu.se184491.loadmaster_be.service.assistant.model;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Thẻ đề xuất một thao tác mà trợ lý soạn sẵn ({@code proposal} trong câu trả lời). Trợ lý không ghi gì: ứng dụng vẽ thẻ,
 * người dùng kiểm rồi bấm Xác nhận, và chính ứng dụng gọi API thao tác bằng token của người dùng. Vì vậy thẻ mang mã số
 * ({@code tripId}, {@code requirementId}) đủ để gọi API; mã này chỉ nằm trong câu trả lời gửi ứng dụng của người hỏi,
 * không bao giờ trong kết quả công cụ đưa cho mô hình.
 *
 * @param id          mã thẻ do máy chủ cấp ({@link #newId()}): ứng dụng báo kết cục của thẻ về theo mã này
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
public record ActionProposal(String id, String type, Long tripId, String tripCode, String tripName,
                             boolean backToDraft, List<Item> items) {

    /** Đưa các yêu cầu giao vào chuyến: mỗi dòng ứng với một lần {@code POST /api/trips/{tripId}/delivery-requirements/{requirementId}}. */
    public static final String ASSIGN_REQUIREMENTS = "ASSIGN_REQUIREMENTS";
    public static final int MAX_ITEMS = 5;
    /** Dạng của {@link #id}: {@code k_} và 22 ký tự base64url (16 byte ngẫu nhiên). */
    public static final Pattern ID_FORMAT = Pattern.compile("^k_[A-Za-z0-9_-]{22}$");

    private static final SecureRandom RANDOM = new SecureRandom();

    public ActionProposal {
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** Mã thẻ mới, không đoán được: người khác không thể báo kết cục cho một thẻ mà họ chưa từng nhận. */
    public static String newId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return "k_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Một yêu cầu giao trong thẻ; {@code packages} là số kiện đã nhận, tức số kiện sẽ vào chuyến (không ít hơn số dự
     * kiến, nhưng có thể nhiều hơn). Tên khách, điểm đến và hạn có thể {@code null}; JSON vẫn giữ khoá với giá trị null.
     */
    public record Item(Long requirementId, String customerName, String destination, LocalDateTime deadline,
                       Integer packages) {
    }
}
