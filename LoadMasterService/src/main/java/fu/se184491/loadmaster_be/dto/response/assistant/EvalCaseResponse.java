package fu.se184491.loadmaster_be.dto.response.assistant;

/**
 * Một ca kiểm rút từ mục kiến thức đã duyệt, để người phát triển chép vào bộ ca đánh giá của trợ lý. {@code question} là câu
 * hỏi kiểm, {@code expect} là điều câu trả lời phải có (có thể {@code null}), {@code audience} là {@code PUBLIC} hay {@code APP},
 * {@code title} là tiêu đề mục để biết ca này sinh ra từ đâu.
 */
public record EvalCaseResponse(String question, String expect, String audience, String title) {
}
