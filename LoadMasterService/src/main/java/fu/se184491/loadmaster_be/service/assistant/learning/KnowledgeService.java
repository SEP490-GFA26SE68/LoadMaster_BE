package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.dto.request.assistant.KnowledgeRequest;
import fu.se184491.loadmaster_be.dto.response.assistant.EvalCaseResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeItemResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.LearningSignalsResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Decision;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Limits;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Activity;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Signals;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.WeakKind;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.WeakQuestion;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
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
 * <p>Duyệt và sửa phải mang đúng {@code updatedAt} của bản người dùng đã đọc (phiên bản của hàng): bản đã đổi thì không ghi
 * (409), nên không ai duyệt nhầm chữ mà mình chưa đọc.
 *
 * <p>Duyệt tối đa {@value ApprovedKnowledge#MAX_PER_AUDIENCE} mục và {@value ApprovedKnowledge#MAX_BLOCK_CHARS} ký tự các dòng
 * cho mỗi audience: kiểm và ghi trong cùng một giao dịch, và các lần duyệt trên MỘT máy chủ chạy nối đuôi nhau (khoá trong tiến
 * trình) nên không vượt giới hạn. Nhiều máy chủ cùng duyệt đúng lúc (hai người duyệt hai mục khác nhau trong cùng một chớp) có
 * thể vượt một chút: không có khoá chung giữa các máy mà không phụ thuộc loại DB, và khối trong prompt vẫn tự cắt đúng hai
 * giới hạn đó.
 */
@Service
public class KnowledgeService {

    static final int TITLE_CHARS = 120;
    static final int BODY_CHARS = 600;
    static final int EVAL_CHARS = 500;
    static final int MIN_DAYS = 1;
    static final int MAX_DAYS = 90;
    static final int LIST_LIMIT = 200;
    static final int WEAK_LIMIT = 50;
    static final int WEAK_TEXT_CHARS = 500;
    private static final Set<String> REASONS = Set.of("WRONG", "MISSING", "UNCLEAR", "OTHER");
    private static final Limits LIMITS = new Limits(ApprovedKnowledge.MAX_PER_AUDIENCE, ApprovedKnowledge.MAX_BLOCK_CHARS);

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

    /** Như {@link #signals(int)} nhưng nhận cửa sổ ngày ở dạng chữ: chữ không phải số cũng là {@code INVALID_INPUT}. */
    public LearningSignalsResponse signals(String days) {
        requireAvailable();
        int window;
        try {
            window = Integer.parseInt(days == null ? "" : days.strip());
        } catch (NumberFormatException notANumber) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        return signals(window);
    }

    public LearningSignalsResponse signals(int days) {
        // Chưa có bảng thì 503 trước, như mọi thao tác còn lại; sai cửa sổ ngày mới là 400
        requireAvailable();
        if (days < MIN_DAYS || days > MAX_DAYS) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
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
     * của lượt hỏng là chuyện nội bộ. Câu trả lời của kênh {@code APP} không bao giờ ra (chữ của công ty khách không lên màn
     * nền tảng, che số điện thoại cũng không đủ để biết nó có tên khách hay không); câu hỏi vẫn ra, đã che. Câu hỏi của lượt
     * hỏng là chữ đã bị kho cắt ở {@value JdbcLearningStore#QUESTION_MAX_CHARS} ký tự nên che luôn phần đuôi bị cắt ngang.
     */
    private static LearningSignalsResponse.Weak weak(WeakQuestion question) {
        String reason = question.kind() == WeakKind.DOWN && question.reason() != null
                && REASONS.contains(question.reason()) ? question.reason() : null;
        String asked = question.kind() == WeakKind.FAILURE
                ? KnowledgeText.cut(KnowledgeText.maskStored(question.question(), JdbcLearningStore.QUESTION_MAX_CHARS),
                WEAK_TEXT_CHARS)
                : KnowledgeText.maskAndCut(question.question(), WEAK_TEXT_CHARS);
        String reply = question.channel() == AssistantChannel.APP ? null
                : KnowledgeText.maskAndCut(question.reply(), WEAK_TEXT_CHARS);
        return new LearningSignalsResponse.Weak(asked == null ? "" : asked, reply, question.kind().name(), reason,
                question.at(), question.channel().name());
    }

    // ---- Kho kiến thức ----

    /** Tối đa {@value #LIST_LIMIT} mục, mới sửa nhất trước; {@code status} {@code null}: mọi trạng thái. */
    public List<KnowledgeItemResponse> list(KnowledgeStatus status) {
        requireAvailable();
        return store.list(status, LIST_LIMIT).stream().map(KnowledgeService::item).toList();
    }

    /**
     * Các mục đã duyệt có câu hỏi kiểm ({@code evalQuestion}), theo mã mục tăng dần, để người phát triển chép vào bộ ca đánh
     * giá. Chỉ đọc. {@code expect} có thể {@code null} khi mục không ghi điều câu trả lời phải có.
     */
    public List<EvalCaseResponse> evalCases() {
        requireAvailable();
        return store.list(KnowledgeStatus.APPROVED, LIST_LIMIT).stream()
                .filter(entry -> entry.evalQuestion() != null && !entry.evalQuestion().isBlank())
                .sorted(Comparator.comparingLong(Entry::id))
                .map(entry -> new EvalCaseResponse(entry.evalQuestion(), entry.evalExpect(), entry.audience().name(),
                        entry.title()))
                .toList();
    }

    /** Thêm một mục nháp do người dùng {@code userId} soạn. */
    public KnowledgeItemResponse create(KnowledgeRequest request, long userId) {
        requireAvailable();
        Text text = Text.of(request);
        return item(store.create(text.audience(), text.title(), text.body(), text.evalQuestion(), text.evalExpect(), userId,
                clock.instant()));
    }

    /**
     * Sửa chữ của mục; mục ở trạng thái nào cũng về nháp (mục đang duyệt thì ra khỏi prompt ngay). {@code request.updatedAt()}
     * là chuỗi y nguyên của bản người sửa đã đọc: thiếu hay sai dạng là {@code INVALID_INPUT}, bản trong bảng đã đổi là
     * {@code ASSISTANT_KNOWLEDGE_STATE}.
     */
    public KnowledgeItemResponse update(long id, KnowledgeRequest request) {
        requireAvailable();
        Instant version = versionOf(request.updatedAt());
        Text text = Text.of(request);
        return decided(store.edit(id, version, text.audience(), text.title(), text.body(), text.evalQuestion(),
                text.evalExpect(), clock.instant()));
    }

    /**
     * Duyệt đúng bản người duyệt đã đọc ({@code updatedAt}: chuỗi y nguyên nhận được lúc đọc). Bản đã đổi thì không duyệt:
     * {@code ASSISTANT_KNOWLEDGE_STATE}.
     */
    public KnowledgeItemResponse approve(long id, String updatedAt, long userId) {
        requireAvailable();
        Instant version = versionOf(updatedAt);
        Decision decision;
        synchronized (approveLock) {
            decision = store.approve(id, version, userId, LIMITS, clock.instant());
        }
        return decided(decision);
    }

    public KnowledgeItemResponse reject(long id, long userId) {
        requireAvailable();
        return decided(store.decide(id, KnowledgeStatus.DRAFT, KnowledgeStatus.REJECTED, userId, clock.instant()));
    }

    public KnowledgeItemResponse retire(long id, long userId) {
        requireAvailable();
        return decided(store.decide(id, KnowledgeStatus.APPROVED, KnowledgeStatus.RETIRED, userId, clock.instant()));
    }

    /** Phiên bản người dùng mang theo: chuỗi thời điểm ISO-8601 có múi giờ (đúng dạng đã trả cho họ); khác thì {@code INVALID_INPUT}. */
    private static Instant versionOf(String updatedAt) {
        if (updatedAt == null || updatedAt.isBlank()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        try {
            return OffsetDateTime.parse(updatedAt).toInstant();
        } catch (DateTimeParseException notATimestamp) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
    }

    /** Kết quả ghi thành mục trả về hoặc lỗi; mục vừa vào, ra hay đổi chữ thì prompt đổi ngay. */
    private KnowledgeItemResponse decided(Decision decision) {
        return switch (decision.result()) {
            case NOT_FOUND -> throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
            case WRONG_STATE -> throw new AppException(ErrorCode.ASSISTANT_KNOWLEDGE_STATE);
            case FULL -> throw new AppException(ErrorCode.ASSISTANT_KNOWLEDGE_FULL);
            case PLACEHOLDER -> throw new AppException(ErrorCode.INVALID_INPUT);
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

    static KnowledgeItemResponse item(Entry entry) {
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
