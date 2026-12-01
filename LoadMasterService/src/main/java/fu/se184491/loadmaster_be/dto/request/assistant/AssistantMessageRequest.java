package fu.se184491.loadmaster_be.dto.request.assistant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Câu hỏi trong ứng dụng. {@code page} và {@code viewer} do trình duyệt gửi: chỉ là gợi ý, trường sai dạng bị bỏ khi dựng
 * ngữ cảnh, và tiêu đề trang không bao giờ được đưa cho mô hình. Vai trò, công ty, gói lấy từ máy chủ, không từ đây.
 *
 * <p>{@code supports} (tuỳ chọn): việc ứng dụng khách làm được: {@code "open_page"} (mở màn khi nhận {@code navigate})
 * và {@code "proposal"} (vẽ thẻ đề xuất thao tác để người dùng xác nhận); {@code "proposal_v2"} (vẽ được thẻ điều phối:
 * tuyến, tối ưu 3D, duyệt phương án, duyệt tài xế; kéo theo {@code "proposal"}). Vắng, {@code null} hay rỗng là không làm
 * được gì thêm; giá trị lạ bị bỏ qua.
 */
public record AssistantMessageRequest(
        @Size(max = 64, message = "INVALID_INPUT") String conversationId,
        @NotBlank(message = "INVALID_INPUT") @Size(max = 20_000, message = "ASSISTANT_MESSAGE_TOO_LONG") String message,
        @Size(max = 16, message = "INVALID_INPUT") String locale,
        Page page,
        Viewer viewer,
        @Size(max = 10, message = "INVALID_INPUT") List<@Size(max = 32, message = "INVALID_INPUT") String> supports
) {

    public record Page(String path, String title) {
    }

    public record Viewer(String tripCode, Long loadPlanId, String selectedPackageCode) {
    }
}
