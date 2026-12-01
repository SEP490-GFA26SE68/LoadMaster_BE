package fu.se184491.loadmaster_be.dto.request.assistant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Người dùng chấm một câu trả lời của trợ lý trong ứng dụng. {@code conversationId} là mã hội thoại như ở câu hỏi, {@code replyId}
 * là {@code replyId} của câu trả lời (chuỗi số). {@code reason} chỉ có nghĩa khi {@code rating} là {@code DOWN}. Chỉ nhận
 * enum và số: {@code note} là chữ tự do của người dùng, chỉ để người duyệt đọc, không bao giờ đi vào ngữ cảnh của mô hình.
 */
public record AssistantFeedbackRequest(
        @NotBlank(message = "INVALID_INPUT") @Size(max = 64, message = "INVALID_INPUT") String conversationId,
        @NotNull(message = "INVALID_INPUT")
        @Pattern(regexp = "^[0-9]{1,18}$", message = "INVALID_INPUT") String replyId,
        @NotNull(message = "INVALID_INPUT")
        @Pattern(regexp = "^(UP|DOWN)$", message = "INVALID_INPUT") String rating,
        @Pattern(regexp = "^(WRONG|MISSING|UNCLEAR|OTHER)$", message = "INVALID_INPUT") String reason,
        @Size(max = 300, message = "INVALID_INPUT") String note
) {
}
