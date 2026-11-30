package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Nơi giữ kho kiến thức do người duyệt ({@code assistant_knowledge} của V63). Khác {@link LearningStore}: đây là thao tác
 * của người dùng nên LỖI ĐƯỢC NÉM RA (không nuốt), và nơi gọi phải kiểm {@link #available()} trước để trả
 * {@code ASSISTANT_LEARNING_UNAVAILABLE} khi chưa có bảng. {@code audience} dùng chung kiểu {@link AssistantChannel}: mục
 * {@code PUBLIC} cho cả khách lẫn người đăng nhập, mục {@code APP} chỉ cho người đăng nhập.
 */
public interface KnowledgeStore {

    /** Một mục của kho. {@code createdBy} / {@code decidedBy} là mã người dùng, không bao giờ ra khỏi máy chủ. */
    record Entry(long id, KnowledgeStatus status, AssistantChannel audience, String title, String body,
                 String evalQuestion, String evalExpect, int sourceCount, Long createdBy, Instant createdAt,
                 Long decidedBy, Instant decidedAt, Instant updatedAt) {
    }

    /** Kết quả một lần chuyển trạng thái. */
    enum Result { DONE, NOT_FOUND, WRONG_STATE, FULL }

    /** {@code entry} có khi {@code result} là {@link Result#DONE} (mục sau khi chuyển). */
    record Decision(Result result, Entry entry) {
    }

    /** Cùng các bảng của V63 như {@link LearningStore#available()}. */
    boolean available();

    /** Tối đa {@code limit} mục ở trạng thái {@code status} ({@code null}: mọi trạng thái), mới sửa nhất trước. */
    List<Entry> list(KnowledgeStatus status, int limit);

    /** Mọi mục {@link KnowledgeStatus#APPROVED}, theo mã tăng dần: nguồn của khối kiến thức trong prompt. */
    List<Entry> approved();

    Optional<Entry> find(long id);

    /** Thêm một mục nháp (chữ đã làm sạch). */
    Entry create(AssistantChannel audience, String title, String body, String evalQuestion, String evalExpect,
                 Long createdBy, Instant now);

    /** Ghi đè chữ của mục và đưa nó về {@link KnowledgeStatus#DRAFT} (bỏ dấu duyệt); trống nếu không có mục. */
    Optional<Entry> edit(long id, AssistantChannel audience, String title, String body, String evalQuestion,
                         String evalExpect, Instant now);

    /**
     * Chuyển mục từ {@code from} sang {@code to}, ghi người và giờ quyết định, trong MỘT giao dịch: kiểm trạng thái hiện
     * tại, và khi {@code to} là {@link KnowledgeStatus#APPROVED} thì kiểm thêm số mục đã duyệt cùng audience còn dưới
     * {@code maxApprovedPerAudience}.
     */
    Decision decide(long id, KnowledgeStatus from, KnowledgeStatus to, long decidedBy, int maxApprovedPerAudience,
                    Instant now);
}
