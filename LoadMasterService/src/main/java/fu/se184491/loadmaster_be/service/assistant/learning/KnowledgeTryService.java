package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.config.assistant.AssistantModelConfig;
import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeTryResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantBudget;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantRateLimiter;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.loop.AssistantLoop;
import fu.se184491.loadmaster_be.service.assistant.loop.LoopResult;
import fu.se184491.loadmaster_be.service.assistant.loop.TokenMeter;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantCaller;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantPage;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;

/**
 * "Hỏi thử" một mục kiến thức: Lumo trả lời một câu hỏi bằng chữ system THƯỜNG của kênh mà mục hướng tới (mục {@code PUBLIC}
 * là kênh công khai, mục {@code APP} là kênh ứng dụng), cộng thêm mục này như thể đã được duyệt
 * ({@link ApprovedKnowledge#blockWith}). Để người duyệt thấy mục đó đổi câu trả lời thế nào TRƯỚC khi duyệt. Chỉ mục nháp hoặc
 * đã duyệt hỏi thử được; trạng thái khác là {@code ASSISTANT_KNOWLEDGE_STATE}.
 *
 * <p>Không công cụ, và KHÔNG lưu gì: không hội thoại, không tin nhắn, không tín hiệu học (kể cả lượt hỏng), không đệm câu trả
 * lời của khách. Tính vào giới hạn lượt của người hỏi và hạn mức token ngày. Câu hỏi do chính người duyệt gõ nên không che,
 * nhưng cũng không bao giờ vào log.
 */
@Service
public class KnowledgeTryService {

    static final int QUESTION_CHARS = 500;
    private static final String LOCALE = "vi";

    private final ObjectProvider<ChatModel> chatModels;
    private final AssistantProperties properties;
    private final AssistantRateLimiter rateLimiter;
    private final AssistantBudget budget;
    private final KnowledgeStore store;
    private final ApprovedKnowledge approvedKnowledge;
    private final AssistantPromptBuilder promptBuilder;
    private final AssistantLoop loop;
    private final Clock clock;

    @Autowired
    public KnowledgeTryService(@Qualifier(AssistantModelConfig.MODEL_BEAN) ObjectProvider<ChatModel> chatModels,
                               AssistantProperties properties, AssistantRateLimiter rateLimiter, AssistantBudget budget,
                               KnowledgeStore store, ApprovedKnowledge approvedKnowledge,
                               AssistantPromptBuilder promptBuilder, AssistantLoop loop) {
        this(chatModels, properties, rateLimiter, budget, store, approvedKnowledge, promptBuilder, loop,
                Clock.systemUTC());
    }

    KnowledgeTryService(ObjectProvider<ChatModel> chatModels, AssistantProperties properties,
                        AssistantRateLimiter rateLimiter, AssistantBudget budget, KnowledgeStore store,
                        ApprovedKnowledge approvedKnowledge, AssistantPromptBuilder promptBuilder, AssistantLoop loop,
                        Clock clock) {
        this.chatModels = chatModels;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.budget = budget;
        this.store = store;
        this.approvedKnowledge = approvedKnowledge;
        this.promptBuilder = promptBuilder;
        this.loop = loop;
        this.clock = clock;
    }

    /**
     * Trả lời {@code question} (tối đa {@value #QUESTION_CHARS} ký tự sau khi bỏ khoảng trắng hai đầu) khi có thêm mục
     * {@code id}. Thứ tự lỗi: chưa có bảng V63 (503), câu hỏi trống hay quá dài ({@code INVALID_INPUT}), trợ lý tắt
     * ({@code ASSISTANT_UNAVAILABLE}), không có mục (404), sai trạng thái ({@code ASSISTANT_KNOWLEDGE_STATE}), hết giới hạn lượt
     * hay hạn mức ngày; mô hình lỗi hay trả rỗng là {@code ASSISTANT_UNAVAILABLE}.
     */
    public KnowledgeTryResponse tryOut(long id, String question, long userId) {
        if (!store.available()) {
            throw new AppException(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
        }
        String asked = question == null ? "" : question.strip();
        if (asked.isEmpty() || asked.codePointCount(0, asked.length()) > QUESTION_CHARS) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        ChatModel model = properties.isEnabled() ? chatModels.getIfAvailable() : null;
        if (model == null) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        Entry entry = store.find(id).orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        if (entry.status() != KnowledgeStatus.DRAFT && entry.status() != KnowledgeStatus.APPROVED) {
            throw new AppException(ErrorCode.ASSISTANT_KNOWLEDGE_STATE);
        }
        rateLimiter.check("user:" + userId, properties.getUserPerHour());
        budget.ensureAvailable();

        AssistantChannel channel = entry.audience();
        String system = promptBuilder.systemTextWith(channel, approvedKnowledge.blockWith(channel, entry));
        // Khối ngữ cảnh như một lượt thật của kênh; người hỏi trong ứng dụng không có vai trò hay công ty nào để nói
        AssistantCaller caller = channel == AssistantChannel.APP ? new AssistantCaller(userId, null, null, null, null)
                : null;
        String context = promptBuilder.turnContext(caller, (AssistantPage) null, null, null, LOCALE, clock.instant());
        Prompt prompt = new Prompt(List.of(new SystemMessage(system), new UserMessage(context + "\n\n" + asked)));

        TokenMeter meter = new TokenMeter();
        LoopResult result;
        try {
            result = loop.run(model, prompt, List.of(), LOCALE, meter);
        } finally {
            long spent = meter.total().total();
            if (spent > 0) {
                budget.record(spent);
            }
        }
        if (result.text().isBlank()) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        return new KnowledgeTryResponse(result.text());
    }
}
