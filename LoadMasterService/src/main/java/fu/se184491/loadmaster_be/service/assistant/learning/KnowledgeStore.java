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
 *
 * <p>Phiên bản của một mục là {@code updatedAt}, chính xác đến micro giây (đủ để ghi rồi đọc lại đúng từng chữ số trên
 * PostgreSQL): mọi thao tác ghi đưa nó về một giá trị LỚN HƠN hẳn giá trị trước, kể cả hai lần ghi trong cùng một micro giây.
 * Duyệt và sửa phải mang đúng phiên bản người dùng đã đọc; so sánh nằm ngay trong câu {@code UPDATE} có điều kiện (cùng giao
 * dịch với lần đọc để kiểm chữ và giới hạn) nên một lần sửa chen vào giữa không bao giờ bị ghi đè.
 */
public interface KnowledgeStore {

    /** Một mục của kho. {@code createdBy} / {@code decidedBy} là mã người dùng, không bao giờ ra khỏi máy chủ. */
    record Entry(long id, KnowledgeStatus status, AssistantChannel audience, String title, String body,
                 String evalQuestion, String evalExpect, int sourceCount, Long createdBy, Instant createdAt,
                 Long decidedBy, Instant decidedAt, Instant updatedAt) {
    }

    /** Giới hạn của khối kiến thức đã duyệt cho MỘT audience: số mục và tổng độ dài các dòng đã dựng. */
    record Limits(int maxEntries, int maxChars) {
    }

    /**
     * Kết quả một lần ghi. {@code WRONG_STATE}: mục không ở trạng thái cho phép, hoặc phiên bản người dùng mang theo không
     * còn là phiên bản trong bảng (đã có người đổi). {@code FULL}: duyệt thêm sẽ vượt {@link Limits}. {@code PLACEHOLDER}:
     * nội dung còn chữ "CẦN NGƯỜI VIẾT" nên chưa duyệt được.
     */
    enum Result { DONE, NOT_FOUND, WRONG_STATE, FULL, PLACEHOLDER }

    /** {@code entry} có khi {@code result} là {@link Result#DONE} (mục sau khi ghi). */
    record Decision(Result result, Entry entry) {
    }

    /** Cùng các bảng của V63 như {@link LearningStore#available()}. */
    boolean available();

    /** Tối đa {@code limit} mục ở trạng thái {@code status} ({@code null}: mọi trạng thái), mới sửa nhất trước. */
    List<Entry> list(KnowledgeStatus status, int limit);

    /** Mọi mục {@link KnowledgeStatus#APPROVED}, theo mã tăng dần: nguồn của khối kiến thức trong prompt. */
    List<Entry> approved();

    Optional<Entry> find(long id);

    /** Tiêu đề của một mục chưa bị ngừng dùng, đủ để biết một tiêu đề đã có hay chưa. */
    record Title(AssistantChannel audience, String title) {
    }

    /** Thêm một mục nháp tay (chữ đã làm sạch), chưa có câu yếu nào làm nguồn: {@code sourceCount} là 0. */
    default Entry create(AssistantChannel audience, String title, String body, String evalQuestion, String evalExpect,
                         Long createdBy, Instant now) {
        return create(audience, title, body, evalQuestion, evalExpect, 0, createdBy, now);
    }

    /** Thêm một mục nháp (chữ đã làm sạch); {@code sourceCount}: số câu yếu làm nguồn khi Lumo soạn, 0 khi người soạn tay. */
    Entry create(AssistantChannel audience, String title, String body, String evalQuestion, String evalExpect,
                 int sourceCount, Long createdBy, Instant now);

    /** Tiêu đề của mọi mục không ở trạng thái {@link KnowledgeStatus#RETIRED} (nháp, đã duyệt, bị từ chối), mọi audience. */
    List<Title> titlesInUse();

    /**
     * Ghi đè chữ của mục có phiên bản {@code version} và đưa nó về {@link KnowledgeStatus#DRAFT} (bỏ dấu duyệt). Phiên bản
     * đã đổi là {@link Result#WRONG_STATE}.
     */
    Decision edit(long id, Instant version, AssistantChannel audience, String title, String body, String evalQuestion,
                  String evalExpect, Instant now);

    /**
     * Duyệt mục {@link KnowledgeStatus#DRAFT} có phiên bản {@code version}. Trong MỘT giao dịch: đọc mục, kiểm chữ chưa còn
     * "CẦN NGƯỜI VIẾT", kiểm {@code limits} theo audience của chính hàng vừa đọc, rồi {@code UPDATE} có điều kiện (trạng
     * thái, phiên bản, audience).
     */
    Decision approve(long id, Instant version, long decidedBy, Limits limits, Instant now);

    /** Chuyển mục từ {@code from} sang {@code to} (từ chối hay ngừng dùng), ghi người và giờ quyết định. */
    Decision decide(long id, KnowledgeStatus from, KnowledgeStatus to, long decidedBy, Instant now);
}
