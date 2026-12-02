package fu.se184491.loadmaster_be.dto.request.assistant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Khách chấm một câu trả lời của trợ lý ở trang công khai: như {@link AssistantFeedbackRequest}, thêm {@code guestKey}
 * (mã ngẫu nhiên trình duyệt giữ trong phiên, như ở câu hỏi) để chứng minh hội thoại là của mình.
 */
public record AssistantPublicFeedbackRequest(
        @NotBlank(message = "INVALID_INPUT") @Size(max = 64, message = "INVALID_INPUT") String conversationId,
        @NotNull(message = "INVALID_INPUT")
        @Pattern(regexp = "^[A-Za-z0-9_-]{16,64}$", message = "INVALID_INPUT") String guestKey,
        @NotNull(message = "INVALID_INPUT")
        @Pattern(regexp = "^[0-9]{1,18}$", message = "INVALID_INPUT") String replyId,
        @NotNull(message = "INVALID_INPUT")
        @Pattern(regexp = "^(UP|DOWN)$", message = "INVALID_INPUT") String rating,
        @Pattern(regexp = "^(WRONG|MISSING|UNCLEAR|OTHER)$", message = "INVALID_INPUT") String reason,
        @Size(max = 300, message = "INVALID_INPUT") String note
) {
}
