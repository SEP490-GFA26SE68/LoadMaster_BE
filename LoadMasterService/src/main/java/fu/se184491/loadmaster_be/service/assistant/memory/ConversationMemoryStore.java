package fu.se184491.loadmaster_be.service.assistant.memory;

import java.time.Duration;
import java.util.Optional;

/**
 * Nơi giữ bền trí nhớ của hội thoại (JSON của {@link CardState}), theo mã số hội thoại. Hàm có thể ném
 * {@link RuntimeException} khi nơi lưu lỗi hay quá chậm: {@link ConversationMemory} bắt và chuyển sang bộ nhớ trong tiến trình.
 */
public interface ConversationMemoryStore {

    /** JSON đã lưu của hội thoại, hoặc trống khi chưa có hay đã hết hạn. */
    Optional<String> get(long conversationId);

    /** Ghi (thay) JSON của hội thoại; tự hết sau {@code ttl}. */
    void put(long conversationId, String json, Duration ttl);

    /** Giải phóng tài nguyên nền (luồng, kết nối) khi ứng dụng tắt; mặc định không có gì để giải phóng. Không ném lỗi. */
    default void close() {
    }
}
