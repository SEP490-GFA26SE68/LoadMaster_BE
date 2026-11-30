package fu.se184491.loadmaster_be.dto.request.assistant;

import jakarta.validation.constraints.Size;

/**
 * Câu hỏi thử với một mục kiến thức. Độ dài thật (tối đa 500 ký tự) do service kiểm; giới hạn ở đây chỉ chặn chuỗi khổng lồ.
 * Thiếu hay trống là {@code INVALID_INPUT}.
 */
public record KnowledgeTryRequest(@Size(max = 10_000, message = "INVALID_INPUT") String question) {
}
