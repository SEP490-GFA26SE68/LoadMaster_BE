package fu.se184491.loadmaster_be.dto.request.assistant;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Soạn hoặc sửa một mục kiến thức. Chữ là chữ tự do của người duyệt nên máy chủ làm sạch ({@code KnowledgeText}) rồi mới kiểm
 * độ dài thật ({@code title} ≤ 120, {@code body} ≤ 600, {@code evalQuestion} / {@code evalExpect} ≤ 500 ký tự sau khi làm
 * sạch); giới hạn ở đây chỉ chặn chuỗi khổng lồ trước khi làm sạch. {@code evalQuestion} / {@code evalExpect}: câu hỏi và
 * điều trả lời phải có, để chạy lại làm ca kiểm; có thể bỏ trống.
 *
 * <p>{@code updatedAt} chỉ dùng khi SỬA ({@code PUT}): chuỗi y nguyên của bản người sửa đã đọc; bản trong bảng đã đổi thì không
 * ghi. Soạn mới ({@code POST}) bỏ qua trường này. Thiếu hay sai dạng khi sửa là {@code INVALID_INPUT} (kiểm ở service).
 */
public record KnowledgeRequest(
        @NotNull(message = "INVALID_INPUT")
        @Pattern(regexp = "^(PUBLIC|APP)$", message = "INVALID_INPUT") String audience,
        @NotNull(message = "INVALID_INPUT") @Size(max = 10_000, message = "INVALID_INPUT") String title,
        @NotNull(message = "INVALID_INPUT") @Size(max = 10_000, message = "INVALID_INPUT") String body,
        @Size(max = 10_000, message = "INVALID_INPUT") String evalQuestion,
        @Size(max = 10_000, message = "INVALID_INPUT") String evalExpect,
        @Size(max = 100, message = "INVALID_INPUT") String updatedAt
) {
}
