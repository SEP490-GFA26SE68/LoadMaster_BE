package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.dto.request.assistant.KnowledgeRequest;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeItemResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.LearningSignalsResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Decision;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Activity;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Signals;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.WeakKind;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.WeakQuestion;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Màn học của trợ lý cho người duyệt (SYSTEM_SUPPORTER, SYSTEM_ADMIN): tín hiệu từ người dùng và kho kiến thức có người duyệt.
 * Chỉ mục {@code APPROVED} đi vào prompt (xem {@link ApprovedKnowledge}); duyệt, ngừng dùng và sửa gọi
 * {@link ApprovedKnowledge#invalidate()} sau khi ghi xong nên có hiệu lực ngay trên máy chủ này. Chưa có bảng V63 thì mọi
 * thao tác trả {@code ASSISTANT_LEARNING_UNAVAILABLE}.
 *
 * <p>Duyệt tối đa {@value ApprovedKnowledge#MAX_PER_AUDIENCE} mục cho mỗi audience: kiểm và ghi trong cùng một giao dịch, và
 * các lần duyệt trên MỘT máy chủ chạy nối đuôi nhau (khoá trong tiến trình) nên không vượt giới hạn. Nhiều máy chủ cùng duyệt
 * đúng lúc (hai người duyệt hai mục khác nhau trong cùng một chớp) có thể vượt một mục: không có khoá chung giữa các máy mà
 * không phụ thuộc loại DB, và khối trong prompt vẫn tự cắt ở {@value ApprovedKnowledge#MAX_PER_AUDIENCE} mục.
 */
@Service
public class KnowledgeService {

    /** Chữ mô hình soạn nháp để trống chỗ cần người điền; mục còn chữ này ở đầu nội dung thì chưa duyệt được. */
    static final String PLACEHOLDER = "CẦN NGƯỜI VIẾT";
    static final int TITLE_CHARS = 120;
    static final int BODY_CHARS = 600;
    static final int EVAL_CHARS = 500;
    static final int MIN_DAYS = 1;
    static final int MAX_DAYS = 90;
    static final int LIST_LIMIT = 200;
    static final int WEAK_LIMIT = 50;
    static final int WEAK_TEXT_CHARS = 500;
    private static final Set<String> REASONS = Set.of("WRONG", "MISSING", "UNCLEAR", "OTHER");

    private final LearningStore learning;
    private final KnowledgeStore store;
    private final ApprovedKnowledge approvedKnowledge;
    private final Clock clock;
    /** Nối đuôi các lần duyệt trên máy chủ này để kiểm giới hạn rồi ghi không bị chen ngang. */
    private final Object approveLock = new Object();

    @Autowired
    public KnowledgeService(LearningStore learning, KnowledgeStore store, ApprovedKnowledge approvedKnowledge) {
        this(learning, store, approvedKnowledge, Clock.systemUTC());
    }

    KnowledgeService(LearningStore learning, KnowledgeStore store, ApprovedKnowledge approvedKnowledge, Clock clock) {
        this.learning = learning;
        this.store = store;
        this.approvedKnowledge = approvedKnowledge;
        this.clock = clock;
    }

    // ---- Tín hiệu ----

    public LearningSignalsResponse signals(int days) {
        if (days < MIN_DAYS || days > MAX_DAYS) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        requireAvailable();
        Instant since = clock.instant().minus(Duration.ofDays(days));
        Signals counts = learning.signals(since);
        Activity activity = learning.activity(since);
        List<WeakQuestion> found = new ArrayList<>(learning.weakQuestions(since, WEAK_LIMIT));
        found.addAll(learning.handoffQuestions(since, WEAK_LIMIT));
        List<LearningSignalsResponse.Weak> weak = found.stream()
                .sorted(Comparator.comparing(WeakQuestion::at).reversed())
                .limit(WEAK_LIMIT).map(KnowledgeService::weak).toList();
        return new LearningSignalsResponse(days, activity.turns(), counts.up(), counts.down(), counts.failures(),
                activity.handoffs(), counts.cardsConfirmed(), counts.cardsDismissed(), weak);
    }

    /**
     * Chữ che email / số điện thoại rồi cắt 500 ký tự. Chỉ lý do người dùng chọn khi chấm {@code DOWN} mới ra ngoài; mã lỗi
     * của lượt hỏng là chuyện nội bộ.
     */
    private static LearningSignalsResponse.Weak weak(WeakQuestion question) {
        String reason = question.kind() == WeakKind.DOWN && question.reason() != null
                && REASONS.contains(question.reason()) ? question.reason() : null;
        String asked = KnowledgeText.maskAndCut(question.question(), WEAK_TEXT_CHARS);
        return new LearningSignalsResponse.Weak(asked == null ? "" : asked,
                KnowledgeText.maskAndCut(question.reply(), WEAK_TEXT_CHARS), question.kind().name(), reason, question.at(),
                question.channel().name());
    }

    // ---- Kho kiến thức ----

    /** Tối đa {@value #LIST_LIMIT} mục, mới sửa nhất trước; {@code status} {@code null}: mọi trạng thái. */
    public List<KnowledgeItemResponse> list(KnowledgeStatus status) {
        requireAvailable();
        return store.list(status, LIST_LIMIT).stream().map(KnowledgeService::item).toList();
    }

    /** Thêm một mục nháp do người dùng {@code userId} soạn. */
    public KnowledgeItemResponse create(KnowledgeRequest request, long userId) {
        requireAvailable();
        Text text = Text.of(request);
        return item(store.create(text.audience(), text.title(), text.body(), text.evalQuestion(), text.evalExpect(), userId,
                clock.instant()));
    }

    /** Sửa chữ của mục; mục ở trạng thái nào cũng về nháp (mục đang duyệt thì ra khỏi prompt ngay). */
    public KnowledgeItemResponse update(long id, KnowledgeRequest request) {
        requireAvailable();
        Text text = Text.of(request);
        Entry edited = store.edit(id, text.audience(), text.title(), text.body(), text.evalQuestion(), text.evalExpect(),
                clock.instant()).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        approvedKnowledge.invalidate();
        return item(edited);
    }

    public KnowledgeItemResponse approve(long id, long userId) {
        requireAvailable();
        Entry current = store.find(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        if (current.status() != KnowledgeStatus.DRAFT) {
            throw new AppException(ErrorCode.ASSISTANT_KNOWLEDGE_STATE);
        }
        if (current.body().startsWith(PLACEHOLDER)) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        Decision decision;
        synchronized (approveLock) {
            decision = store.decide(id, KnowledgeStatus.DRAFT, KnowledgeStatus.APPROVED, userId,
                    ApprovedKnowledge.MAX_PER_AUDIENCE, clock.instant());
        }
        return decided(decision);
    }

    public KnowledgeItemResponse reject(long id, long userId) {
        requireAvailable();
        return decided(store.decide(id, KnowledgeStatus.DRAFT, KnowledgeStatus.REJECTED, userId, Integer.MAX_VALUE,
                clock.instant()));
    }

    public KnowledgeItemResponse retire(long id, long userId) {
        requireAvailable();
        return decided(store.decide(id, KnowledgeStatus.APPROVED, KnowledgeStatus.RETIRED, userId, Integer.MAX_VALUE,
                clock.instant()));
    }

    /** Kết quả chuyển trạng thái thành mục trả về hoặc lỗi; mục vừa vào hay ra khỏi trạng thái duyệt thì prompt đổi ngay. */
    private KnowledgeItemResponse decided(Decision decision) {
        return switch (decision.result()) {
            case NOT_FOUND -> throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
            case WRONG_STATE -> throw new AppException(ErrorCode.ASSISTANT_KNOWLEDGE_STATE);
            case FULL -> throw new AppException(ErrorCode.ASSISTANT_KNOWLEDGE_FULL);
            case DONE -> {
                approvedKnowledge.invalidate();
                yield item(decision.entry());
            }
        };
    }

    private void requireAvailable() {
        if (!store.available()) {
            throw new AppException(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
        }
    }

    private static KnowledgeItemResponse item(Entry entry) {
        return new KnowledgeItemResponse(entry.id(), entry.status().name(), entry.audience().name(), entry.title(),
                entry.body(), entry.evalQuestion(), entry.evalExpect(), entry.sourceCount(), entry.createdAt(),
                entry.decidedAt(), entry.updatedAt());
    }

    /** Chữ của một yêu cầu soạn / sửa sau khi làm sạch và kiểm độ dài. */
    private record Text(AssistantChannel audience, String title, String body, String evalQuestion, String evalExpect) {

        static Text of(KnowledgeRequest request) {
            return new Text(audienceOf(request.audience()), KnowledgeText.required(request.title(), TITLE_CHARS),
                    KnowledgeText.required(request.body(), BODY_CHARS),
                    KnowledgeText.optional(request.evalQuestion(), EVAL_CHARS),
                    KnowledgeText.optional(request.evalExpect(), EVAL_CHARS));
        }

        private static AssistantChannel audienceOf(String audience) {
            if ("PUBLIC".equals(audience)) {
                return AssistantChannel.PUBLIC;
            }
            if ("APP".equals(audience)) {
                return AssistantChannel.APP;
            }
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
    }
}
