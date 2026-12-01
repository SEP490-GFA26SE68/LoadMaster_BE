package fu.se184491.loadmaster_be.service.assistant.loop;

import com.anthropic.core.JsonValue;
import com.anthropic.core.http.Headers;
import com.anthropic.errors.BadRequestException;
import com.anthropic.models.messages.OutputConfig;
import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.model.TokenUsage;
import fu.se184491.loadmaster_be.service.assistant.support.FakeChatModel;
import fu.se184491.loadmaster_be.service.assistant.support.FakeTool;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Vòng gọi công cụ với mô hình và công cụ giả: không gọi mạng. */
class AssistantLoopTest {

    private static final Instant T0 = Instant.parse("2026-11-20T03:00:00Z");
    private static final String TRIP = "{\"tripCode\":\"TRIP-2026-0914\",\"status\":\"PLANNED\"}";

    private final AssistantProperties properties = new AssistantProperties();
    private final MutableClock clock = new MutableClock(T0);
    private final AssistantLoop loop = new AssistantLoop(properties, clock);
    private final FakeChatModel model = new FakeChatModel();
    private final TokenMeter meter = new TokenMeter();

    private static Prompt prompt() {
        return new Prompt(List.of(new SystemMessage("Bạn là Lumo."), new UserMessage("Chuyến TRIP-2026-0914 thế nào?")));
    }

    /** Mức suy nghĩ riêng của lượt thay mức của mô hình ở mọi vòng; trống thì giữ mức của mô hình. */
    @Test
    void theEffortOfTheTurnReplacesTheModelsOwnInEveryRoundAndABlankOneKeepsIt() {
        model.toolCall("get_trip", "{}", 1, 1).reply("Xong.", 1, 1).reply("Xong.", 1, 1).reply("Xong.", 1, 1);
        List<ToolCallback> tools = List.of(FakeTool.returning("get_trip", TRIP));

        loop.run(model, prompt(), tools, "vi", meter, " Medium ");
        loop.run(model, prompt(), tools, "vi", meter, "  ");
        loop.run(model, prompt(), tools, "vi", meter);

        List<Optional<OutputConfig.Effort>> efforts = model.prompts().stream()
                .map(sent -> (AnthropicChatOptions) sent.getOptions())
                .map(options -> options.getOutputConfig() == null ? Optional.<OutputConfig.Effort>empty()
                        : options.getOutputConfig().effort())
                .toList();
        assertThat(efforts).containsExactly(Optional.of(OutputConfig.Effort.MEDIUM), Optional.of(OutputConfig.Effort.MEDIUM),
                Optional.empty(), Optional.empty());
    }

    private LoopResult run(List<ToolCallback> tools) {
        return loop.run(model, prompt(), tools, "vi", meter);
    }

    private static AnthropicChatOptions options(Prompt prompt) {
        return (AnthropicChatOptions) prompt.getOptions();
    }

    private static ToolResponseMessage.ToolResponse lastToolResponse(Prompt prompt) {
        List<Message> history = prompt.getInstructions();
        ToolResponseMessage message = (ToolResponseMessage) history.get(history.size() - 1);
        assertThat(message.getResponses()).hasSize(1);
        return message.getResponses().get(0);
    }

    @Test
    void answerWrittenWithALinkIsKeptAndTheLinkEchoAfterItIsDropped() {
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"ADDED\"}");
        model.textThenToolCall("Gói Pro giá 3.500.000 đ mỗi tháng.", "suggest_link", "{\"target\":\"PRICING\"}", 1000, 40)
                .textThenToolCall("  ", "suggest_link", "{\"target\":\"PRICING\"}", 1000, 5)
                .reply("Bạn xem thêm ở Bảng giá.", 1100, 20);

        LoopResult result = run(List.of(link));

        assertThat(result.text()).isEqualTo("Gói Pro giá 3.500.000 đ mỗi tháng.");
        assertThat(link.calls()).hasSize(2);
    }

    @Test
    void textWrittenAfterALinkRoundWithoutAnAnswerIsKept() {
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"ADDED\"}");
        model.textThenToolCall("", "suggest_link", "{\"target\":\"PRICING\"}", 1000, 5)
                .reply("Gói Pro giá 3.500.000 đ mỗi tháng.", 1100, 20);

        assertThat(run(List.of(link)).text()).isEqualTo("Gói Pro giá 3.500.000 đ mỗi tháng.");
    }

    @Test
    void answerWrittenWithASuccessfulOpenPageIsKeptAndTheEchoAfterItIsDropped() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"OPENING\",\"label\":\"Chuyến hàng\"}");
        model.textThenToolCall("Mình đang mở màn Chuyến hàng cho bạn.", "open_page", "{\"target\":\"TRIPS\"}", 1000, 40)
                .textThenToolCall("  ", "open_page", "{\"target\":\"TRIPS\"}", 1000, 5)
                .reply("Màn Chuyến hàng đã mở, bạn xem nhé.", 1100, 20);

        LoopResult result = run(List.of(open));

        assertThat(result.text()).isEqualTo("Mình đang mở màn Chuyến hàng cho bạn.");
        assertThat(open.calls()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_AVAILABLE", "LIMIT_REACHED"})
    void textBesideAFailedOpenPageIsNeverShownSoOnlyTheCorrectedTextIsTheAnswer(String status) {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"" + status + "\"}");
        model.textThenToolCall("Mình đang mở màn Bảng lương.", "open_page", "{\"target\":\"PAYROLL\"}", 1000, 40)
                .reply("Màn Bảng lương không mở được với tài khoản của bạn.", 1100, 20);

        LoopResult result = run(List.of(open));

        assertThat(result.text()).isEqualTo("Màn Bảng lương không mở được với tài khoản của bạn.");
        assertThat(open.calls()).hasSize(1);
    }

    /** ALREADY_OPEN không phải lời hứa sai: họ đã ở đúng màn, chữ viết kèm (hướng dẫn) vẫn là câu trả lời. */
    @Test
    void textBesideAnOpenPageThatIsAlreadyOpenStaysAnAnswerAndTheNextRoundIsKeptToo() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"ALREADY_OPEN\",\"label\":\"Thiết lập tối ưu\"}");
        model.textThenToolCall("Để chạy tối ưu bạn bấm nút Chạy ở cuối màn thiết lập.", "open_page",
                        "{\"target\":\"OPTIMIZATION_SETUP\"}", 1000, 40)
                .reply("Bạn đang ở đúng màn đó.", 1100, 20);

        LoopResult result = run(List.of(open));

        assertThat(result.text())
                .isEqualTo("Để chạy tối ưu bạn bấm nút Chạy ở cuối màn thiết lập.\n\nBạn đang ở đúng màn đó.");
        assertThat(open.calls()).hasSize(1);
    }

    @Test
    void emptyLastMessageAfterAnAlreadyOpenOpenPageStillReturnsTheFirstText() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"ALREADY_OPEN\",\"label\":\"Thiết lập tối ưu\"}");
        model.textThenToolCall("Để chạy tối ưu bạn bấm nút Chạy ở cuối màn thiết lập.", "open_page",
                        "{\"target\":\"OPTIMIZATION_SETUP\"}", 900, 40)
                .emptyReply(950, 2);

        LoopResult result = run(List.of(open));

        assertThat(result.text()).isEqualTo("Để chạy tối ưu bạn bấm nút Chạy ở cuối màn thiết lập.");
        assertThat(result.stopReason()).isEqualTo("empty");
    }

    @Test
    void alreadyOpenOpenPageAfterALinkedAnswerStillDropsTheEchoOfThatAnswerLikeAFailedLink() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"ALREADY_OPEN\",\"label\":\"Chuyến hàng\"}");
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"ADDED\",\"label\":\"Bảng giá\"}");
        model.textThenToolCall("Gói Pro giá 3.500.000 đ mỗi tháng.", "suggest_link", "{\"target\":\"PRICING\"}", 1000, 40)
                .textThenToolCall("", "open_page", "{\"target\":\"TRIPS\"}", 1000, 5)
                .reply("Bạn xem thêm ở Bảng giá.", 1100, 20);

        assertThat(run(List.of(open, link)).text()).isEqualTo("Gói Pro giá 3.500.000 đ mỗi tháng.");
    }

    /** Mở màn thành công rồi một lần mở khác bị từ chối (không viết gì): lời đính chính của vòng sau phải tới người dùng. */
    @Test
    void textBesideASuccessfulOpenPageAndThenASilentLimitReachedKeepsTheCorrectionToo() {
        FakeTool open = FakeTool.running("open_page", arguments -> arguments.contains("TRIPS")
                ? "{\"status\":\"OPENING\",\"label\":\"Chuyến hàng\"}" : "{\"status\":\"LIMIT_REACHED\"}");
        model.textThenToolCall("Mình đang mở màn Chuyến hàng.", "open_page", "{\"target\":\"TRIPS\"}", 1000, 40)
                .toolCall("open_page", "{\"target\":\"FLEET\"}", 1000, 5)
                .reply("Mỗi lần mình chỉ mở được một màn, bạn bấm vào liên kết Đội xe nhé.", 1100, 20);

        LoopResult result = run(List.of(open));

        assertThat(result.text()).isEqualTo("Mình đang mở màn Chuyến hàng.\n\n"
                + "Mỗi lần mình chỉ mở được một màn, bạn bấm vào liên kết Đội xe nhé.");
        assertThat(open.calls()).hasSize(2);
    }

    @Test
    void textBesideASuccessfulLinkAndThenASilentNotAvailableOpenPageKeepsTheCorrectionToo() {
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"ADDED\",\"label\":\"Bảng giá\"}");
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"NOT_AVAILABLE\"}");
        model.textThenToolCall("Gói Pro giá 3.500.000 đ mỗi tháng.", "suggest_link", "{\"target\":\"PRICING\"}", 1000, 40)
                .toolCall("open_page", "{\"target\":\"PAYROLL\"}", 1000, 5)
                .reply("Màn Bảng lương mình không mở được với tài khoản của bạn.", 1100, 20);

        assertThat(run(List.of(link, open)).text()).isEqualTo("Gói Pro giá 3.500.000 đ mỗi tháng.\n\n"
                + "Màn Bảng lương mình không mở được với tài khoản của bạn.");
    }

    @Test
    void textBesideAnOpenPageThatErroredIsNeverShown() {
        FakeTool broken = FakeTool.running("open_page", arguments -> {
            throw new IllegalStateException("hỏng");
        });
        model.textThenToolCall("Mình đang mở màn Chuyến hàng.", "open_page", "{\"target\":\"TRIPS\"}", 1000, 40)
                .reply("Mình chưa mở được màn đó lúc này.", 1100, 20);

        assertThat(run(List.of(broken)).text()).isEqualTo("Mình chưa mở được màn đó lúc này.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_AVAILABLE", "LIMIT_REACHED", "ALREADY_OPEN"})
    void textBesideAFailedSuggestLinkIsAnAnswerAndTheTextAfterItIsKeptToo(String status) {
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"" + status + "\"}");
        model.textThenToolCall("Màn Chuyến hàng liệt kê các chuyến của công ty bạn.", "suggest_link",
                        "{\"target\":\"TRIPS\"}", 1000, 40)
                .reply("Bạn đang ở đúng màn này.", 1100, 20);

        LoopResult result = run(List.of(link));

        assertThat(result.text())
                .isEqualTo("Màn Chuyến hàng liệt kê các chuyến của công ty bạn.\n\nBạn đang ở đúng màn này.");
        assertThat(link.calls()).hasSize(1);
    }

    @Test
    void textBesideASuggestLinkThatErroredIsAnAnswer() {
        FakeTool broken = FakeTool.running("suggest_link", arguments -> {
            throw new IllegalStateException("hỏng");
        });
        model.textThenToolCall("Màn Chuyến hàng liệt kê các chuyến.", "suggest_link", "{\"target\":\"TRIPS\"}", 1000, 40)
                .reply("Mình chưa gắn được liên kết lúc này.", 1100, 20);

        assertThat(run(List.of(broken)).text())
                .isEqualTo("Màn Chuyến hàng liệt kê các chuyến.\n\nMình chưa gắn được liên kết lúc này.");
    }

    @Test
    void emptyLastMessageAfterAFailedSuggestLinkStillReturnsItsText() {
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"LIMIT_REACHED\"}");
        model.textThenToolCall("Màn Đội xe quản lý xe và loại xe của công ty.", "suggest_link",
                        "{\"target\":\"FLEET\"}", 900, 40)
                .emptyReply(950, 2);

        LoopResult result = run(List.of(link));

        assertThat(result.text()).isEqualTo("Màn Đội xe quản lý xe và loại xe của công ty.");
        assertThat(result.stopReason()).isEqualTo("empty");
    }

    @Test
    void failedSuggestLinkAfterALinkedAnswerStillDropsTheEchoOfThatAnswer() {
        FakeTool link = FakeTool.running("suggest_link", arguments -> arguments.contains("PRICING")
                ? "{\"status\":\"ADDED\",\"label\":\"Bảng giá\"}" : "{\"status\":\"NOT_AVAILABLE\"}");
        model.textThenToolCall("Gói Pro giá 3.500.000 đ mỗi tháng.", "suggest_link", "{\"target\":\"PRICING\"}", 1000, 40)
                .textThenToolCall("", "suggest_link", "{\"target\":\"TRIPS\"}", 1000, 5)
                .reply("Bạn xem thêm ở Bảng giá.", 1100, 20);

        assertThat(run(List.of(link)).text()).isEqualTo("Gói Pro giá 3.500.000 đ mỗi tháng.");
    }

    @Test
    void failedOpenFollowedByASuccessfulLinkKeepsOnlyTheTextBesideTheSuccessfulOne() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"NOT_AVAILABLE\"}");
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"ADDED\",\"label\":\"Hồ sơ cá nhân\"}");
        model.textThenToolCall("Mình đang mở màn Bảng lương.", "open_page", "{\"target\":\"PAYROLL\"}", 1000, 40)
                .textThenToolCall("Bạn không mở được Bảng lương; hồ sơ của bạn ở liên kết dưới.", "suggest_link",
                        "{\"target\":\"PROFILE\"}", 1100, 30)
                .reply("Bạn mở Hồ sơ cá nhân ở liên kết bên dưới nhé.", 1200, 20);

        assertThat(run(List.of(open, link)).text())
                .isEqualTo("Bạn không mở được Bảng lương; hồ sơ của bạn ở liên kết dưới.");
    }

    @Test
    void emptyLastMessageAfterAFailedOpenIsBlankNotTheFalseOpeningSentence() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"NOT_AVAILABLE\"}");
        model.textThenToolCall("Mình đang mở màn Bảng lương.", "open_page", "{\"target\":\"PAYROLL\"}", 900, 40)
                .emptyReply(950, 2);

        LoopResult result = run(List.of(open));

        assertThat(result.text()).isEmpty();
        assertThat(result.stopReason()).isEqualTo("empty");
        assertThat(meter.total()).isEqualTo(new TokenUsage(1850, 42));
    }

    @Test
    void blankRealMessageAfterAFailedOpenIsBlankToo() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"NOT_AVAILABLE\"}");
        model.textThenToolCall("Mình đang mở màn Bảng lương.", "open_page", "{\"target\":\"PAYROLL\"}", 900, 40)
                .reply("", 950, 2);

        LoopResult result = run(List.of(open));

        assertThat(result.text()).isEmpty();
        assertThat(result.stopReason()).isEqualTo("end_turn");
    }

    @Test
    void emptyLastMessageAfterASuccessfulOpenKeepsTheText() {
        FakeTool open = FakeTool.returning("open_page", "{\"status\":\"OPENING\",\"label\":\"Chuyến hàng\"}");
        model.textThenToolCall("Mình đang mở màn Chuyến hàng.", "open_page", "{\"target\":\"TRIPS\"}", 900, 40)
                .emptyReply(950, 2);

        LoopResult result = run(List.of(open));

        assertThat(result.text()).isEqualTo("Mình đang mở màn Chuyến hàng.");
        assertThat(result.stopReason()).isEqualTo("empty");
    }

    @Test
    void preambleBeforeALookupToolIsDroppedWhenALaterRoundAnswers() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"ADDED\"}");
        model.textThenToolCall("Mình sẽ tra chi tiết chuyến.", "get_trip", "{\"tripCode\":\"TRIP-2026-0914\"}", 1000, 40)
                .textThenToolCall("Chuyến đã lập kế hoạch.", "suggest_link", "{\"target\":\"TRIP\"}", 1100, 20)
                .reply("Bạn mở chuyến ở liên kết bên dưới.", 1200, 10);

        assertThat(run(List.of(getTrip, link)).text()).isEqualTo("Chuyến đã lập kế hoạch.");
    }

    @Test
    void textOfToolRoundsSurvivesTheForcedLastRound() {
        properties.setMaxToolRounds(1);
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.textThenToolCall("Chuyến đã lập kế hoạch.", "get_trip", "{\"tripCode\":\"TRIP-2026-0914\"}", 1000, 40)
                .reply("", 1100, 0);

        assertThat(run(List.of(getTrip)).text()).isEqualTo("Chuyến đã lập kế hoạch.");
    }

    @Test
    void emptyLastMessageKeepsTheAnswerAlreadyWritten() {
        FakeTool link = FakeTool.returning("suggest_link", "{\"status\":\"ADDED\"}");
        model.textThenToolCall("Kho có 1 chuyến cần soạn.", "suggest_link", "{}", 900, 80)
                .emptyReply(950, 2);

        LoopResult result = run(List.of(link));

        assertThat(result.text()).isEqualTo("Kho có 1 chuyến cần soạn.");
        assertThat(result.usage()).isEqualTo(new TokenUsage(1850, 82));
        assertThat(meter.total()).isEqualTo(new TokenUsage(1850, 82));
        assertThat(result.stopReason()).isEqualTo("empty");
        assertThat(model.calls()).isEqualTo(2);
    }

    @Test
    void emptyMessageAfterALookupPreambleIsBlank() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.textThenToolCall("Để mình xem.", "get_trip", "{}", 900, 30)
                .emptyReply(950, 2);

        LoopResult result = run(List.of(getTrip));

        assertThat(result.text()).isEmpty();
        assertThat(result.stopReason()).isEqualTo("empty");
        assertThat(meter.total()).isEqualTo(new TokenUsage(1850, 32));
    }

    @Test
    void blankMessageFromARealGenerationStillKeepsThePreambleBeforeIt() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.textThenToolCall("Để mình xem.", "get_trip", "{}", 900, 30)
                .reply("", 950, 2);

        LoopResult result = run(List.of(getTrip));

        assertThat(result.text()).isEqualTo("Để mình xem.");
        assertThat(result.stopReason()).isEqualTo("end_turn");
    }

    @Test
    void emptyMessageWithNothingWrittenIsBlank() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.toolCall("get_trip", "{}", 900, 30)
                .emptyReply(950, 2);

        LoopResult result = run(List.of(getTrip));

        assertThat(result.text()).isEmpty();
        assertThat(result.stopReason()).isEqualTo("empty");
        assertThat(meter.total()).isEqualTo(new TokenUsage(1850, 32));
    }

    @Test
    void nullResponseIsStillUnavailable() {
        ChatModel returningNull = prompt -> null;

        assertThatThrownBy(() -> loop.run(returningNull, prompt(), List.of(), "vi", meter))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
    }

    @Test
    void toolRunsOnceAndTheSecondRoundAnswersWithBothRoundsCounted() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.toolCall("get_trip", "{\"tripCode\":\"TRIP-2026-0914\"}", 1000, 40)
                .reply("Chuyến TRIP-2026-0914 đã lập kế hoạch.", 1100, 20);

        LoopResult result = run(List.of(getTrip));

        assertThat(getTrip.calls()).containsExactly("{\"tripCode\":\"TRIP-2026-0914\"}");
        assertThat(result.text()).isEqualTo("Chuyến TRIP-2026-0914 đã lập kế hoạch.");
        assertThat(result.stopReason()).isEqualTo("end_turn");
        assertThat(result.usage()).isEqualTo(new TokenUsage(2100, 60));
        assertThat(meter.total()).isEqualTo(new TokenUsage(2100, 60));
        assertThat(model.calls()).isEqualTo(2);

        // Lượt hai mang theo lời gọi công cụ và kết quả nguyên dạng
        Prompt second = model.prompts().get(1);
        List<Message> history = second.getInstructions();
        assertThat(history).hasSize(4);
        assertThat(((AssistantMessage) history.get(2)).getToolCalls()).singleElement()
                .satisfies(call -> assertThat(call.name()).isEqualTo("get_trip"));
        ToolResponseMessage.ToolResponse response = lastToolResponse(second);
        assertThat(response.id()).isEqualTo("toolu_0");
        assertThat(response.name()).isEqualTo("get_trip");
        assertThat(response.responseData()).isEqualTo(TRIP);
    }

    @Test
    void everyRoundKeepsTheModelDefaultsAndDisablesParallelToolUse() {
        model.toolCall("get_trip", "{}", 10, 1).reply("Xong.", 10, 1);

        run(List.of(FakeTool.returning("get_trip", TRIP)));

        for (Prompt prompt : model.prompts()) {
            AnthropicChatOptions options = options(prompt);
            assertThat(options.getModel()).isEqualTo(FakeChatModel.MODEL);
            assertThat(options.getMaxTokens()).isEqualTo(FakeChatModel.MAX_TOKENS);
            assertThat(options.getThinking().isAdaptive()).isTrue();
            assertThat(options.getDisableParallelToolUse()).isTrue();
            assertThat(options.getToolCallbacks()).extracting(tool -> tool.getToolDefinition().name())
                    .containsExactly("get_trip");
            assertThat(options.getToolChoice()).isNull();
        }
    }

    @Test
    void modelAskingForToolsForeverStopsAfterFiveRoundsAndTheSixthCallCannotUseTools() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.toolCallAlways("get_trip", "{}", 100, 10);

        LoopResult result = run(List.of(getTrip));

        assertThat(getTrip.calls()).hasSize(5);
        assertThat(model.calls()).isEqualTo(6);
        for (int round = 0; round < 5; round++) {
            assertThat(options(model.prompts().get(round)).getToolChoice()).isNull();
        }
        // Lịch sử đã có tool_use nên vẫn khai công cụ, nhưng cấm gọi
        AnthropicChatOptions last = options(model.prompts().get(5));
        assertThat(last.getToolChoice().isNone()).isTrue();
        assertThat(last.getToolCallbacks()).hasSize(1);
        // Mô hình vẫn đòi công cụ ở lượt cuối: không chạy, không có chữ
        assertThat(result.text()).isEmpty();
        assertThat(result.usage()).isEqualTo(new TokenUsage(600, 60));
    }

    @Test
    void toolFailureBecomesAnErrorCodeAndTheLoopGoesOnWithoutLeakingTheMessage() {
        FakeTool broken = FakeTool.running("get_trip", arguments -> {
            throw new IllegalStateException("password=hunter2 at db.internal:5432");
        });
        model.toolCall("get_trip", "{}", 10, 1).reply("Mình chưa đọc được chuyến này.", 10, 1);

        LoopResult result = run(List.of(broken));

        String data = lastToolResponse(model.prompts().get(1)).responseData();
        assertThat(data).isEqualTo("{\"error\":\"TOOL_FAILED\"}");
        assertThat(result.text()).isEqualTo("Mình chưa đọc được chuyến này.");
    }

    @Test
    void appExceptionFromAToolIsReturnedAsItsCodeEvenWhenWrapped() {
        FakeTool direct = FakeTool.running("get_trip", arguments -> {
            throw new AppException(ErrorCode.TRIP_NOT_FOUND);
        });
        FakeTool wrapped = FakeTool.running("list_trips", arguments -> {
            throw new ToolExecutionException(ToolDefinition.builder().name("list_trips").description("d")
                    .inputSchema("{}").build(), new AppException(ErrorCode.INVALID_INPUT));
        });
        model.toolCall("get_trip", "{}", 10, 1).toolCall("list_trips", "{}", 10, 1).reply("Không thấy.", 10, 1);

        run(List.of(direct, wrapped));

        assertThat(lastToolResponse(model.prompts().get(1)).responseData()).isEqualTo("{\"error\":\"TRIP_NOT_FOUND\"}");
        assertThat(lastToolResponse(model.prompts().get(2)).responseData()).isEqualTo("{\"error\":\"INVALID_INPUT\"}");
    }

    @Test
    void toolOutsideTheScopeIsNotRun() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.toolCall("get_company_credits", "{}", 10, 1).reply("Mình không xem được mục đó.", 10, 1);

        LoopResult result = run(List.of(getTrip));

        assertThat(getTrip.calls()).isEmpty();
        assertThat(lastToolResponse(model.prompts().get(1)).responseData()).isEqualTo("{\"error\":\"TOOL_FAILED\"}");
        assertThat(result.text()).isEqualTo("Mình không xem được mục đó.");
    }

    @Test
    void toolCallCutOffByMaxTokensIsNotRun() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.toolCall("get_trip", "{\"tripCode\":\"TRIP-20", "max_tokens", 10, 800);

        LoopResult result = run(List.of(getTrip));

        assertThat(getTrip.calls()).isEmpty();
        assertThat(model.calls()).isEqualTo(1);
        assertThat(result.stopReason()).isEqualTo("max_tokens");
        assertThat(result.text()).isEmpty();
    }

    @Test
    void turnPastTheTimeoutStartsNoNewRoundButKeepsTheTokensSpent() {
        FakeTool slow = FakeTool.running("get_trip", arguments -> {
            clock.set(T0.plusSeconds(properties.getTurnTimeoutSeconds() + 1L));
            return TRIP;
        });
        model.toolCall("get_trip", "{}", 1000, 40).reply("Không bao giờ tới.", 10, 1);

        assertThatThrownBy(() -> run(List.of(slow)))
                .isInstanceOf(AppException.class)
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(model.calls()).isEqualTo(1);
        assertThat(meter.total()).isEqualTo(new TokenUsage(1000, 40));
    }

    @Test
    void modelFailureInALaterRoundIsUnavailableAndEarlierTokensStayCounted() {
        model.toolCall("get_trip", "{}", 500, 20).fail(new RuntimeException("connect timed out"));

        assertThatThrownBy(() -> run(List.of(FakeTool.returning("get_trip", TRIP))))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(meter.total()).isEqualTo(new TokenUsage(500, 20));
    }

    @Test
    void refusalAfterAToolRoundReturnsTheFixedRefusal() {
        model.toolCall("get_trip", "{}", 10, 1).reply("", "refusal", 10, 1);

        LoopResult result = run(List.of(FakeTool.returning("get_trip", TRIP)));

        assertThat(result.stopReason()).isEqualTo("refusal");
        assertThat(result.text()).isEqualTo(AssistantLoop.REFUSAL_VI);
    }

    /**
     * Spring AI gửi lại một tin theo thứ tự chữ, suy nghĩ, gọi công cụ, còn mô hình sinh suy nghĩ trước: API trả 400 vì
     * khối suy nghĩ gắn với những gì đứng trước nó. Vì vậy tin có suy nghĩ và chữ được tách làm hai.
     */
    @Test
    void thinkingWithTextAndAToolCallIsSentBackWithTheThinkingFirst() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.thinkingThenToolCall("Để mình xem.", "get_trip", "{}", 900, 60).reply("Chuyến đang chờ duyệt.", 950, 20);

        LoopResult result = run(List.of(getTrip));

        List<Message> history = model.prompts().get(1).getInstructions();
        assertThat(history).hasSize(5);
        AssistantMessage thinking = (AssistantMessage) history.get(2);
        assertThat(thinking.getText()).isEmpty();
        assertThat(thinking.getToolCalls()).isEmpty();
        assertThat(thinking.getMetadata()).containsAllEntriesOf(FakeChatModel.THINKING);
        AssistantMessage said = (AssistantMessage) history.get(3);
        assertThat(said.getText()).isEqualTo("Để mình xem.");
        assertThat(said.getToolCalls()).extracting(AssistantMessage.ToolCall::name).containsExactly("get_trip");
        assertThat(said.getMetadata()).doesNotContainKey(ThinkingReplay.THINKING);
        assertThat(history.get(4)).isInstanceOf(ToolResponseMessage.class);
        assertThat(result.text()).isEqualTo("Chuyến đang chờ duyệt.");
    }

    @Test
    void thinkingWithOnlyAToolCallIsSentBackAsOneMessage() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.thinkingThenToolCall("", "get_trip", "{}", 900, 60).reply("Chuyến đang chờ duyệt.", 950, 20);

        run(List.of(getTrip));

        List<Message> history = model.prompts().get(1).getInstructions();
        assertThat(history).hasSize(4);
        AssistantMessage sent = (AssistantMessage) history.get(2);
        assertThat(sent.getToolCalls()).hasSize(1);
        assertThat(sent.getMetadata()).containsAllEntriesOf(FakeChatModel.THINKING);
    }

    /** Khoá này là của riêng Spring AI: đổi tên khi nâng cấp thì khối suy nghĩ không còn được tách, test phải đỏ. */
    @Test
    void thinkingIsReadFromTheKeySpringAiWritesItTo() throws ReflectiveOperationException {
        Field key = AnthropicChatModel.class.getDeclaredField("ANTHROPIC_THINKING_CONTENTS_PROPERTY");
        key.setAccessible(true);

        assertThat(key.get(null)).isEqualTo(ThinkingReplay.THINKING);
    }

    @Test
    void lastMessageWithOnlyThinkingIsEmptyAndThePreambleIsNotTheAnswer() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.textThenToolCall("Để mình xem.", "get_trip", "{}", 900, 30).thinkingOnly("end_turn", 950, 40);

        LoopResult result = run(List.of(getTrip));

        assertThat(result.text()).isEmpty();
        assertThat(result.stopReason()).isEqualTo("empty");
        assertThat(meter.total()).isEqualTo(new TokenUsage(1850, 70));
    }

    @Test
    void thinkingCutOffByMaxTokensKeepsItsStopReasonAndThePreambleIsNotTheAnswer() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.textThenToolCall("Để mình xem.", "get_trip", "{}", 900, 30).thinkingOnly("max_tokens", 950, 3000);

        LoopResult result = run(List.of(getTrip));

        assertThat(result.text()).isEmpty();
        assertThat(result.stopReason()).isEqualTo("max_tokens");
    }

    @Test
    void thinkingTheApiRejectsIsLeftOutAndTheRoundIsTriedOnceMore() {
        FakeTool getTrip = FakeTool.returning("get_trip", TRIP);
        model.thinkingThenToolCall("Để mình xem.", "get_trip", "{}", 900, 60).fail(badRequest())
                .reply("Chuyến đang chờ duyệt.", 950, 20);

        LoopResult result = run(List.of(getTrip));

        assertThat(result.text()).isEqualTo("Chuyến đang chờ duyệt.");
        assertThat(getTrip.calls()).hasSize(1);
        assertThat(model.calls()).isEqualTo(3);
        List<Message> history = model.prompts().get(2).getInstructions();
        assertThat(history).hasSize(4).noneMatch(message -> message.getMetadata().containsKey(ThinkingReplay.THINKING));
        AssistantMessage said = (AssistantMessage) history.get(2);
        assertThat(said.getText()).isEqualTo("Để mình xem.");
        assertThat(said.getToolCalls()).hasSize(1);
        assertThat(meter.total()).isEqualTo(new TokenUsage(1850, 80));
    }

    @Test
    void aSecondRejectionIsUnavailable() {
        model.thinkingThenToolCall("", "get_trip", "{}", 900, 60).fail(badRequest()).fail(badRequest());

        assertThatThrownBy(() -> run(List.of(FakeTool.returning("get_trip", TRIP))))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(model.calls()).isEqualTo(3);
    }

    @Test
    void badRequestWithoutThinkingInTheHistoryIsNotTriedAgain() {
        model.toolCall("get_trip", "{}", 500, 20).fail(badRequest());

        assertThatThrownBy(() -> run(List.of(FakeTool.returning("get_trip", TRIP))))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(model.calls()).isEqualTo(2);
    }

    @Test
    void otherFailuresWithThinkingInTheHistoryAreNotTriedAgain() {
        model.thinkingThenToolCall("", "get_trip", "{}", 900, 60).fail(new RuntimeException("connect timed out"));

        assertThatThrownBy(() -> run(List.of(FakeTool.returning("get_trip", TRIP))))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(model.calls()).isEqualTo(2);
    }

    private static RuntimeException badRequest() {
        return BadRequestException.builder().headers(Headers.builder().build()).body(JsonValue.from(Map.of())).build();
    }

    @Test
    void withoutToolsThePromptIsSentUnchanged() {
        model.reply("Xin chào", 1200, 30);
        Prompt prompt = prompt();

        LoopResult result = loop.run(model, prompt, List.of(), "vi", meter);

        assertThat(model.prompts()).containsExactly(prompt);
        assertThat(result.text()).isEqualTo("Xin chào");
        assertThat(meter.total()).isEqualTo(new TokenUsage(1200, 30));
    }

    /** Khung ghi lại số lần vào; {@code inside} đúng khi một lần gọi mô hình đang chạy bên trong nó. */
    private static final class RecordingScope extends ModelCallScope {
        private int entered;
        private boolean inside;

        RecordingScope() {
            super(null);
        }

        @Override
        public <T> T call(Supplier<T> modelCall) {
            entered++;
            inside = true;
            try {
                return modelCall.get();
            } finally {
                inside = false;
            }
        }
    }

    /** Mô hình giả đếm số lần được gọi ngoài khung. */
    private static final class ModelThatMustBeCalledInside implements ChatModel {
        private final FakeChatModel delegate;
        private final RecordingScope scope;
        private int outside;

        ModelThatMustBeCalledInside(FakeChatModel delegate, RecordingScope scope) {
            this.delegate = delegate;
            this.scope = scope;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            if (!scope.inside) {
                outside++;
            }
            return delegate.call(prompt);
        }

        @Override
        public ChatOptions getOptions() {
            return delegate.getOptions();
        }
    }

    @Test
    void everyToolRoundAndTheFinalCallRunInsideTheModelCallScope() {
        RecordingScope scope = new RecordingScope();
        ModelThatMustBeCalledInside guarded = new ModelThatMustBeCalledInside(model, scope);
        model.toolCall("get_trip", "{}", 900, 60).toolCall("get_trip", "{}", 950, 40)
                .reply("Chuyến đang chờ duyệt.", 1000, 20);

        LoopResult result = new AssistantLoop(properties, clock, scope)
                .run(guarded, prompt(), List.of(FakeTool.returning("get_trip", TRIP)), "vi", meter);

        assertThat(result.text()).isEqualTo("Chuyến đang chờ duyệt.");
        assertThat(model.calls()).isEqualTo(3);
        assertThat(scope.entered).isEqualTo(3);
        assertThat(guarded.outside).isZero();
    }

    @Test
    void theRetryWithoutRejectedThinkingAndTheCallWithoutToolsAlsoRunInsideTheScope() {
        RecordingScope scope = new RecordingScope();
        ModelThatMustBeCalledInside guarded = new ModelThatMustBeCalledInside(model, scope);
        model.thinkingThenToolCall("Để mình xem.", "get_trip", "{}", 900, 60).fail(badRequest())
                .reply("Chuyến đang chờ duyệt.", 950, 20).reply("Xin chào", 1200, 30);
        AssistantLoop scoped = new AssistantLoop(properties, clock, scope);

        scoped.run(guarded, prompt(), List.of(FakeTool.returning("get_trip", TRIP)), "vi", meter);
        assertThat(scope.entered).as("vòng đầu, lần bị từ chối, lần gọi lại").isEqualTo(3);

        scoped.run(guarded, prompt(), List.of(), "vi", meter);
        assertThat(scope.entered).isEqualTo(4);
        assertThat(guarded.outside).isZero();
    }

    @Test
    void aModelFailureInsideTheScopeIsStillUnavailable() {
        RecordingScope scope = new RecordingScope();
        model.fail(new RuntimeException("connect timed out"));

        assertThatThrownBy(() -> new AssistantLoop(properties, clock, scope)
                .run(model, prompt(), List.of(FakeTool.returning("get_trip", TRIP)), "vi", meter))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(scope.inside).isFalse();
    }
}
