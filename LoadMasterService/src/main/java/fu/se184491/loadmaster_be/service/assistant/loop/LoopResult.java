package fu.se184491.loadmaster_be.service.assistant.loop;

import fu.se184491.loadmaster_be.service.assistant.model.TokenUsage;

/**
 * Kết quả vòng gọi mô hình. {@code text} có thể rỗng: mô hình dừng vì {@code max_tokens} trước khi viết chữ, hoặc kết thúc
 * bằng tin không có nội dung ({@code empty}); nơi gọi quyết định (đã có màn mở thì nói màn đó, không thì báo lỗi).
 * {@code stopReason} là lý do dừng của Anthropic viết thường ({@code end_turn}, {@code refusal}, {@code max_tokens}…) hoặc
 * {@code empty}, giá trị do vòng lặp tự đặt khi tin cuối không có nội dung sinh ra.
 */
public record LoopResult(String text, TokenUsage usage, String stopReason, String model) {
}
