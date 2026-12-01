package fu.se184491.loadmaster_be.service.assistant.loop;

import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.ToolChoice;
import com.anthropic.models.messages.ToolChoiceNone;
import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.model.TokenUsage;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolResults;
import fu.se184491.loadmaster_be.service.assistant.tool.action.LinkTool;
import fu.se184491.loadmaster_be.service.assistant.tool.action.OpenPageTool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Vòng gọi mô hình của một lượt. Spring AI 2.0 không tự chạy công cụ trong {@code ChatModel.call}, nên vòng do code
 * này điều khiển: gọi mô hình, chạy công cụ mô hình đòi (lần lượt, trên luồng của request vì công cụ đọc
 * {@code SecurityContext}), gửi kết quả về, lặp tối đa {@code maxToolRounds} vòng. Hết vòng mà mô hình còn đòi công cụ
 * thì gọi thêm một lần với {@code tool_choice: none} — vẫn khai công cụ vì lịch sử đã có khối {@code tool_use}.
 * Câu trả lời là chữ của mọi vòng ghép theo thứ tự: mô hình hay viết câu trả lời rồi mới gắn liên kết
 * ({@code suggest_link}) hay mở màn ({@code open_page}) trong cùng một tin. Chữ viết trước một công cụ khác (tra cứu,
 * chuyển nhân viên) thường là câu dẫn mà vòng sau viết lại đầy đủ, nên chỉ giữ khi không vòng nào sau đó có chữ. Chữ
 * viết cùng lời gọi liên kết thành công là câu trả lời, còn chữ viết sau nó là câu nhắc lại liên kết nên bỏ. Lời gọi
 * liên kết hỏng ({@code NOT_AVAILABLE}, {@code LIMIT_REACHED}, {@code ALREADY_OPEN} hay lỗi) khác nhau theo công cụ:
 * chữ viết cùng {@code suggest_link} hỏng vẫn là câu trả lời (người dùng hỏi màn đó để làm gì, liên kết chỉ là phần
 * phụ) và không đánh dấu "đã trả lời kèm liên kết", nên chữ vòng sau cũng được giữ. Với {@code open_page}, chỉ
 * {@code NOT_AVAILABLE}, {@code LIMIT_REACHED} và lỗi là màn không mở: chữ viết cùng nó là lời hứa sai ("Mình đang
 * mở…") nên không bao giờ tới người dùng, và nó xoá dấu "đã trả lời kèm liên kết" để lời đính chính ở vòng sau không bị
 * coi là câu nhắc lại. {@code ALREADY_OPEN} thì người dùng đã ở đúng màn: xử lý như {@code suggest_link} hỏng (chữ viết
 * cùng nó vẫn là câu trả lời, ví dụ hướng dẫn rồi "Bạn đang ở đúng màn đó"). Mô hình có thể kết thúc bằng tin không có
 * khối nội dung nào (thường ngay sau {@code suggest_link}): đó là tin rỗng kết thúc lượt, không phải lỗi, với lý do
 * dừng {@code empty} (không phải {@code end_turn}, nên lượt không được đệm). Câu dẫn trước công cụ khác không được
 * nâng thành câu trả lời chỉ vì vòng cuối rỗng: không còn chữ nào thì kết quả rỗng và nơi gọi báo lỗi. Tin có khối
 * nội dung mà chữ trống thì vẫn giữ câu dẫn cuối, trừ tin chỉ có khối suy nghĩ: đó cũng là tin rỗng. Khối suy nghĩ của
 * vòng trước được gửi lại ở vòng sau ({@link ThinkingReplay}); lượt sau của hội thoại chỉ có chữ, không có suy nghĩ.
 * Mỗi lần gọi mô hình chạy trong {@link ModelCallScope}: request không giữ kết nối DB suốt lúc chờ (tới một phút).
 *
 * <p>Lỗi mạng, hết giờ, lỗi API đều thành {@code ASSISTANT_UNAVAILABLE}; cả lượt chạy quá {@code turnTimeoutSeconds}
 * thì không mở vòng mới. Công cụ lỗi không làm hỏng lượt: mô hình nhận {@code {"error":"<mã>"}} — mã của
 * {@link AppException}, còn lại là {@code TOOL_FAILED}, không bao giờ là thông điệp của ngoại lệ.
 */
@Slf4j
@Component
public class AssistantLoop {

    public static final String REFUSAL = "refusal";
    static final String TOOL_USE = "tool_use";
    private static final String END_TURN = "end_turn";
    /** Lý do dừng của tin không có khối nội dung nào: không phải lý do của Anthropic, nên không bị nhầm với {@code end_turn}. */
    public static final String EMPTY = "empty";
    static final String TOOL_FAILED = ToolResults.TOOL_FAILED;
    static final String REFUSAL_VI = "Mình không thể giúp với yêu cầu này. Bạn có thể hỏi mình về cách dùng LoadMaster.";
    static final String REFUSAL_EN = "I can't help with that request. You can ask me about using LoadMaster.";
    private static final int MAX_CAUSE_DEPTH = 8;
    /** Trạng thái của {@code suggest_link} khi liên kết không được gắn (và của {@code open_page} khi họ đã ở màn đó). */
    private static final Set<String> LINK_FAILURES =
            Set.of(LinkTool.NOT_AVAILABLE, LinkTool.LIMIT_REACHED, LinkTool.ALREADY_OPEN);
    /** Trạng thái của {@code open_page} khi màn không mở: chữ viết kèm là lời hứa sai. */
    private static final Set<String> OPEN_FAILURES = Set.of(LinkTool.NOT_AVAILABLE, LinkTool.LIMIT_REACHED);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> RESULT = new TypeReference<>() {
    };

    private final AssistantProperties properties;
    private final Clock clock;
    /** Khung của mọi lần gọi mô hình; test dựng tay dùng {@link ModelCallScope#DIRECT} (gọi thẳng, không nhả kết nối). */
    private final ModelCallScope modelCalls;

    @Autowired
    public AssistantLoop(AssistantProperties properties, ModelCallScope modelCalls) {
        this(properties, Clock.systemUTC(), modelCalls);
    }

    AssistantLoop(AssistantProperties properties, Clock clock) {
        this(properties, clock, ModelCallScope.DIRECT);
    }

    AssistantLoop(AssistantProperties properties, Clock clock, ModelCallScope modelCalls) {
        this.properties = properties;
        this.clock = clock;
        this.modelCalls = modelCalls;
    }

    /**
     * Chạy một lượt. {@code tools} rỗng thì gửi nguyên {@code prompt} một lần. Mỗi lần gọi mô hình cộng token vào
     * {@code meter} ngay khi có phản hồi, trước khi có thể ném lỗi ở vòng sau.
     */
    public LoopResult run(ChatModel model, Prompt prompt, List<ToolCallback> tools, String locale, TokenMeter meter) {
        return run(model, prompt, tools, locale, meter, null);
    }

    /**
     * Như trên, với mức suy nghĩ riêng của lượt: {@code effort} là {@code low}, {@code medium} hay {@code high}, trống thì theo
     * mức của mô hình. Chỉ có tác dụng ở lượt có công cụ (lượt không công cụ gửi nguyên {@code prompt}).
     */
    public LoopResult run(ChatModel model, Prompt prompt, List<ToolCallback> tools, String locale, TokenMeter meter,
                          String effort) {
        Map<String, ToolCallback> byName = byName(tools);
        boolean withTools = !byName.isEmpty();
        int maxRounds = Math.max(0, properties.getMaxToolRounds());
        Instant deadline = clock.instant().plusSeconds(properties.getTurnTimeoutSeconds());
        List<Message> history = new ArrayList<>(prompt.getInstructions());
        List<Said> said = new ArrayList<>();
        TokenUsage spent = TokenUsage.ZERO;
        boolean answeredWithLink = false;

        for (int round = 0; ; round++) {
            if (round > 0 && clock.instant().isAfter(deadline)) {
                log.warn("Lượt của trợ lý quá {} giây sau {} vòng công cụ", properties.getTurnTimeoutSeconds(), round);
                throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
            }
            boolean lastRound = !withTools || round >= maxRounds;
            Step step;
            if (withTools) {
                AnthropicChatOptions options = options(model, tools, lastRound, effort);
                ChatResponse response;
                try {
                    response = invoke(model, new Prompt(List.copyOf(history), options));
                } catch (RuntimeException e) {
                    if (!ThinkingReplay.maybeRejected(e, history)) {
                        throw unavailable(e);
                    }
                    log.warn("API từ chối lịch sử có khối suy nghĩ: bỏ suy nghĩ của các vòng trước và gọi lại một lần");
                    history = ThinkingReplay.without(history);
                    response = call(model, new Prompt(List.copyOf(history), options));
                }
                step = step(response);
            } else {
                step = step(call(model, prompt));
            }
            meter.add(step.usage());
            spent = spent.plus(step.usage());

            if (REFUSAL.equals(step.stopReason())) {
                return new LoopResult(refusal(locale), spent, REFUSAL, step.model());
            }
            AssistantMessage output = step.output();
            boolean done = lastRound || !TOOL_USE.equals(step.stopReason()) || !output.hasToolCalls();
            boolean wrote = StringUtils.hasText(output.getText());
            boolean linksOnly = !done && onlyLinks(output.getToolCalls());
            // Công cụ chạy trước khi xếp loại chữ. Chữ viết cùng lời gọi mở màn mà màn không mở là lời hứa sai
            // ("Mình đang mở…"): không bao giờ tới người dùng, và lần mở hỏng xoá dấu "đã trả lời kèm liên kết" để lời
            // đính chính ở vòng sau không bị coi là câu nhắc lại. Chữ viết cùng lời gọi gắn liên kết hỏng (hay open_page
            // trả ALREADY_OPEN) vẫn là câu trả lời, nhưng không đánh dấu "đã trả lời kèm liên kết": chữ vòng sau cũng được giữ
            ToolResponseMessage results = done ? null : runTools(output.getToolCalls(), byName);
            boolean openFailed = linksOnly && anyFailed(results, OpenPageTool.NAME, OPEN_FAILURES);
            boolean linkFailed = linksOnly && (anyFailed(results, LinkTool.NAME, LINK_FAILURES)
                    || anyFailed(results, OpenPageTool.NAME, LINK_FAILURES));
            if (wrote && !openFailed) {
                said.add(new Said(output.getText().strip(), !done && !linksOnly, answeredWithLink));
            }
            answeredWithLink = linksOnly && !openFailed && ((wrote && !linkFailed) || answeredWithLink);
            if (done) {
                boolean endedEmpty = EMPTY.equals(step.stopReason()) || ThinkingReplay.only(output);
                return new LoopResult(answer(said, endedEmpty), spent, step.stopReason(), step.model());
            }
            history.addAll(ThinkingReplay.messages(output));
            history.add(results);
        }
    }

    /** Vòng chỉ gọi công cụ liên kết: gắn liên kết ({@code suggest_link}) hoặc mở màn ({@code open_page}). */
    private static boolean onlyLinks(List<AssistantMessage.ToolCall> calls) {
        return calls.stream().allMatch(call -> LinkTool.NAME.equals(call.name())
                || OpenPageTool.NAME.equals(call.name()));
    }

    /** Có lời gọi {@code tool} trong vòng mà kết quả là lỗi hoặc có trạng thái trong {@code failures}. */
    private static boolean anyFailed(ToolResponseMessage results, String tool, Set<String> failures) {
        return results.getResponses().stream()
                .anyMatch(response -> tool.equals(response.name()) && failed(response.responseData(), failures));
    }

    /**
     * Kết quả của công cụ liên kết là hỏng khi là lỗi ({@code {"error":…}}) hoặc có trạng thái trong {@code failures}.
     * Chỉ những kết quả đó mới là hỏng (không đòi {@code ADDED} hay {@code OPENING}); kết quả không đọc được cũng không
     * coi là hỏng.
     */
    private static boolean failed(String result, Set<String> failures) {
        try {
            Map<String, Object> parsed = JSON.readValue(result, RESULT);
            return parsed != null && (parsed.containsKey("error")
                    || (parsed.get("status") instanceof String status && failures.contains(status)));
        } catch (JacksonException e) {
            return false;
        }
    }

    /**
     * Câu dẫn chỉ còn lại khi là chữ cuối cùng của lượt (vòng sau không viết gì). Chữ viết sau một vòng đã trả lời
     * rồi gắn liên kết là câu nhắc lại liên kết đó ("Bạn có thể mở màn Kho…"), nên bỏ. Khi lượt kết thúc bằng tin rỗng
     * ({@code endedEmpty}) thì không có chữ cuối nào để giữ: câu dẫn không được nâng thành câu trả lời.
     */
    private static String answer(List<Said> said, boolean endedEmpty) {
        List<String> kept = new ArrayList<>();
        for (int i = 0; i < said.size(); i++) {
            if (said.get(i).afterLinkedAnswer()) {
                continue;
            }
            if (!said.get(i).preamble() || (!endedEmpty && i == said.size() - 1)) {
                kept.add(said.get(i).text());
            }
        }
        return String.join("\n\n", kept);
    }

    static String refusal(String locale) {
        return "en".equalsIgnoreCase(locale) ? REFUSAL_EN : REFUSAL_VI;
    }

    private static Map<String, ToolCallback> byName(List<ToolCallback> tools) {
        Map<String, ToolCallback> map = new LinkedHashMap<>();
        for (ToolCallback tool : tools == null ? List.<ToolCallback>of() : tools) {
            map.put(tool.getToolDefinition().name(), tool);
        }
        return map;
    }

    /**
     * Tuỳ chọn ở mức prompt thay hẳn tuỳ chọn mặc định của {@code AnthropicChatModel} (không gộp), nên dựng từ
     * tuỳ chọn của chính mô hình rồi thêm công cụ: giữ model, max_tokens, thinking, effort, bộ đệm.
     */
    private static AnthropicChatOptions options(ChatModel model, List<ToolCallback> tools, boolean lastRound, String effort) {
        AnthropicChatOptions.Builder builder = model.getOptions() instanceof AnthropicChatOptions defaults
                ? defaults.mutate()
                : AnthropicChatOptions.builder();
        builder.toolCallbacks(tools).disableParallelToolUse(true);
        if (StringUtils.hasText(effort)) {
            builder.effort(OutputConfig.Effort.of(effort.trim().toLowerCase(Locale.ROOT)));
        }
        if (lastRound) {
            builder.toolChoice(ToolChoice.ofNone(ToolChoiceNone.builder().build()));
        }
        return builder.build();
    }

    private ChatResponse call(ChatModel model, Prompt request) {
        try {
            return invoke(model, request);
        } catch (RuntimeException e) {
            throw unavailable(e);
        }
    }

    /** Mọi lần gọi mô hình của vòng đi qua đây: trong lúc chờ, request không giữ kết nối DB ({@link ModelCallScope}). */
    private ChatResponse invoke(ChatModel model, Prompt request) {
        return modelCalls.call(() -> model.call(request));
    }

    private static AppException unavailable(RuntimeException error) {
        // Không ghi prompt hay chữ người dùng vào log
        log.warn("Gọi mô hình của trợ lý thất bại: {}", error.getClass().getSimpleName());
        return new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
    }

    private static Step step(ChatResponse response) {
        if (response == null) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        String modelName = response.getMetadata() == null ? null : response.getMetadata().getModel();
        Generation result = response.getResult();
        if (result == null || result.getOutput() == null) {
            // Tin rỗng: mô hình kết thúc mà không viết khối nội dung nào (hay xảy ra ngay sau lời gọi suggest_link).
            // Không phải lỗi: token đã tốn, và chữ viết cùng lời gọi liên kết ở vòng trước vẫn là câu trả lời. Lý do dừng
            // là EMPTY, không bịa end_turn: lượt này không được đệm
            log.debug("Mô hình kết thúc bằng tin không có nội dung");
            return new Step(new AssistantMessage(""), usageOf(response), EMPTY, modelName);
        }
        String finish = result.getMetadata() == null ? null : result.getMetadata().getFinishReason();
        String stopReason = finish == null ? null : finish.toLowerCase(Locale.ROOT);
        // Chỉ suy nghĩ mà không viết gì cũng là tin rỗng (lượt không được đệm); bị cắt vì max_tokens thì giữ lý do đó
        if (END_TURN.equals(stopReason) && ThinkingReplay.only(result.getOutput())) {
            stopReason = EMPTY;
        }
        return new Step(result.getOutput(), usageOf(response), stopReason, modelName);
    }

    private static ToolResponseMessage runTools(List<AssistantMessage.ToolCall> calls, Map<String, ToolCallback> byName) {
        List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
        for (AssistantMessage.ToolCall call : calls) {
            responses.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(),
                    execute(call, byName.get(call.name()))));
        }
        return ToolResponseMessage.builder().responses(responses).build();
    }

    private static String execute(AssistantMessage.ToolCall call, ToolCallback tool) {
        if (tool == null) {
            // Công cụ ngoài phạm vi của người hỏi: không ghi tên do mô hình viết vào log
            log.warn("Mô hình gọi một công cụ không có trong phạm vi của lượt");
            return error(TOOL_FAILED);
        }
        try {
            String result = tool.call(StringUtils.hasText(call.arguments()) ? call.arguments() : "{}");
            return result == null ? "{}" : result;
        } catch (RuntimeException e) {
            AppException app = appExceptionIn(e);
            if (app != null) {
                return error(app.getErrorCode().name());
            }
            log.warn("Công cụ {} của trợ lý lỗi: {}", call.name(), e.getClass().getSimpleName());
            return error(TOOL_FAILED);
        }
    }

    /** Công cụ dựng từ {@code @Tool} bọc ngoại lệ trong {@code ToolExecutionException}: tìm mã nghiệp vụ trong chuỗi nguyên nhân. */
    private static AppException appExceptionIn(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof AppException app) {
                return app;
            }
            current = current.getCause();
        }
        return null;
    }

    private static String error(String code) {
        return ToolResults.error(code);
    }

    /** {@code getPromptTokens()} của Spring AI đã gồm token đọc và ghi bộ đệm. */
    private static TokenUsage usageOf(ChatResponse response) {
        Usage usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
        if (usage == null) {
            return TokenUsage.ZERO;
        }
        log.debug("Token của lần gọi mô hình: vào {}, ra {}, đọc bộ đệm {}, ghi bộ đệm {}", usage.getPromptTokens(),
                usage.getCompletionTokens(), usage.getCacheReadInputTokens(), usage.getCacheWriteInputTokens());
        return new TokenUsage(orZero(usage.getPromptTokens()), orZero(usage.getCompletionTokens()));
    }

    private static int orZero(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }

    private record Step(AssistantMessage output, TokenUsage usage, String stopReason, String model) {
    }

    /**
     * Chữ của một vòng; {@code preamble}: viết cùng tin với lời gọi một công cụ khác công cụ liên kết;
     * {@code afterLinkedAnswer}: viết ngay sau vòng đã có chữ trả lời kèm liên kết thành công và chỉ gọi công cụ liên kết.
     */
    private record Said(String text, boolean preamble, boolean afterLinkedAnswer) {
    }
}
