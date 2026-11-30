package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;

import java.time.Instant;
import java.util.List;

/**
 * Nơi giữ tín hiệu để trợ lý học: đánh giá câu trả lời, lượt hỏng và kết cục của thẻ đề xuất (bảng của V63). Ghi là
 * "cố gắng": không hàm ghi nào ném lỗi ra ngoài, và khi chưa có bảng ({@link #available()} là {@code false}) thì ghi
 * không làm gì. Một lượt hỏi không bao giờ hỏng vì chỗ này.
 *
 * <p>Mọi hàm ghi mở giao dịch bằng {@code PROPAGATION_REQUIRED}, không phải {@code REQUIRES_NEW}: gọi ngoài giao dịch thì
 * đó là một giao dịch ngắn riêng (có hạn 3 giây cho thời gian chạy, không tính lúc chờ kết nối từ pool; dùng lại kết nối
 * của EntityManager mà request đang giữ); gọi GIỮA một
 * giao dịch đang mở thì nó nhập vào giao dịch đó, và một lần ghi lỗi (bị nuốt ở đây) sẽ đánh dấu cả giao dịch ngoài là chỉ
 * còn huỷ được. Vì vậy chỉ gọi sau khi giao dịch chính của lượt hỏi (hay của lệnh gọi API) đã xong, không bao giờ trong nó.
 */
public interface LearningStore {

    /** Đánh giá của người dùng cho một câu trả lời. */
    enum Rating { UP, DOWN }

    /** Lý do khi chấm {@link Rating#DOWN}. */
    enum Reason { WRONG, MISSING, UNCLEAR, OTHER }

    /** Hạng mục của một câu yếu. */
    enum WeakKind { DOWN, FAILURE, HANDOFF }

    /**
     * Một lượt hỏi hỏng. {@code conversationId} trống khi hội thoại chưa tồn tại (lượt đầu bị hỏng thì không lưu gì);
     * {@code userId}, {@code companyId} trống với khách. {@code errorCode}: tên {@code ErrorCode}, hoặc {@code UNEXPECTED}.
     */
    record TurnFailure(Long conversationId, Long userId, Long companyId, AssistantChannel channel, String question,
                       String errorCode, long durationMs, long tokens, Instant at) {
    }

    /**
     * Số đếm từ mốc {@code since}. {@code cardsConfirmed}: thẻ người dùng đã bấm Xác nhận (kể cả khi thao tác sau đó
     * lỗi); {@code cardsDismissed}: thẻ bị bỏ qua.
     */
    record Signals(int up, int down, int failures, int cardsConfirmed, int cardsDismissed) {
        public static final Signals NONE = new Signals(0, 0, 0, 0, 0);
    }

    /**
     * Số lượt hỏi từ mốc {@code since}. {@code turns}: số tin trợ lý đã lưu (cả hai kênh) cộng số lượt hỏng, tức mọi lượt
     * người dùng đã gửi mà trợ lý đã trả lời hoặc đã hỏng; {@code handoffs}: số tin trợ lý có lời mời chuyển nhân viên.
     */
    record Activity(int turns, int handoffs) {
        public static final Activity NONE = new Activity(0, 0);
    }

    /**
     * Một câu yếu, chữ gốc (chưa che thông tin riêng: nơi dùng phải che). {@code DOWN}: người dùng chấm không tốt;
     * {@code question} là câu người dùng hỏi ngay trước câu trả lời đó (có thể trống), {@code reply} là câu trả lời,
     * {@code reason} là lý do người dùng chọn. {@code FAILURE}: lượt hỏng; {@code reply} trống, {@code reason} là mã lỗi.
     * {@code HANDOFF}: tin trợ lý mời chuyển nhân viên (và chưa bị chấm không tốt); {@code reply} là tin đó, {@code reason}
     * trống.
     */
    record WeakQuestion(WeakKind kind, String question, String reply, String reason, Instant at,
                        AssistantChannel channel) {
    }

    /**
     * Các bảng của V63 đã có chưa. {@code true} thì nhớ mãi. {@code false} thì kiểm lại: nhiều nhất mỗi 10 phút khi bảng
     * thiếu thật, sau chừng 30 giây khi lần kiểm hỏng vì DB không với tới hay pool hết kết nối; mỗi loại chỉ một dòng
     * WARN. Chỉ một luồng chạy lần kiểm; luồng khác gặp lúc đó trả ngay câu trả lời đã biết gần nhất ({@code false} khi
     * chưa biết), không xếp hàng chờ. Gọi ngoài giao dịch: lần kiểm chạy trong giao dịch riêng, nên gọi giữa một giao dịch
     * đang mở thì nó mượn thêm một kết nối từ pool.
     */
    boolean available();

    void failure(TurnFailure failure);

    /** Thẻ vừa gửi cho người dùng ({@code messageId}: tin trợ lý mang thẻ), trạng thái ban đầu {@code OPEN}. */
    void card(String cardId, long messageId, String type, String tripCode, int itemCount, Instant at);

    /**
     * Kết cục của thẻ do ứng dụng báo về. Chỉ đổi thẻ còn {@code OPEN}: thẻ đã có kết cục thì giữ kết cục đầu.
     * {@code failCodes}: mã lỗi ứng dụng báo, trống nếu không có.
     */
    void cardDecided(String cardId, String status, int okCount, List<String> failCodes, Instant at);

    /**
     * Đánh giá của người dùng cho tin trợ lý {@code messageId}; đã có thì ghi đè. {@link Rating#UP} bỏ {@code reason};
     * {@code note} (≤ 300 ký tự, trống thì bỏ) giữ cho cả hai. Trả {@code true} chỉ khi dòng đánh giá đã được ghi (commit
     * xong); {@code false} khi chưa có bảng hoặc ghi không thành (vẫn không ném lỗi), để nơi gọi không báo thành công giả.
     */
    boolean feedback(long messageId, Rating rating, Reason reason, String note, Instant at);

    /** Số đếm các tín hiệu từ mốc {@code since}; chưa có bảng thì toàn số 0. */
    Signals signals(Instant since);

    /** Tối đa {@code limit} câu yếu ({@code DOWN} và {@code FAILURE}) từ mốc {@code since}, mới nhất trước; chưa có bảng thì rỗng. */
    List<WeakQuestion> weakQuestions(Instant since, int limit);

    /** Số lượt hỏi và lời mời chuyển nhân viên từ mốc {@code since}; chưa có bảng thì toàn số 0. */
    Activity activity(Instant since);

    /**
     * Tối đa {@code limit} tin trợ lý mời chuyển nhân viên từ mốc {@code since} ({@link WeakKind#HANDOFF}), mới nhất trước.
     * Tin đã bị chấm {@code DOWN} không có ở đây: nó đã nằm trong {@link #weakQuestions} (một tin chỉ liệt kê một lần, kiểu
     * {@code DOWN} thắng). Chưa có bảng thì rỗng.
     */
    List<WeakQuestion> handoffQuestions(Instant since, int limit);
}
