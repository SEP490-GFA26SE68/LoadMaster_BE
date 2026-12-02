package fu.se184491.loadmaster_be.dto.request.assistant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Kết cục của một thẻ đề xuất do ứng dụng báo về sau khi người dùng bấm Xác nhận hay bỏ qua. Chỉ nhận enum, số và mã dạng
 * {@code ^[A-Z0-9_]{1,64}$}: máy chủ tự dựng chữ đưa vào ngữ cảnh của mô hình từ các giá trị này, không chép chữ nào từ
 * trình duyệt. {@code status} không bao giờ là {@code OPEN}. {@code failures[].itemIndex} là vị trí dòng trên thẻ (từ 0);
 * chỉ số ngoài thẻ bị bỏ qua, còn {@code okCount} lớn hơn số dòng của thẻ là {@code INVALID_INPUT}.
 */
public record CardOutcomeRequest(
        @NotNull(message = "INVALID_INPUT")
        @Pattern(regexp = "^(DONE|PARTIAL|FAILED|DISMISSED)$", message = "INVALID_INPUT") String status,
        @NotNull(message = "INVALID_INPUT")
        @Min(value = 0, message = "INVALID_INPUT") @Max(value = 50, message = "INVALID_INPUT") Integer okCount,
        @Valid @Size(max = 10, message = "INVALID_INPUT") List<@NotNull(message = "INVALID_INPUT") Failure> failures
) {

    public record Failure(
            @NotNull(message = "INVALID_INPUT")
            @Min(value = 0, message = "INVALID_INPUT") @Max(value = 9, message = "INVALID_INPUT") Integer itemIndex,
            @NotNull(message = "INVALID_INPUT")
            @Pattern(regexp = "^[A-Z0-9_]{1,64}$", message = "INVALID_INPUT") String code) {
    }
}
