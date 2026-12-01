package fu.se184491.loadmaster_be.dto.response.assistant;

import java.time.Instant;
import java.util.List;

/**
 * Tín hiệu học của trợ lý trong {@code days} ngày gần nhất, cho người duyệt. {@code turns}: số tin trợ lý đã trả lời cộng số
 * lượt hỏng (cả hai kênh); {@code handoffs}: số lần trợ lý mời chuyển nhân viên; {@code cardsConfirmed}: thẻ người dùng đã
 * bấm Xác nhận; {@code weak}: tối đa 50 câu yếu gần nhất. Không có tên, công ty, mã người dùng hay mã hội thoại; email và số
 * điện thoại trong chữ đã được che.
 */
public record LearningSignalsResponse(
        int days,
        int turns,
        int up,
        int down,
        int failures,
        int handoffs,
        int cardsConfirmed,
        int cardsDismissed,
        List<Weak> weak) {

    /**
     * {@code kind}: {@code DOWN} (người dùng chấm không tốt; {@code reason} là lý do họ chọn), {@code FAILURE} (lượt hỏng; không
     * có {@code reply} và {@code reason}) hay {@code HANDOFF} (trợ lý mời chuyển nhân viên; không có {@code reason}).
     * {@code question} là câu người dùng hỏi, rỗng nếu không còn biết; mỗi chữ tối đa 500 ký tự.
     */
    public record Weak(String question, String reply, String kind, String reason, Instant at, String channel) {
    }
}
