package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.config.assistant.AssistantModelConfig;
import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeDraftsResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeItemResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.LearningSignalsResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantBudget;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantRateLimiter;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Title;
import fu.se184491.loadmaster_be.service.assistant.loop.ModelCallScope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lumo soạn NHÁP kiến thức từ những câu trợ lý đã trả lời yếu, cho người duyệt đọc rồi duyệt, sửa hay từ chối (màn học). Một
 * lần gọi mô hình, không công cụ, suy nghĩ tắt, đầu ra theo schema (như {@code BriefingService}); không có câu yếu nào thì
 * không gọi mô hình. Mô hình chỉ được soạn từ {@code knowledge.md}, {@code knowledge-app.md} và kiến thức đã duyệt; điều không
 * có ở đó thì nội dung bắt đầu bằng "CẦN NGƯỜI VIẾT" (khối duyệt của {@link KnowledgeService} chặn không cho duyệt khi chưa ai viết).
 *
 * <p>Chữ đi vào mô hình là câu hỏi của người dùng nên là DỮ LIỆU: che email và số điện thoại ({@link KnowledgeText#mask}), làm
 * sạch một dòng ({@link KnowledgeText#clean}, đổi {@code <} {@code >} nên chữ không đóng được khối bọc), và prompt nói rõ đó là
 * dữ liệu. Kênh {@code APP} chỉ gửi câu hỏi, không gửi câu trả lời (chữ của công ty khách); kênh {@code PUBLIC} gửi cả câu trả
 * lời đã che. Đầu ra của mô hình KHÔNG được tin: mỗi mục được che lại, làm sạch rồi kiểm độ dài, audience và {@code sourceCount}
 * trong Java; mục sai bị bỏ từng mục, và chỉ tối đa {@value #MAX_DRAFTS} mục hợp lệ được lưu, mọi mục ở trạng thái nháp. Mục
 * trùng tiêu đề (không phân biệt hoa thường, cùng audience) với mục đang dùng (mọi trạng thái trừ ngừng dùng) hay với mục trước
 * nó trong cùng câu trả lời thì bị bỏ.
 *
 * <p>Mỗi máy chủ chỉ chạy MỘT lần soạn tại một thời điểm: người thứ hai bấm đúng lúc đó nhận {@code ASSISTANT_UNAVAILABLE}
 * (mã "tạm thời không dùng được" sẵn có; không thêm mã mới). Lần soạn tính vào giới hạn lượt của người bấm và hạn mức token ngày.
 * Không ghi câu hỏi hay prompt vào log.
 */
@Slf4j
@Service
public class KnowledgeDraftService {

    static final String SYSTEM_PROMPT = "assistant/knowledge-draft.md";
    static final String SCHEMA = "assistant/knowledge-draft-schema.json";
    static final String PUBLIC_KNOWLEDGE = "assistant/knowledge.md";
    static final String APP_KNOWLEDGE = "assistant/knowledge-app.md";
    static final String OPEN = "<CÂU HỎI CHƯA TRẢ LỜI TỐT>";
    static final String CLOSE = "</CÂU HỎI CHƯA TRẢ LỜI TỐT>";
    static final int MIN_DAYS = 1;
    static final int MAX_DAYS = 30;
    /** Số câu yếu tối đa gửi cho mô hình, và độ dài tối đa (ký tự) của mỗi câu hỏi hay câu trả lời cũ. */
    static final int MAX_QUESTIONS = 40;
    static final int QUESTION_CHARS = 300;
    static final int MAX_DRAFTS = 6;

    // Lý do dừng mà chữ trả về không dùng được: bị từ chối hoặc bị cắt giữa chừng
    private static final Set<String> UNUSABLE_STOPS = Set.of("refusal", "max_tokens");
    private static final Map<String, String> CHANNELS = Map.of("PUBLIC", "trang công khai", "APP", "trong ứng dụng");
    private static final Map<String, String> KINDS = Map.of("DOWN", "bị chấm không tốt", "FAILURE", "lượt hỏng",
            "HANDOFF", "đã mời chuyển nhân viên");
    private static final Map<String, String> REASONS = Map.of("WRONG", "sai", "MISSING", "thiếu thông tin",
            "UNCLEAR", "khó hiểu", "OTHER", "lý do khác");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final ObjectProvider<ChatModel> chatModels;
    private final AssistantProperties properties;
    private final AssistantRateLimiter rateLimiter;
    private final AssistantBudget budget;
    private final KnowledgeService knowledgeService;
    private final KnowledgeStore store;
    private final ApprovedKnowledge approvedKnowledge;
    /** Khung của lần gọi mô hình: trong lúc chờ, request không giữ kết nối DB. */
    private final ModelCallScope modelCalls;
    private final Clock clock;
    private final String instructions;
    private final String schema;
    private final String publicKnowledge;
    private final String appKnowledge;
    /** Có một lần soạn đang chạy trên máy chủ này. */
    private final AtomicBoolean running = new AtomicBoolean();

    @Autowired
    public KnowledgeDraftService(@Qualifier(AssistantModelConfig.MODEL_BEAN) ObjectProvider<ChatModel> chatModels,
                                 AssistantProperties properties, AssistantRateLimiter rateLimiter,
                                 AssistantBudget budget, KnowledgeService knowledgeService, KnowledgeStore store,
                                 ApprovedKnowledge approvedKnowledge, ModelCallScope modelCalls) {
        this(chatModels, properties, rateLimiter, budget, knowledgeService, store, approvedKnowledge, modelCalls,
                Clock.systemUTC());
    }

    KnowledgeDraftService(ObjectProvider<ChatModel> chatModels, AssistantProperties properties,
                          AssistantRateLimiter rateLimiter, AssistantBudget budget, KnowledgeService knowledgeService,
                          KnowledgeStore store, ApprovedKnowledge approvedKnowledge, ModelCallScope modelCalls,
                          Clock clock) {
        this.chatModels = chatModels;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.budget = budget;
        this.knowledgeService = knowledgeService;
        this.store = store;
        this.approvedKnowledge = approvedKnowledge;
        this.modelCalls = modelCalls;
        this.clock = clock;
        this.instructions = read(SYSTEM_PROMPT);
        this.schema = read(SCHEMA);
        this.publicKnowledge = read(PUBLIC_KNOWLEDGE);
        this.appKnowledge = read(APP_KNOWLEDGE);
    }

    /**
     * Soạn nháp từ câu yếu của {@code days} ngày gần nhất ({@value #MIN_DAYS} đến {@value #MAX_DAYS}) cho người dùng
     * {@code userId} (người bấm). Chưa có bảng V63 thì 503 trước; {@code days} sai thì {@code INVALID_INPUT}; trợ lý tắt hay mô
     * hình lỗi hay đang có một lần soạn khác thì {@code ASSISTANT_UNAVAILABLE}.
     */
    public KnowledgeDraftsResponse draft(Integer days, long userId) {
        if (!store.available()) {
            throw new AppException(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
        }
        if (days == null || days < MIN_DAYS || days > MAX_DAYS) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        ChatModel model = properties.isEnabled() ? chatModels.getIfAvailable() : null;
        if (model == null) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        if (!running.compareAndSet(false, true)) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        try {
            return run(model, days, userId);
        } finally {
            running.set(false);
        }
    }

    private KnowledgeDraftsResponse run(ChatModel model, int days, long userId) {
        List<Source> sources = sourcesOf(knowledgeService.signals(days));
        if (sources.isEmpty()) {
            return new KnowledgeDraftsResponse(List.of());
        }
        rateLimiter.check("user:" + userId, properties.getUserPerHour());
        budget.ensureAvailable();

        Prompt prompt = new Prompt(List.of(new SystemMessage(systemText()), new UserMessage(userText(sources))),
                options(model));
        ChatResponse response;
        try {
            // Request giữ kết nối DB qua OSIV: nhả nó trong lúc chờ mô hình; sau đó chỉ còn dùng chữ và số của lượt này
            response = modelCalls.call(() -> model.call(prompt));
        } catch (RuntimeException e) {
            // Không ghi prompt hay câu hỏi vào log
            log.warn("Gọi mô hình để soạn nháp kiến thức thất bại: {}", e.getClass().getSimpleName());
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }

        Usage usage = response == null || response.getMetadata() == null ? null : response.getMetadata().getUsage();
        if (usage != null) {
            // getPromptTokens() của Spring AI đã gồm token đọc và ghi bộ đệm
            long tokens = (long) orZero(usage.getPromptTokens()) + orZero(usage.getCompletionTokens());
            if (tokens > 0) {
                budget.record(tokens);
            }
        }
        Generation result = response == null ? null : response.getResult();
        if (result == null || result.getOutput() == null) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        String stopReason = result.getMetadata() == null ? null : result.getMetadata().getFinishReason();
        if (stopReason != null && UNUSABLE_STOPS.contains(stopReason.toLowerCase(Locale.ROOT))) {
            log.warn("Mô hình dừng khi soạn nháp kiến thức: {}", stopReason);
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        List<Draft> drafts = unique(draftsOf(result.getOutput().getText(), sources.size()));
        List<KnowledgeItemResponse> created = new ArrayList<>(drafts.size());
        for (Draft draft : drafts) {
            Entry entry = store.create(draft.audience(), draft.title(), draft.body(), draft.evalQuestion(),
                    draft.evalExpect(), draft.sourceCount(), userId, clock.instant());
            created.add(KnowledgeService.item(entry));
        }
        return new KnowledgeDraftsResponse(created);
    }

    // ---- Câu gửi cho mô hình ----

    /** Một câu yếu đã che và làm sạch, sẵn sàng đưa vào prompt. {@code reply} {@code null} với kênh {@code APP}. */
    private record Source(String channel, String kind, String reason, String question, String reply) {
    }

    /**
     * Tối đa {@value #MAX_QUESTIONS} câu, mới nhất trước (đúng thứ tự màn tín hiệu), bỏ câu không còn chữ nào. Che lần nữa
     * ở đây dù màn tín hiệu đã che: nơi gửi chữ cho mô hình không dựa vào việc nơi khác đã làm.
     */
    private static List<Source> sourcesOf(LearningSignalsResponse signals) {
        List<Source> out = new ArrayList<>();
        for (LearningSignalsResponse.Weak weak : signals.weak()) {
            if (out.size() == MAX_QUESTIONS) {
                break;
            }
            String question = KnowledgeText.clean(KnowledgeText.maskAndCut(weak.question(), QUESTION_CHARS));
            if (question.isEmpty()) {
                continue;
            }
            String reply = "APP".equals(weak.channel()) ? ""
                    : KnowledgeText.clean(KnowledgeText.maskAndCut(weak.reply(), QUESTION_CHARS));
            out.add(new Source(weak.channel(), weak.kind(), weak.reason(), question, reply.isEmpty() ? null : reply));
        }
        return out;
    }

    /** Lượt người dùng: danh sách câu, mỗi câu một dòng, bọc như dữ liệu (chữ trong đó không có {@code <} {@code >}). */
    private static String userText(List<Source> sources) {
        StringBuilder text = new StringBuilder("Ngôn ngữ: vi\nSố câu: ").append(sources.size()).append('\n')
                .append(OPEN).append('\n');
        for (int i = 0; i < sources.size(); i++) {
            Source source = sources.get(i);
            text.append(i + 1).append(". [").append(CHANNELS.getOrDefault(source.channel(), "không rõ")).append(" · ")
                    .append(KINDS.getOrDefault(source.kind(), "câu yếu"));
            if (source.reason() != null && REASONS.containsKey(source.reason())) {
                text.append(": ").append(REASONS.get(source.reason()));
            }
            text.append("] Hỏi: ").append(source.question());
            if (source.reply() != null) {
                text.append(" | Trợ lý đã trả lời: ").append(source.reply());
            }
            text.append('\n');
        }
        return text.append(CLOSE).toString();
    }

    /** Luật soạn, rồi kiến thức công khai, kiến thức trong ứng dụng, và kiến thức đã duyệt (nếu có) để khỏi soạn lại. */
    private String systemText() {
        StringBuilder text = new StringBuilder(instructions)
                .append("\n\n---\nPHẦN 1 — KIẾN THỨC CÔNG KHAI (audience PUBLIC)\n\n").append(publicKnowledge)
                .append("\n\n---\nPHẦN 2 — KIẾN THỨC TRONG ỨNG DỤNG (audience APP)\n\n").append(appKnowledge);
        String approved = approvedKnowledge.block(AssistantChannel.APP);
        if (!approved.isEmpty()) {
            text.append("\n\n---\n").append(approved);
        }
        return text.toString();
    }

    /**
     * Tuỳ chọn ở mức prompt thay hẳn tuỳ chọn mặc định của mô hình, nên dựng từ tuỳ chọn của chính bean (giữ model, effort,
     * bộ đệm) rồi tắt suy nghĩ (đầu ra là JSON theo schema), thêm schema và max_tokens riêng của lượt soạn nháp.
     */
    private AnthropicChatOptions options(ChatModel model) {
        AnthropicChatOptions.Builder builder = model.getOptions() instanceof AnthropicChatOptions defaults
                ? defaults.mutate()
                : AnthropicChatOptions.builder();
        builder.outputSchema(schema);
        builder.thinkingDisabled();
        builder.maxTokens(properties.getKnowledgeDraftMaxOutputTokens());
        return builder.build();
    }

    // ---- Đầu ra của mô hình (không tin) ----

    private record Draft(AssistantChannel audience, String title, String body, String evalQuestion, String evalExpect,
                         int sourceCount) {
    }

    /** Đọc {@code {"drafts":[...]}}; sai dạng ở gốc thì xem như mô hình không trả được, mục sai thì bỏ từng mục. */
    private static List<Draft> draftsOf(String text, int sourceTotal) {
        JsonNode array;
        try {
            JsonNode root = JSON.readTree(text == null ? "" : text);
            array = root == null ? null : root.get("drafts");
        } catch (RuntimeException e) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        if (array == null || !array.isArray()) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        List<Draft> valid = new ArrayList<>();
        int dropped = 0;
        for (JsonNode node : array) {
            Draft draft = draftOf(node, sourceTotal);
            if (draft == null) {
                dropped++;
            } else {
                valid.add(draft);
            }
        }
        if (dropped > 0) {
            // Chỉ số đếm: chữ của mô hình không vào log
            log.warn("Lumo soạn nháp kiến thức: bỏ {} mục không hợp lệ trong {} mục", dropped, array.size());
        }
        return valid;
    }

    /**
     * Một mục hợp lệ hoặc {@code null}. Chữ được che (email, số điện thoại) rồi làm sạch như chữ người duyệt gõ, rồi kiểm độ
     * dài (120 / 600 / 500 / 500); audience phải đúng {@code PUBLIC} hay {@code APP}; {@code sourceCount} nguyên từ 1 đến số
     * câu đã gửi.
     */
    private static Draft draftOf(JsonNode node, int sourceTotal) {
        if (node == null || !node.isObject()) {
            return null;
        }
        try {
            AssistantChannel audience = audienceOf(stringOf(node, "audience"));
            String title = KnowledgeText.required(KnowledgeText.mask(stringOf(node, "title")), KnowledgeService.TITLE_CHARS);
            String body = KnowledgeText.required(KnowledgeText.mask(stringOf(node, "body")), KnowledgeService.BODY_CHARS);
            String evalQuestion = KnowledgeText.optional(KnowledgeText.mask(stringOf(node, "evalQuestion")),
                    KnowledgeService.EVAL_CHARS);
            String evalExpect = KnowledgeText.optional(KnowledgeText.mask(stringOf(node, "evalExpect")),
                    KnowledgeService.EVAL_CHARS);
            JsonNode count = node.get("sourceCount");
            if (audience == null || count == null || !count.isIntegralNumber() || !count.canConvertToInt()
                    || count.intValue() < 1 || count.intValue() > sourceTotal) {
                return null;
            }
            return new Draft(audience, title, body, evalQuestion, evalExpect, count.intValue());
        } catch (AppException invalid) {
            return null;
        }
    }

    private static AssistantChannel audienceOf(String audience) {
        if ("PUBLIC".equals(audience)) {
            return AssistantChannel.PUBLIC;
        }
        return "APP".equals(audience) ? AssistantChannel.APP : null;
    }

    private static String stringOf(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }

    /**
     * Bỏ mục trùng tiêu đề (sau làm sạch, không phân biệt hoa thường) với mục đang dùng cùng audience, hay với mục đứng trước
     * nó trong cùng câu trả lời; giữ tối đa {@value #MAX_DRAFTS} mục đầu.
     */
    private List<Draft> unique(List<Draft> drafts) {
        if (drafts.isEmpty()) {
            return drafts;
        }
        Set<String> taken = new HashSet<>();
        for (Title title : store.titlesInUse()) {
            taken.add(keyOf(title.audience(), title.title()));
        }
        List<Draft> kept = new ArrayList<>();
        for (Draft draft : drafts) {
            if (kept.size() == MAX_DRAFTS) {
                break;
            }
            if (taken.add(keyOf(draft.audience(), draft.title()))) {
                kept.add(draft);
            }
        }
        return kept;
    }

    private static String keyOf(AssistantChannel audience, String title) {
        return audience.name() + ':' + KnowledgeText.clean(title).toLowerCase(Locale.ROOT);
    }

    private static int orZero(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }

    private static String read(String path) {
        try (var in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Thiếu tài nguyên của trợ lý: " + path, e);
        }
    }
}
