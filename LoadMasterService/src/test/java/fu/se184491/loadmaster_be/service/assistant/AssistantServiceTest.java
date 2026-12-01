package fu.se184491.loadmaster_be.service.assistant;

import org.springframework.ai.anthropic.AnthropicChatOptions;
import com.anthropic.models.messages.OutputConfig;
import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.AssistantMessageRole;
import fu.se184491.loadmaster_be.entity.assistant.AssistantConversation;
import fu.se184491.loadmaster_be.entity.assistant.AssistantMessage;
import fu.se184491.loadmaster_be.dto.request.assistant.CardOutcomeRequest;
import fu.se184491.loadmaster_be.dto.response.optimization.TripLoadPlansResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.assistant.AssistantConversationRepository;
import fu.se184491.loadmaster_be.service.assistant.card.ActionCards;
import fu.se184491.loadmaster_be.service.assistant.card.ApprovePlanCard;
import fu.se184491.loadmaster_be.service.assistant.tool.action.ProposeActionTool;
import fu.se184491.loadmaster_be.repository.assistant.AssistantMessageRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.entity.assistant.AssistantToolCall;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantBudget;
import fu.se184491.loadmaster_be.service.assistant.memory.CardState;
import fu.se184491.loadmaster_be.service.assistant.memory.ConversationMemory;
import fu.se184491.loadmaster_be.service.assistant.memory.ConversationMemoryStore;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantRateLimiter;
import fu.se184491.loadmaster_be.service.assistant.loop.AssistantLoop;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantAskCommand;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantCaller;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantPage;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantReply;
import fu.se184491.loadmaster_be.service.assistant.model.PageContext;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import fu.se184491.loadmaster_be.service.assistant.support.FakeChatModel;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolCallLog;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.assistant.tool.action.HandoffTool;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.model.Handoff;
import fu.se184491.loadmaster_be.constant.support.TicketCategory;
import fu.se184491.loadmaster_be.dto.request.support.CreateSupportTicketRequest;
import fu.se184491.loadmaster_be.dto.response.support.SupportTicketResponse;
import fu.se184491.loadmaster_be.service.support.SupportTicketService;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import fu.se184491.loadmaster_be.service.assistant.model.UiAction;
import fu.se184491.loadmaster_be.service.assistant.model.ViewerContext;
import fu.se184491.loadmaster_be.service.assistant.tool.action.ViewerActionTools;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.tool.data.DriverClaimsTool;
import fu.se184491.loadmaster_be.service.assistant.tool.data.RequirementsListTool;
import fu.se184491.loadmaster_be.dto.response.trip.TripClaimInboxResponse;
import fu.se184491.loadmaster_be.service.trip.TripClaimService;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.action.ProposeAssignTool;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import jakarta.persistence.EntityManager;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static fu.se184491.loadmaster_be.service.assistant.support.LinkTools.linkTool;
import static fu.se184491.loadmaster_be.service.assistant.support.LinkTools.openPageTool;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Một lượt hỏi không công cụ trên H2, với mô hình giả. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:assistant-repository;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
class AssistantServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-20T03:00:00Z");
    private static final String GUEST_KEY = "guest-key-0123456789";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LIST_REQUIREMENTS = "list_delivery_requirements";
    private static final String PROPOSE = "propose_assign_requirements";
    private static final String PROPOSE_BOTH = "{\"refs\":[\"R1\",\"R2\"],\"tripCode\":\"TRIP-1A2B3C4D-5E6\"}";
    /** Mã số chuyến của {@code cardTools()}: đủ lạ để không trùng chữ nào khác trong lời nhắn gửi mô hình. */
    private static final long CARD_TRIP_ID = 40914L;
    private static final String CARD_TRIP_NAME = "Chuyến Bình Dương sáng 30/11";
    private static final AssistantCaller DISPATCHER =
            new AssistantCaller(8L, 1L, UserRole.DISPATCHER, "Vận tải Long Bình", "Pro");

    @Autowired private AssistantConversationRepository conversations;
    @Autowired private AssistantMessageRepository messages;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private AssistantPromptBuilder promptBuilder;
    @Autowired private AssistantLoop loop;
    @Autowired private AssistantToolCallRepository toolCalls;
    @Autowired private AssistantToolRegistry registry;
    @Autowired private EntityManager entityManager;

    @MockitoBean private JwtDecoder jwtDecoder;

    private final FakeChatModel model = new FakeChatModel();
    private final AssistantProperties properties = new AssistantProperties();
    private final RecordingBudget budget = new RecordingBudget();
    private final List<String> rateKeys = new ArrayList<>();
    private final MutableClock clock = new MutableClock(T0);
    private final TripTools tripTools = new TripTools();

    @BeforeEach
    void enable() {
        properties.setEnabled(true);
    }

    private AssistantService service(ChatModel chatModel, AssistantTool... extra) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory(
                chatModel == null ? Map.<String, Object>of() : Map.<String, Object>of("assistantChatModel", chatModel));
        ObjectProvider<ChatModel> provider = beans.getBeanProvider(ChatModel.class);
        AssistantRateLimiter limiter = (key, limit) -> rateKeys.add(key + "@" + limit);
        List<AssistantTool> all = new ArrayList<>(List.of(tripTools));
        all.addAll(List.of(extra));
        AssistantToolRegistry tools = new AssistantToolRegistry(all, toolCalls, clock);
        return new AssistantService(provider, properties, limiter, budget, promptBuilder, loop, tools,
                conversations, messages, transactionManager, clock);
    }

    /** Như {@link #service}, nhưng có bộ nhận ra chuyến đang mở (hàm dựng đầy đủ; không đệm, không đếm). */
    private AssistantService serviceResolving(CurrentTripResolver currentTrips, AssistantTool... extra) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory(
                Map.<String, Object>of("assistantChatModel", model));
        AssistantRateLimiter limiter = (key, limit) -> rateKeys.add(key + "@" + limit);
        List<AssistantTool> all = new ArrayList<>(List.of(tripTools));
        all.addAll(List.of(extra));
        AssistantToolRegistry tools = new AssistantToolRegistry(all, toolCalls, clock);
        return new AssistantService(beans.getBeanProvider(ChatModel.class), properties, limiter, budget, promptBuilder,
                loop, tools, conversations, messages, transactionManager, clock, null, null, currentTrips);
    }

    /** Như {@link #service}, kèm trí nhớ thẻ của hội thoại (hàm dựng đầy đủ; không đệm, không đếm, không nhận ra chuyến). */
    private AssistantService serviceRemembering(ConversationMemory memory, AssistantTool... extra) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory(
                Map.<String, Object>of("assistantChatModel", model));
        AssistantRateLimiter limiter = (key, limit) -> rateKeys.add(key + "@" + limit);
        List<AssistantTool> all = new ArrayList<>(List.of(tripTools));
        all.addAll(List.of(extra));
        AssistantToolRegistry tools = new AssistantToolRegistry(all, toolCalls, clock);
        return new AssistantService(beans.getBeanProvider(ChatModel.class), properties, limiter, budget, promptBuilder,
                loop, tools, conversations, messages, transactionManager, clock, null, null, null, memory);
    }

    private static AssistantAskCommand guest(String conversationId, String message, String guestKey) {
        return new AssistantAskCommand(conversationId, message, "vi", new PageContext("/gioi-thieu", null), null,
                null, guestKey, "203.0.113.7", AssistantChannel.PUBLIC);
    }

    private static AssistantAskCommand user(AssistantCaller caller, String conversationId, String message) {
        return userAt("/chuyen", caller, conversationId, message);
    }

    private static AssistantAskCommand userAt(String path, AssistantCaller caller, String conversationId,
                                              String message) {
        return new AssistantAskCommand(conversationId, message, "vi", new PageContext(path, null), null,
                caller, null, "10.0.0.5", AssistantChannel.APP);
    }

    /** Lượt do ứng dụng khách khai mở được màn ({@code supports: ["open_page"]}). */
    private static AssistantAskCommand canOpenScreens(AssistantAskCommand command) {
        return command.withSupports(AssistantAskCommand.OPEN_PAGE);
    }

    /** Kết quả công cụ cuối cùng mà mô hình nhận ở một lần gọi. */
    private static String lastToolResult(Prompt prompt) {
        List<Message> history = prompt.getInstructions();
        return ((ToolResponseMessage) history.getLast()).getResponses().getFirst().responseData();
    }

    /**
     * Mọi chữ một lần gọi mô hình nhận: nội dung từng tin, tham số các lệnh gọi công cụ và kết quả công cụ (hai thứ
     * sau không nằm trong {@code getText()}).
     */
    private static String everythingSentTo(Prompt prompt) {
        StringBuilder all = new StringBuilder();
        for (Message message : prompt.getInstructions()) {
            if (message.getText() != null) {
                all.append(message.getText()).append('\n');
            }
            // Tên đầy đủ vì entity AssistantMessage của hệ thống trùng tên đơn giản
            if (message instanceof org.springframework.ai.chat.messages.AssistantMessage assistant) {
                assistant.getToolCalls().forEach(call ->
                        all.append(call.name()).append(' ').append(call.arguments()).append('\n'));
            }
            if (message instanceof ToolResponseMessage tool) {
                tool.getResponses().forEach(response ->
                        all.append(response.name()).append(' ').append(response.responseData()).append('\n'));
            }
        }
        return all.toString();
    }

    @Test
    void withoutModelBeanTheTurnIsUnavailableAndNothingIsWritten() {
        assertThatThrownBy(() -> service(null).ask(guest(null, "Xin chào", GUEST_KEY)))
                .isInstanceOf(AppException.class)
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);

        assertThat(conversations.count()).isZero();
        assertThat(messages.count()).isZero();
        assertThat(rateKeys).isEmpty();
    }

    @Test
    void withFlagOffTheModelIsNotCalled() {
        properties.setEnabled(false);
        model.reply("Xin chào", 10, 2);

        assertThatThrownBy(() -> service(model).ask(guest(null, "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(model.calls()).isZero();
    }

    @Test
    void messageLongerThanTheLimitIsRejectedBeforeTheModel() {
        assertThatThrownBy(() -> service(model).ask(guest(null, "a".repeat(1001), GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_MESSAGE_TOO_LONG);
        assertThat(model.calls()).isZero();
        assertThat(rateKeys).isEmpty();
    }

    @Test
    void limitCountsCharactersNotUtf16Units() {
        model.reply("Được.", 10, 2);

        // 1.000 ký tự tiếng Việt dựng sẵn: đúng giới hạn thì qua
        AssistantReply reply = service(model).ask(guest(null, "ộ".repeat(1000), GUEST_KEY));

        assertThat(reply.reply()).isEqualTo("Được.");
    }

    @Test
    void blankMessageIsInvalid() {
        assertThatThrownBy(() -> service(model).ask(guest(null, "   ", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
    }

    @Test
    void guestWithoutKeyIsInvalid() {
        assertThatThrownBy(() -> service(model).ask(guest(null, "Xin chào", " ")))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
    }

    @Test
    void answerIsSavedWithTokensAndCountedInTheBudget() {
        model.reply("Xin chào", 1200, 30);

        AssistantReply reply = service(model).ask(guest(null, "  Chào Lumo  ", GUEST_KEY));

        assertThat(reply.reply()).isEqualTo("Xin chào");
        assertThat(reply.conversationId()).matches("^c_[A-Za-z0-9_-]{22}$");
        assertThat(reply.usage().inputTokens()).isEqualTo(1200);
        assertThat(reply.usage().outputTokens()).isEqualTo(30);
        assertThat(reply.uiActions()).isEmpty();
        assertThat(reply.links()).isEmpty();
        assertThat(reply.handoff().offered()).isFalse();
        assertThat(budget.recorded).containsExactly(1230L);
        assertThat(rateKeys).containsExactly("ip:203.0.113.7@20");

        AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
        assertThat(conversation.getUserId()).isNull();
        assertThat(conversation.getGuestKey()).isEqualTo(GUEST_KEY);
        assertThat(conversation.getChannel()).isEqualTo(AssistantChannel.PUBLIC);
        List<AssistantMessage> saved = messages.findByConversationIdOrderByIdAsc(conversation.getId());
        assertThat(saved).hasSize(2);
        assertThat(saved.get(0).getRole()).isEqualTo(AssistantMessageRole.USER);
        assertThat(saved.get(0).getContent()).isEqualTo("Chào Lumo");
        assertThat(saved.get(1).getRole()).isEqualTo(AssistantMessageRole.ASSISTANT);
        assertThat(saved.get(1).getContent()).isEqualTo("Xin chào");
        assertThat(saved.get(1).getInputTokens()).isEqualTo(1200);
        assertThat(saved.get(1).getOutputTokens()).isEqualTo(30);
        assertThat(saved.get(1).getModel()).isEqualTo(FakeChatModel.MODEL);
    }

    @Test
    void promptIsSystemThenUserTurnWithContextAndTheQuestion() {
        model.reply("Được.", 10, 2);

        service(model).ask(user(DISPATCHER, null, "Phương án lỗi thời là gì?"));

        List<Message> sent = model.prompts().getFirst().getInstructions();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(sent.get(0).getText()).isEqualTo(promptBuilder.systemText(AssistantChannel.APP));
        assertThat(sent.get(1).getMessageType()).isEqualTo(MessageType.USER);
        assertThat(sent.get(1).getText())
                .startsWith("<NGỮ CẢNH LƯỢT NÀY>")
                .contains("- Vai trò: Điều phối viên")
                .endsWith("</NGỮ CẢNH LƯỢT NÀY>\n\nPhương án lỗi thời là gì?");
        assertThat(rateKeys).containsExactly("user:8@60");
    }

    @Test
    void modelSeesOnlyTheLatestTwelveMessagesAsPlainText() {
        AssistantConversation conversation = existingConversation(8L, null, AssistantChannel.APP);
        for (int i = 0; i < 14; i++) {
            AssistantMessageRole role = i % 2 == 0 ? AssistantMessageRole.USER : AssistantMessageRole.ASSISTANT;
            messages.save(AssistantMessage.builder().conversationId(conversation.getId()).role(role)
                    .content("tin " + i).createdAt(T0.plusSeconds(i)).build());
        }
        model.reply("Đây.", 10, 2);

        AssistantReply reply = service(model).ask(user(DISPATCHER, conversation.getPublicId(), "Câu mới"));

        List<Message> sent = model.prompts().getFirst().getInstructions();
        assertThat(sent).hasSize(14);
        List<Message> history = sent.subList(1, 13);
        assertThat(history).extracting(Message::getText)
                .containsExactly("tin 2", "tin 3", "tin 4", "tin 5", "tin 6", "tin 7", "tin 8", "tin 9", "tin 10",
                        "tin 11", "tin 12", "tin 13");
        assertThat(history.getFirst().getMessageType()).isEqualTo(MessageType.USER);
        assertThat(history.getLast().getMessageType()).isEqualTo(MessageType.ASSISTANT);
        assertThat(reply.conversationId()).isEqualTo(conversation.getPublicId());
        assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId())).hasSize(16);
    }

    @Test
    void anotherUsersConversationIsNotFound() {
        AssistantConversation theirs = existingConversation(7L, null, AssistantChannel.APP);
        model.reply("Không được gọi", 1, 1);

        assertThatThrownBy(() -> service(model).ask(user(DISPATCHER, theirs.getPublicId(), "Xin chào")))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
        assertThat(model.calls()).isZero();
    }

    @Test
    void anotherGuestsConversationIsNotFound() {
        AssistantConversation theirs = existingConversation(null, "other-guest-key-0123", AssistantChannel.PUBLIC);
        model.reply("Không được gọi", 1, 1);

        assertThatThrownBy(() -> service(model).ask(guest(theirs.getPublicId(), "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
        assertThat(model.calls()).isZero();
    }

    @Test
    void userConversationIsNotOpenFromThePublicChannel() {
        AssistantConversation mine = existingConversation(8L, null, AssistantChannel.APP);

        assertThatThrownBy(() -> service(model).ask(guest(mine.getPublicId(), "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void unknownOrMalformedConversationIdIsNotFound() {
        assertThatThrownBy(() -> service(model).ask(guest("c_khongcotrongdb0001", "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
        assertThatThrownBy(() -> service(model).ask(guest("' or 1=1 --", "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void refusalBecomesTheFixedSentenceInTheAskedLanguage() {
        model.reply("", "refusal", 50, 0).reply("partial", "REFUSAL", 50, 3);

        AssistantReply vi = service(model).ask(guest(null, "Câu bị từ chối", GUEST_KEY));
        AssistantReply en = service(model).ask(new AssistantAskCommand(null, "Refused", "en", null, null, null,
                GUEST_KEY, "203.0.113.7", AssistantChannel.PUBLIC));

        assertThat(vi.reply()).isEqualTo("Mình không thể giúp với yêu cầu này. Bạn có thể hỏi mình về cách dùng LoadMaster.");
        assertThat(en.reply()).isEqualTo("I can't help with that request. You can ask me about using LoadMaster.");
    }

    @Test
    void maxTokensWithoutTextIsUnavailableButTheTokensStillCount() {
        model.reply("   ", "max_tokens", 900, 800);

        assertThatThrownBy(() -> service(model).ask(guest(null, "Viết thật dài", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(budget.recorded).containsExactly(1700L);
        assertThat(conversations.count()).isZero();
        assertThat(messages.count()).isZero();
    }

    @Test
    void modelFailureIsUnavailableAndTheQuestionIsNotSaved() {
        model.fail(new RuntimeException("connect timed out"));

        assertThatThrownBy(() -> service(model).ask(guest(null, "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(conversations.count()).isZero();
        assertThat(messages.count()).isZero();
        assertThat(budget.recorded).isEmpty();
    }

    @Test
    void exhaustedBudgetStopsTheTurnBeforeTheModel() {
        budget.exhausted = true;

        assertThatThrownBy(() -> service(model).ask(guest(null, "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_BUDGET_EXCEEDED);
        assertThat(model.calls()).isZero();
    }

    @Test
    void tripOnThePageIsGivenToTheModelAsItsCode() {
        CurrentTripResolver currentTrips = mock(CurrentTripResolver.class);
        when(currentTrips.tripCode(DISPATCHER, AssistantPage.of(new PageContext("/chuyen/14", null)), null))
                .thenReturn(Optional.of("TRIP-1A2B3C4D-5E6"));
        model.reply("Đây.", 10, 2);

        serviceResolving(currentTrips).ask(new AssistantAskCommand(null, "Chuyến này thế nào?", "vi",
                new PageContext("/chuyen/14", null), null, DISPATCHER, null, "10.0.0.5", AssistantChannel.APP));

        assertThat(model.prompts().getFirst().getInstructions().getLast().getText())
                .contains("- Màn đang mở: /chuyen/TRIP-1A2B3C4D-5E6\n")
                .contains("- Mã chuyến đang xem: TRIP-1A2B3C4D-5E6\n");
    }

    @Test
    void tripThatCannotBeResolvedIsNotGivenToTheModelNeitherItsNumberNorTheViewerCode() {
        CurrentTripResolver currentTrips = mock(CurrentTripResolver.class);
        when(currentTrips.tripCode(any(), any(), any())).thenReturn(Optional.empty());
        model.reply("Không thấy.", 10, 2);

        serviceResolving(currentTrips).ask(new AssistantAskCommand(null, "Chuyến này thế nào?", "vi",
                new PageContext("/chuyen/99", null), new ViewerContext("TRIP-OTHER-1", null, null), DISPATCHER, null,
                "10.0.0.5", AssistantChannel.APP));

        String context = model.prompts().getFirst().getInstructions().getLast().getText();
        assertThat(context).contains("- Màn đang mở: /chuyen\n").doesNotContain("99")
                .doesNotContain("TRIP-OTHER-1").doesNotContain("Mã chuyến đang xem");
    }

    @Test
    void tripIsNotLookedUpWhenTheBudgetIsExhausted() {
        CurrentTripResolver currentTrips = mock(CurrentTripResolver.class);
        budget.exhausted = true;

        assertThatThrownBy(() -> serviceResolving(currentTrips).ask(user(DISPATCHER, null, "Chuyến này thế nào?")))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_BUDGET_EXCEEDED);

        verifyNoInteractions(currentTrips);
    }

    @Test
    void secondTurnContinuesTheSameConversation() {
        model.reply("Một.", 10, 2).reply("Hai.", 20, 3);
        AssistantService service = service(model);

        AssistantReply first = service.ask(guest(null, "Câu một", GUEST_KEY));
        clock.set(T0.plusSeconds(60));
        AssistantReply second = service.ask(guest(first.conversationId(), "Câu hai", GUEST_KEY));

        assertThat(second.conversationId()).isEqualTo(first.conversationId());
        AssistantConversation conversation = conversations.findByPublicId(first.conversationId()).orElseThrow();
        assertThat(conversation.getUpdatedAt()).isEqualTo(T0.plusSeconds(60));
        assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()))
                .extracting(AssistantMessage::getContent).containsExactly("Câu một", "Một.", "Câu hai", "Hai.");
        assertThat(model.prompts().get(1).getInstructions()).extracting(Message::getText)
                .contains("Câu một", "Một.");
    }

    @Test
    void dispatcherToolCallRunsAndIsSavedWithTheAnswer() {
        model.toolCall("get_trip", "{\"tripCode\":\"TRIP-1\"}", 900, 20).reply("TRIP-1 đã lập kế hoạch.", 1000, 15);

        AssistantReply reply = service(model).ask(user(DISPATCHER, null, "TRIP-1 thế nào?"));

        assertThat(reply.reply()).isEqualTo("TRIP-1 đã lập kế hoạch.");
        assertThat(tripTools.asked).containsExactly("TRIP-1");
        assertThat(offeredTools(model.prompts().getFirst())).containsExactly("get_trip");
        assertThat(budget.recorded).containsExactly(1935L);
        AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
        AssistantMessage answer = messages.findByConversationIdOrderByIdAsc(conversation.getId()).get(1);
        assertThat(answer.getInputTokens()).isEqualTo(1900);
        assertThat(answer.getOutputTokens()).isEqualTo(35);
        assertThat(toolCalls.findByMessageIdOrderByIdAsc(answer.getId())).singleElement().satisfies(row -> {
            assertThat(row.getToolName()).isEqualTo("get_trip");
            assertThat(row.getArguments()).isEqualTo(Map.of("tripCode", "TRIP-1"));
            assertThat(row.isOk()).isTrue();
            assertThat(row.getDurationMs()).isNotNegative();
            assertThat(row.getCreatedAt()).isEqualTo(T0);
        });
    }

    @Test
    void guestIsNotOfferedADispatcherTool() {
        model.reply("Mình chưa xem được chuyến khi bạn chưa đăng nhập.", 10, 2);

        service(model).ask(guest(null, "TRIP-1 thế nào?", GUEST_KEY));

        assertThat(offeredTools(model.prompts().getFirst())).isEmpty();
        assertThat(tripTools.asked).isEmpty();
        assertThat(toolCalls.count()).isZero();
    }

    /** Ứng dụng không khai {@code supports} (app di động, web bản cũ) không có công cụ mở màn: không hứa mở màn không mở. */
    @Test
    void openPageIsOfferedOnlyWhenTheRequestSaysTheClientCanOpenScreens() {
        model.answerAlways("Bạn bấm vào liên kết dưới đây nhé.", 10, 2);
        AssistantService service = service(model, linkTool(), openPageTool());

        service.ask(user(DISPATCHER, null, "Mở danh sách chuyến"));
        service.ask(canOpenScreens(user(DISPATCHER, null, "Mở danh sách chuyến")));
        service.ask(guest(null, "Cho mình xem bảng giá", GUEST_KEY));
        service.ask(canOpenScreens(guest(null, "Cho mình xem bảng giá", GUEST_KEY)));

        assertThat(offeredTools(model.prompts().get(0))).containsExactlyInAnyOrder("get_trip", "suggest_link");
        assertThat(offeredTools(model.prompts().get(1)))
                .containsExactlyInAnyOrder("get_trip", "suggest_link", "open_page");
        assertThat(offeredTools(model.prompts().get(2))).containsExactly("suggest_link");
        assertThat(offeredTools(model.prompts().get(3))).containsExactlyInAnyOrder("suggest_link", "open_page");
    }

    @Test
    void unknownNullOrEmptySupportsOfferNoOpenPage() {
        model.answerAlways("Bạn bấm vào liên kết dưới đây nhé.", 10, 2);
        AssistantService service = service(model, linkTool(), openPageTool());
        AssistantAskCommand base = user(DISPATCHER, null, "Mở danh sách chuyến");

        service.ask(base.withSupports((String[]) null));
        service.ask(base.withSupports());
        service.ask(base.withSupports("khong-biet", "OPEN_PAGE", " open_page", "", null));
        service.ask(base.withSupports("khong-biet", "open_page", "open_page"));

        for (int i = 0; i < 3; i++) {
            assertThat(offeredTools(model.prompts().get(i))).as("lượt %d", i).doesNotContain("open_page");
        }
        assertThat(offeredTools(model.prompts().get(3))).contains("open_page");
    }

    /** {@code proposal} trong {@code supports} là điều kiện để dòng chờ xếp chuyến mang {@code ref}; chỉ điều phối viên có. */
    @Test
    void requirementRefsReachOnlyDispatchersOnClientsThatListProposal() {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(1L);
        DeliveryRequirementService requirements = mock(DeliveryRequirementService.class);
        DeliveryRequirementResponse pending = DeliveryRequirementResponse.builder().id(90417L)
                .customerName("Thế Giới Di Động").status(DeliveryRequirementStatus.PENDING).droppedPackageCount(0)
                .build();
        when(requirements.search(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(new PageImpl<>(List.of(pending), PageRequest.of(0, 30), 1));
        AssistantCaller manager = new AssistantCaller(9L, 1L, UserRole.MANAGER, "Vận tải Long Bình", "Pro");
        for (int i = 0; i < 5; i++) {
            model.toolCall("list_delivery_requirements", "{}", 900, 20).reply("Có một yêu cầu chờ xếp chuyến.", 1000, 15);
        }
        AssistantService service = service(model, new RequirementsListTool(currentUser, requirements));
        AssistantAskCommand ask = user(DISPATCHER, null, "Còn yêu cầu nào chờ xếp chuyến?");

        service.ask(ask);
        service.ask(ask.withSupports(AssistantAskCommand.OPEN_PAGE));
        service.ask(ask.withSupports("proposal"));
        service.ask(ask.withSupports("proposal", "khong-biet", AssistantAskCommand.OPEN_PAGE));
        service.ask(user(manager, null, "Còn yêu cầu nào chờ xếp chuyến?").withSupports("proposal"));

        assertThat(lastToolResult(model.prompts().get(1))).as("không khai supports").doesNotContain("ref");
        assertThat(lastToolResult(model.prompts().get(3))).as("chỉ open_page").doesNotContain("ref");
        assertThat(lastToolResult(model.prompts().get(5))).as("điều phối viên + proposal").contains("\"ref\":\"R1\"")
                .doesNotContain("90417");
        assertThat(lastToolResult(model.prompts().get(7))).as("proposal cùng giá trị khác").contains("\"ref\":\"R1\"");
        assertThat(lastToolResult(model.prompts().get(9))).as("quản lý + proposal").doesNotContain("ref");
    }

    /**
     * {@code proposal_v2} (thẻ điều phối) là điều kiện để đơn nhận chuyến mang {@code ref} {@code DN…}; {@code proposal} một
     * mình thì không. Ký hiệu của lượt bị bỏ khỏi câu trả lời, còn mã kiện {@code C1} (chữ không bao giờ là ký hiệu) thì giữ nguyên.
     */
    @Test
    void claimRefsReachOnlyDispatchersOnClientsThatListProposalV2() {
        TripClaimService claims = mock(TripClaimService.class);
        when(claims.listPendingClaims()).thenReturn(List.of(TripClaimInboxResponse.builder().claimId(50417L).tripId(7L)
                .tripCode("TRIP-1A2B3C4D-5E6").tripName("Biên Hoà — Thủ Đức").stopCount(2).driverUserId(31L)
                .driverName("Trần Minh Khoa").driverPhone("0912345678").note("Em nhận được ạ").build()));
        AssistantCaller manager = new AssistantCaller(9L, 1L, UserRole.MANAGER, "Vận tải Long Bình", "Pro");
        model.toolCall("list_driver_claims", "{}", 900, 20).reply("Pallet C1 còn trống, có một đơn xin nhận.", 1000, 15);
        model.toolCall("list_driver_claims", "{}", 900, 20).reply("Pallet C1 còn trống, có một đơn xin nhận.", 1000, 15);
        model.toolCall("list_driver_claims", "{}", 900, 20).reply("Trần Minh Khoa (DN1) xin nhận chuyến này. Pallet C1 còn trống.", 1000, 15);
        model.toolCall("list_driver_claims", "{}", 900, 20).reply("Trần Minh Khoa (DN1) xin nhận chuyến này. Pallet C1 còn trống.", 1000, 15);
        AssistantService service = service(model, new DriverClaimsTool(claims));
        AssistantAskCommand ask = user(DISPATCHER, null, "Ai xin nhận chuyến?");

        AssistantReply oldApp = service.ask(ask);
        AssistantReply proposalOnly = service.ask(ask.withSupports("proposal"));
        AssistantReply cards = service.ask(ask.withSupports(AssistantAskCommand.PROPOSAL_V2));
        service.ask(user(manager, null, "Ai xin nhận chuyến?").withSupports(AssistantAskCommand.PROPOSAL_V2));

        assertThat(lastToolResult(model.prompts().get(1))).as("không khai supports").doesNotContain("\"ref\"");
        assertThat(lastToolResult(model.prompts().get(3))).as("chỉ proposal").doesNotContain("\"ref\"");
        assertThat(lastToolResult(model.prompts().get(5))).as("điều phối viên + proposal_v2")
                .contains("\"ref\":\"DN1\"").doesNotContain("50417").doesNotContain("0912345678")
                .doesNotContain("claimId").doesNotContain("tripId");
        assertThat(lastToolResult(model.prompts().get(7))).as("quản lý + proposal_v2").doesNotContain("\"ref\"")
                .contains("Trần Minh Khoa");
        // Không cấp ký hiệu thì "DN1" nếu có là chữ thật; cấp rồi thì ký hiệu bị bỏ, còn "C1" (mã pallet) không bao giờ bị đụng
        assertThat(oldApp.reply()).isEqualTo("Pallet C1 còn trống, có một đơn xin nhận.");
        assertThat(proposalOnly.reply()).isEqualTo("Pallet C1 còn trống, có một đơn xin nhận.");
        assertThat(cards.reply()).isEqualTo("Trần Minh Khoa xin nhận chuyến này. Pallet C1 còn trống.");
    }

    /**
     * Hai công cụ của luồng soạn thẻ trên dịch vụ giả của công ty 1: hai yêu cầu chờ xếp chuyến đủ kiện, và chuyến
     * TRIP-1A2B3C4D-5E6 đang Đã lập kế hoạch (nên thẻ báo đưa chuyến về Nháp).
     */
    private static AssistantTool[] cardTools() {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(1L);
        DeliveryRequirementResponse first = DeliveryRequirementResponse.builder().id(90417L)
                .customerName("Thế Giới Di Động").destination("Dĩ An, Bình Dương")
                .deadline(LocalDateTime.of(2026, 11, 30, 17, 0)).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(12).receivedPackageCount(12).droppedPackageCount(0).build();
        DeliveryRequirementResponse second = DeliveryRequirementResponse.builder().id(90418L)
                .customerName("Điện máy Xanh").destination("Thủ Đức, TP.HCM")
                .deadline(LocalDateTime.of(2026, 12, 1, 9, 0)).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(4).receivedPackageCount(4).droppedPackageCount(0).build();
        DeliveryRequirementService requirements = mock(DeliveryRequirementService.class);
        when(requirements.search(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(new PageImpl<>(List.of(first, second), PageRequest.of(0, 30), 2));
        when(requirements.getById(1L, 90417L)).thenReturn(first);
        when(requirements.getById(1L, 90418L)).thenReturn(second);
        TripLookupHelper trips = mock(TripLookupHelper.class);
        when(trips.requireTrip("TRIP-1A2B3C4D-5E6", 1L)).thenReturn(
                Trip.builder().id(CARD_TRIP_ID).tripCode("TRIP-1A2B3C4D-5E6").tripName(CARD_TRIP_NAME)
                        .status(TripStatus.PLANNED).build());
        return new AssistantTool[]{new RequirementsListTool(currentUser, requirements),
                new ProposeAssignTool(currentUser, trips, requirements)};
    }

    @Test
    void proposalComesBackWithTheAnswer() {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20)
                .toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("Mình đã soạn thẻ đưa 2 yêu cầu vào chuyến này, bạn kiểm lại nhé.", 1000, 15)
                .reply("Không có gì.", 900, 10);
        AssistantService service = service(model, cardTools());

        AssistantReply reply = service.ask(user(DISPATCHER, null, "Đưa hai yêu cầu đầu tiên vào chuyến TRIP-1A2B3C4D-5E6")
                .withSupports("proposal"));
        AssistantReply next = service.ask(user(DISPATCHER, reply.conversationId(), "Cảm ơn").withSupports("proposal"));

        assertThat(reply.reply()).isEqualTo("Mình đã soạn thẻ đưa 2 yêu cầu vào chuyến này, bạn kiểm lại nhé.");
        assertThat(reply.proposal().id()).matches(ActionProposal.ID_FORMAT);
        assertThat(reply.proposal()).isEqualTo(new ActionProposal(reply.proposal().id(),
                ActionProposal.ASSIGN_REQUIREMENTS, CARD_TRIP_ID, "TRIP-1A2B3C4D-5E6", CARD_TRIP_NAME, true, List.of(
                new ActionProposal.Item(90417L, "Thế Giới Di Động", "Dĩ An, Bình Dương",
                        LocalDateTime.of(2026, 11, 30, 17, 0), 12),
                new ActionProposal.Item(90418L, "Điện máy Xanh", "Thủ Đức, TP.HCM",
                        LocalDateTime.of(2026, 12, 1, 9, 0), 4))));
        // Mô hình chỉ nhận trạng thái: không mã yêu cầu, không mã chuyến
        assertThat(lastToolResult(model.prompts().get(2))).isEqualTo("{\"status\":\"PROPOSED\"}");
        // Không lời nhắn nào của lượt soạn thẻ (ba lần gọi) và lượt kế tiếp (một lần gọi) mang mã yêu cầu hay mã chuyến
        assertThat(model.prompts()).hasSize(4);
        for (int i = 0; i < model.prompts().size(); i++) {
            assertThat(everythingSentTo(model.prompts().get(i))).as("lần gọi mô hình thứ %d", i)
                    .doesNotContain("90417").doesNotContain("90418").doesNotContain(String.valueOf(CARD_TRIP_ID))
                    .doesNotContain(CARD_TRIP_NAME);
        }
        // Hàm gom chữ có đọc kết quả công cụ và tham số lệnh gọi: ký hiệu, kết quả soạn thẻ, mã TRIP-… đều thấy trong đó
        assertThat(everythingSentTo(model.prompts().get(2))).contains("\"ref\":\"R1\"", "{\"status\":\"PROPOSED\"}",
                "TRIP-1A2B3C4D-5E6", "Đưa hai yêu cầu đầu tiên vào chuyến");
        // Thẻ nằm trong JSON gửi cho ứng dụng của chính người hỏi, kèm mã để gọi API gán khi họ bấm Xác nhận
        JsonNode proposal = JSON.readTree(JSON.writeValueAsString(reply)).get("proposal");
        assertThat(proposal.get("type").asString()).isEqualTo("ASSIGN_REQUIREMENTS");
        assertThat(proposal.get("tripId").asLong()).isEqualTo(CARD_TRIP_ID);
        assertThat(proposal.get("tripCode").asString()).isEqualTo("TRIP-1A2B3C4D-5E6");
        assertThat(proposal.get("tripName").asString()).isEqualTo(CARD_TRIP_NAME);
        assertThat(proposal.get("backToDraft").asBoolean()).isTrue();
        assertThat(proposal.get("items")).hasSize(2);
        assertThat(proposal.get("items").get(0).get("requirementId").asLong()).isEqualTo(90417L);
        assertThat(proposal.get("items").get(0).get("customerName").asString()).isEqualTo("Thế Giới Di Động");
        assertThat(proposal.get("items").get(0).get("destination").asString()).isEqualTo("Dĩ An, Bình Dương");
        assertThat(proposal.get("items").get(0).get("deadline").asString()).isEqualTo("2026-11-30T17:00:00");
        assertThat(proposal.get("items").get(0).get("packages").asInt()).isEqualTo(12);
        // Nhật ký công cụ giữ tham số như mọi công cụ khác (ký hiệu và mã chuyến), không có mã yêu cầu
        assertThat(toolCalls.findAll()).extracting(AssistantToolCall::getToolName)
                .containsExactly(LIST_REQUIREMENTS, PROPOSE);
        assertThat(toolCalls.findAll().get(1).getArguments())
                .isEqualTo(Map.of("refs", List.of("R1", "R2"), "tripCode", "TRIP-1A2B3C4D-5E6"));
        // Thẻ chỉ của lượt soạn nó
        assertThat(next.proposal()).isNull();
    }

    /** Mô hình lỡ viết ký hiệu của lượt ("(R1)") ra thì câu trả lời trả về và câu đã lưu không có nó; thẻ vẫn nguyên. */
    @Test
    void refsTheModelPrintsAreStrippedFromTheReturnedAndTheSavedText() {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20)
                .toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("Mình đã soạn thẻ cho **Thế Giới Di Động** (R1) và Điện máy Xanh (R2). Còn R9 và QR1 giữ "
                        + "nguyên, bạn kiểm lại nhé.", 1000, 15);

        AssistantReply reply = service(model, cardTools()).ask(user(DISPATCHER, null,
                "Đưa hai yêu cầu đầu tiên vào chuyến TRIP-1A2B3C4D-5E6").withSupports("proposal"));

        String expected = "Mình đã soạn thẻ cho **Thế Giới Di Động** và Điện máy Xanh. Còn R9 và QR1 giữ nguyên, "
                + "bạn kiểm lại nhé.";
        assertThat(reply.reply()).isEqualTo(expected);
        assertThat(reply.proposal()).isNotNull();
        AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
        assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()))
                .extracting(AssistantMessage::getContent).last().isEqualTo(expected);
    }

    /** Lượt không cấp ký hiệu nào thì chữ của mô hình giữ nguyên dù có "R1" hay "(R2, khẩn)" trong đó. */
    @Test
    void aTurnThatIssuedNoRefKeepsTheModelTextAsItIs() {
        String text = "Bạn xem R1 và Co.op (R2, khẩn) nhé";
        model.reply(text, 10, 2);

        AssistantReply reply = service(model, cardTools()).ask(user(DISPATCHER, null, "Chào")
                .withSupports("proposal"));

        assertThat(reply.reply()).isEqualTo(text);
        AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
        assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()))
                .extracting(AssistantMessage::getContent).last().isEqualTo(text);
    }

    /** Chữ của mô hình chỉ còn ký hiệu thì sau khi bỏ là trống: câu thay thế về thẻ, không phải câu rỗng. */
    @Test
    void aTextThatWasOnlyARefFallsBackToTheCardSentence() {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20)
                .toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("(R1, R2)", 1000, 15);

        AssistantReply reply = service(model, cardTools()).ask(user(DISPATCHER, null,
                "Đưa hai yêu cầu đầu tiên vào chuyến TRIP-1A2B3C4D-5E6").withSupports("proposal"));

        assertThat(reply.reply()).isEqualTo("Mình đã soạn thẻ đề xuất bên dưới, bạn kiểm lại rồi bấm Xác nhận.");
        assertThat(reply.proposal()).isNotNull();
    }

    /** Còn dấu câu mà không còn chữ hay số nào cũng là trống: không trả về một dấu chấm lẻ loi. */
    @Test
    void aTextThatIsOnlyARefAndPunctuationFallsBackToTheCardSentence() {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20)
                .toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("(R1).", 1000, 15);

        AssistantReply reply = service(model, cardTools()).ask(user(DISPATCHER, null,
                "Đưa hai yêu cầu đầu tiên vào chuyến TRIP-1A2B3C4D-5E6").withSupports("proposal"));

        assertThat(reply.reply()).isEqualTo("Mình đã soạn thẻ đề xuất bên dưới, bạn kiểm lại rồi bấm Xác nhận.");
        assertThat(reply.proposal()).isNotNull();
    }

    @Test
    void cardToolIsOfferedOnlyToDispatchersOnClientsThatListProposal() {
        model.answerAlways("Chào bạn.", 10, 2);
        AssistantService service = service(model, cardTools());
        AssistantCaller manager = new AssistantCaller(9L, 1L, UserRole.MANAGER, "Vận tải Long Bình", "Pro");

        service.ask(user(DISPATCHER, null, "Đưa yêu cầu vào chuyến"));
        service.ask(canOpenScreens(user(DISPATCHER, null, "Đưa yêu cầu vào chuyến")));
        service.ask(user(DISPATCHER, null, "Đưa yêu cầu vào chuyến").withSupports("proposal"));
        service.ask(user(manager, null, "Đưa yêu cầu vào chuyến").withSupports("proposal"));
        service.ask(guest(null, "Đưa yêu cầu vào chuyến", GUEST_KEY).withSupports("proposal"));

        for (int i : new int[]{0, 1, 3, 4}) {
            assertThat(offeredTools(model.prompts().get(i))).as("lượt %d", i).doesNotContain(PROPOSE);
        }
        assertThat(offeredTools(model.prompts().get(2))).contains(PROPOSE, LIST_REQUIREMENTS);
        assertThat(offeredTools(model.prompts().get(3))).contains(LIST_REQUIREMENTS);
    }

    @Test
    void realRegistryOffersTheCardToolOnlyToDispatchersThatDrawCardsAndItsSchemaHidesRequirementIds() {
        assertThat(toolNames(ToolScope.of(UserRole.DISPATCHER).withProposals())).contains(PROPOSE);
        assertThat(toolNames(ToolScope.of(UserRole.DISPATCHER))).doesNotContain(PROPOSE);
        assertThat(toolNames(ToolScope.of(UserRole.DISPATCHER).withOpenPages())).doesNotContain(PROPOSE);
        assertThat(toolNames(ToolScope.of(UserRole.MANAGER).withProposals())).doesNotContain(PROPOSE);
        assertThat(toolNames(ToolScope.ofGuest().withProposals())).doesNotContain(PROPOSE);
        for (UserRole role : List.of(UserRole.DRIVER, UserRole.WAREHOUSE_WORKER, UserRole.ADMIN,
                UserRole.SYSTEM_ADMIN, UserRole.SYSTEM_MANAGER, UserRole.SYSTEM_SUPPORTER)) {
            assertThat(toolNames(ToolScope.of(role).withProposals())).as(role.name()).doesNotContain(PROPOSE);
        }
        registry.toolsFor(ToolScope.of(UserRole.DISPATCHER).withProposals(), new ToolCallLog()).stream()
                .filter(tool -> tool.getToolDefinition().name().equals(PROPOSE)).forEach(tool ->
                        assertThat(tool.getToolDefinition().inputSchema() + tool.getToolDefinition().description())
                                .doesNotContain("requirementId").doesNotContain("ToolContext")
                                .doesNotContain("\"context\""));
    }

    /** Thẻ đã soạn mà mô hình không viết chữ nào: nói thẻ ở dưới thay vì báo lỗi, đúng ngôn ngữ của lượt. */
    @Test
    void cardWithNothingWrittenSaysTheCardIsBelowInTheLanguageOfTheTurn() {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20).toolCall(PROPOSE, PROPOSE_BOTH, 950, 25).emptyReply(950, 2)
                .toolCall(LIST_REQUIREMENTS, "{}", 900, 20).toolCall(PROPOSE, PROPOSE_BOTH, 950, 25).reply("  ", 950, 2)
                .toolCall(LIST_REQUIREMENTS, "{}", 900, 20).toolCall(PROPOSE, PROPOSE_BOTH, 950, 25).emptyReply(950, 2);
        AssistantService service = service(model, cardTools());
        AssistantAskCommand english = new AssistantAskCommand(null, "Add the first two to the trip", "en",
                new PageContext("/chuyen", null), null, DISPATCHER, null, "10.0.0.5", AssistantChannel.APP)
                .withSupports("proposal");

        AssistantReply empty = service.ask(user(DISPATCHER, null, "Đưa hai yêu cầu vào chuyến").withSupports("proposal"));
        AssistantReply blank = service.ask(user(DISPATCHER, null, "Đưa hai yêu cầu vào chuyến").withSupports("proposal"));
        AssistantReply inEnglish = service.ask(english);

        for (AssistantReply reply : List.of(empty, blank)) {
            assertThat(reply.reply()).isEqualTo("Mình đã soạn thẻ đề xuất bên dưới, bạn kiểm lại rồi bấm Xác nhận.");
            assertThat(reply.proposal()).isNotNull();
            AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
            assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()))
                    .extracting(AssistantMessage::getContent)
                    .containsExactly("Đưa hai yêu cầu vào chuyến",
                            "Mình đã soạn thẻ đề xuất bên dưới, bạn kiểm lại rồi bấm Xác nhận.");
        }
        assertThat(inEnglish.reply()).isEqualTo("I've prepared a proposal card below. Check it, then press Confirm.");
        assertThat(inEnglish.proposal()).isNotNull();
    }

    @Test
    void turnThatOpenedAScreenAndPreparedACardSpeaksOfTheCard() {
        model.toolCall("open_page", "{\"target\":\"REQUIREMENTS\"}", 900, 20)
                .toolCall(LIST_REQUIREMENTS, "{}", 900, 20).toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .emptyReply(950, 2);
        AssistantTool[] cards = cardTools();
        AssistantService service = service(model, linkTool(), openPageTool(), cards[0], cards[1]);

        AssistantReply reply = service.ask(userAt("/giam-sat", DISPATCHER, null, "Mở yêu cầu giao và đưa hai yêu cầu vào chuyến")
                .withSupports(AssistantAskCommand.OPEN_PAGE, "proposal"));

        assertThat(reply.reply()).isEqualTo("Mình đã soạn thẻ đề xuất bên dưới, bạn kiểm lại rồi bấm Xác nhận.");
        assertThat(reply.proposal()).isNotNull();
        assertThat(reply.navigate()).isEqualTo(new AssistantLink("Yêu cầu giao", "/yeu-cau-giao"));
    }

    @Test
    void noCardAndNothingWrittenIsStillUnavailable() {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20)
                .toolCall(PROPOSE, "{\"refs\":[\"R9\"]}", 950, 25).emptyReply(950, 2);

        assertThatThrownBy(() -> service(model, cardTools())
                .ask(user(DISPATCHER, null, "Đưa yêu cầu vào chuyến").withSupports("proposal")))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(conversations.count()).isZero();
    }

    /** Mô hình từ chối sau khi đã soạn thẻ: câu từ chối đứng một mình, như màn tự mở và liên kết. */
    @Test
    void refusalAfterACardHasNoCard() {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20).toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("", "refusal", 950, 2);

        AssistantReply reply = service(model, cardTools())
                .ask(user(DISPATCHER, null, "Đưa yêu cầu vào chuyến").withSupports("proposal"));

        assertThat(reply.reply()).isEqualTo(
                "Mình không thể giúp với yêu cầu này. Bạn có thể hỏi mình về cách dùng LoadMaster.");
        assertThat(reply.proposal()).isNull();
    }

    /** Lượt đầu soạn thẻ cho hai yêu cầu (R1, R2) trong một hội thoại mới và ghi lại để các lượt sau dùng. */
    private AssistantReply firstCardTurn(AssistantService service) {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20)
                .toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("Mình đã soạn thẻ đưa 2 yêu cầu vào chuyến này, bạn kiểm lại nhé.", 1000, 15);
        return service.ask(user(DISPATCHER, null, "Đưa hai yêu cầu đầu tiên vào chuyến TRIP-1A2B3C4D-5E6")
                .withSupports("proposal"));
    }

    private Long conversationIdOf(AssistantReply reply) {
        return conversations.findByPublicId(reply.conversationId()).orElseThrow().getId();
    }

    /** Khối ngữ cảnh của lần gọi mô hình thứ {@code call}: đứng đầu tin cuối của người dùng, trước câu hỏi. */
    private String contextOfCall(int call) {
        return model.prompts().get(call).getInstructions().getLast().getText();
    }

    @Test
    void theCardIsRememberedOnlyAfterTheTurnIsSavedAndTheNextTurnReadsItBack() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, cardTools());

        AssistantReply reply = firstCardTurn(service);

        CardState card = memory.lastCard(conversationIdOf(reply)).orElseThrow();
        assertThat(card.cardId()).isEqualTo(reply.proposal().id());
        assertThat(card.type()).isEqualTo(ActionProposal.ASSIGN_REQUIREMENTS);
        assertThat(card.tripCode()).isEqualTo("TRIP-1A2B3C4D-5E6");
        assertThat(card.status()).isEqualTo(CardState.OPEN);
        assertThat(card.preparedAt()).isEqualTo(T0);
        assertThat(card.items()).containsExactly(
                new CardState.CardItem("R1", 90417L, "Thế Giới Di Động", "Dĩ An, Bình Dương"),
                new CardState.CardItem("R2", 90418L, "Điện máy Xanh", "Thủ Đức, TP.HCM"));

        model.reply("Bạn bấm Xác nhận ở thẻ nhé.", 900, 10);
        service.ask(user(DISPATCHER, reply.conversationId(), "Mình đã soạn xong chưa?").withSupports("proposal"));

        assertThat(contextOfCall(0)).as("lượt soạn thẻ chưa có thẻ nào để nhớ").doesNotContain("Thẻ gần nhất");
        assertThat(contextOfCall(3))
                .contains("- Thẻ gần nhất: đưa 2 yêu cầu giao vào chuyến TRIP-1A2B3C4D-5E6; ứng dụng báo: "
                        + "người dùng chưa bấm Xác nhận (chỉ nhắc khi họ hỏi về thẻ này)\n")
                .contains("- Yêu cầu trên thẻ: R1 \"Thế Giới Di Động\"; R2 \"Điện máy Xanh\"\n")
                .doesNotContain("90417").doesNotContain(String.valueOf(CARD_TRIP_ID)).doesNotContain(CARD_TRIP_NAME);
    }

    @Test
    void theOutcomeTheAppReportedGoesIntoTheNextTurnContext() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, cardTools());
        AssistantReply reply = firstCardTurn(service);
        memory.decide(conversationIdOf(reply), reply.proposal().id(), CardState.PARTIAL, 1,
                List.of(new CardState.Failure("R2", "TRIP_NOT_EDITABLE")));

        model.reply("Còn một yêu cầu lỗi.", 900, 10);
        service.ask(user(DISPATCHER, reply.conversationId(), "Kết quả sao rồi?").withSupports("proposal"));

        assertThat(contextOfCall(3))
                .contains("ứng dụng báo: đã xác nhận, 1/2 thành công\n")
                .contains("- Yêu cầu trên thẻ: R1 \"Thế Giới Di Động\" (thành công); R2 \"Điện máy Xanh\" (lỗi: ")
                .doesNotContain("TRIP_NOT_EDITABLE");
    }

    @Test
    void aRefOfTheLastCardCanBeProposedAgainWithoutListingAndTheNewCardReplacesTheOldOne() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, cardTools());
        AssistantReply first = firstCardTurn(service);

        model.toolCall(PROPOSE, "{\"refs\":[\"R2\"],\"tripCode\":\"TRIP-1A2B3C4D-5E6\"}", 950, 25)
                .reply("Mình soạn lại thẻ cho Điện máy Xanh, bạn kiểm lại nhé.", 1000, 15);
        AssistantReply second = service.ask(user(DISPATCHER, first.conversationId(), "Soạn lại cho Điện máy Xanh")
                .withSupports("proposal"));

        assertThat(lastToolResult(model.prompts().get(4))).isEqualTo("{\"status\":\"PROPOSED\"}");
        assertThat(second.proposal().items()).extracting(ActionProposal.Item::requirementId).containsExactly(90418L);
        assertThat(second.proposal().id()).isNotEqualTo(first.proposal().id());
        CardState now = memory.lastCard(conversationIdOf(first)).orElseThrow();
        assertThat(now.cardId()).isEqualTo(second.proposal().id());
        assertThat(now.items()).containsExactly(
                new CardState.CardItem("R2", 90418L, "Điện máy Xanh", "Thủ Đức, TP.HCM"));
    }

    @Test
    void aRefThatIsNotOnTheLastCardIsRejectedInTheNextTurnAndTheCardStays() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, cardTools());
        AssistantReply first = firstCardTurn(service);

        model.toolCall(PROPOSE, "{\"refs\":[\"R3\"],\"tripCode\":\"TRIP-1A2B3C4D-5E6\"}", 950, 25)
                .reply("Mình không soạn được thẻ đó.", 1000, 15);
        AssistantReply second = service.ask(user(DISPATCHER, first.conversationId(), "Soạn thẻ cho yêu cầu thứ ba")
                .withSupports("proposal"));

        assertThat(lastToolResult(model.prompts().get(4))).isEqualTo("{\"status\":\"UNKNOWN_REF\"}");
        assertThat(second.proposal()).isNull();
        assertThat(memory.lastCard(conversationIdOf(first))).get().extracting(CardState::cardId)
                .isEqualTo(first.proposal().id());
    }

    @Test
    void aTurnWithoutACardKeepsTheRememberedOne() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, cardTools());
        AssistantReply first = firstCardTurn(service);

        model.reply("Chào bạn.", 900, 10);
        AssistantReply second = service.ask(user(DISPATCHER, first.conversationId(), "Cảm ơn").withSupports("proposal"));

        assertThat(second.proposal()).isNull();
        assertThat(memory.lastCard(conversationIdOf(first))).get().extracting(CardState::cardId)
                .isEqualTo(first.proposal().id());
    }

    // ---- Thẻ một việc ({@code propose_action}): không dòng nào, kết cục là một "dòng" duy nhất ----

    private static final String PROPOSE_ACTION = "propose_action";
    private static final long CARD_PLAN_ID = 3_200_456L;
    private static final String APPROVE_B = "{\"action\":\"APPROVE_PLAN\",\"option\":\"B\","
            + "\"tripCode\":\"TRIP-1A2B3C4D-5E6\",\"nextSteps\":[\"RUN_OPTIMIZATION\",\"approve_plan\"]}";

    /** Công cụ soạn thẻ duyệt phương án xếp hàng trên dịch vụ giả: chuyến Đã lập kế hoạch có phương án B chưa duyệt. */
    private static AssistantTool[] planCardTools() {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(1L);
        TripLookupHelper trips = mock(TripLookupHelper.class);
        when(trips.requireTrip("TRIP-1A2B3C4D-5E6", 1L)).thenReturn(
                Trip.builder().id(CARD_TRIP_ID).tripCode("TRIP-1A2B3C4D-5E6").tripName(CARD_TRIP_NAME)
                        .status(TripStatus.PLANNED).build());
        LoadPlanQueryService loadPlans = mock(LoadPlanQueryService.class);
        when(loadPlans.getTripLoadPlans(CARD_TRIP_ID)).thenReturn(TripLoadPlansResponse.builder().tripId(CARD_TRIP_ID)
                .plans(List.of(LoadPlanDetailResponse.builder().id(CARD_PLAN_ID).tripId(CARD_TRIP_ID).jobId(11L)
                        .candidateLabel("B").approved(false).stale(false)
                        .volumeUtilization(new java.math.BigDecimal("0.7849")).rehandlingCount(2)
                        .placements(List.of()).unplaced(List.of()).build())).build());
        return new AssistantTool[]{new ProposeActionTool(new ActionCards(List.of(
                new ApprovePlanCard(currentUser, trips, loadPlans))))};
    }

    private AssistantReply planCardTurn(AssistantService service) {
        model.toolCall(PROPOSE_ACTION, APPROVE_B, 950, 25)
                .reply("Mình đã soạn thẻ duyệt phương án B, bạn kiểm lại nhé.", 1000, 15);
        return service.ask(user(DISPATCHER, null, "Duyệt phương án B của chuyến TRIP-1A2B3C4D-5E6")
                .withSupports("proposal_v2"));
    }

    @Test
    void aSingleTaskCardIsRememberedWithoutItemsAndTheNextTurnNamesItAndTheRemainingSteps() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, planCardTools());

        AssistantReply reply = planCardTurn(service);

        assertThat(reply.proposal().type()).isEqualTo(ActionProposal.APPROVE_PLAN);
        assertThat(reply.proposal().target()).isEqualTo(ActionProposal.Target.ofLoadPlan(CARD_PLAN_ID));
        assertThat(reply.proposal().nextSteps()).containsExactly("RUN_OPTIMIZATION");
        // Mô hình chỉ nhận trạng thái và chữ: không mã chuyến, mã phương án hay mã thẻ
        assertThat(lastToolResult(model.prompts().get(1))).contains("\"status\":\"PROPOSED\"")
                .contains("đã soạn thẻ duyệt phương án xếp hàng B cho chuyến TRIP-1A2B3C4D-5E6")
                .doesNotContain(String.valueOf(CARD_TRIP_ID)).doesNotContain(String.valueOf(CARD_PLAN_ID))
                .doesNotContain(reply.proposal().id());
        CardState card = memory.lastCard(conversationIdOf(reply)).orElseThrow();
        assertThat(card.type()).isEqualTo(ActionProposal.APPROVE_PLAN);
        assertThat(card.items()).isEmpty();
        assertThat(card.option()).isEqualTo("B");
        assertThat(card.nextSteps()).containsExactly("RUN_OPTIMIZATION");

        model.reply("Bạn bấm Xác nhận ở thẻ nhé.", 900, 10);
        service.ask(user(DISPATCHER, reply.conversationId(), "Xong chưa?").withSupports("proposal_v2"));

        assertThat(contextOfCall(2))
                .contains("- Thẻ gần nhất: duyệt phương án xếp hàng B cho chuyến TRIP-1A2B3C4D-5E6; ứng dụng báo: "
                        + "người dùng chưa bấm Xác nhận (chỉ nhắc khi họ hỏi về thẻ này)\n")
                .contains("- Các bước còn lại của kế hoạch: chạy tối ưu xếp hàng 3D\n")
                .doesNotContain(String.valueOf(CARD_PLAN_ID)).doesNotContain(String.valueOf(CARD_TRIP_ID));
    }

    @Test
    void theOutcomeOfASingleTaskCardCountsOneLineKeepsItsFailureWithoutARefAndGoesIntoTheNextContext() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, planCardTools());
        AssistantReply reply = planCardTurn(service);
        String cardId = reply.proposal().id();

        // Một "dòng" duy nhất: 2 thành công là quá số dòng của thẻ
        assertThatThrownBy(() -> service.recordCardOutcome(reply.conversationId(), cardId,
                new CardOutcomeRequest("DONE", 2, null), DISPATCHER))
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        assertThat(memory.lastCard(conversationIdOf(reply))).get().extracting(CardState::status)
                .isEqualTo(CardState.OPEN);

        // Dòng lỗi chỉ số 0 là lỗi của cả thẻ; chỉ số 1 trỏ ra ngoài thẻ nên bị bỏ
        service.recordCardOutcome(reply.conversationId(), cardId, new CardOutcomeRequest("FAILED", 0,
                List.of(new CardOutcomeRequest.Failure(1, "TRIP_NOT_FOUND"),
                        new CardOutcomeRequest.Failure(0, "PLAN_STALE"))), DISPATCHER);

        CardState card = memory.lastCard(conversationIdOf(reply)).orElseThrow();
        assertThat(card.status()).isEqualTo(CardState.FAILED);
        assertThat(card.okCount()).isZero();
        assertThat(card.failures()).containsExactly(new CardState.Failure(null, "PLAN_STALE"));

        model.reply("Phương án đã lỗi thời.", 900, 10);
        service.ask(user(DISPATCHER, reply.conversationId(), "Sao rồi?").withSupports("proposal_v2"));

        assertThat(contextOfCall(2))
                .contains("ứng dụng báo: đã xác nhận nhưng không thực hiện được (lỗi: phương án xếp hàng đã lỗi thời)\n")
                .doesNotContain("PLAN_STALE");
    }

    @Test
    void aSingleTaskCardThatTheAppReportsDoneIsRememberedAsDoneWithOneSuccess() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, planCardTools());
        AssistantReply reply = planCardTurn(service);

        service.recordCardOutcome(reply.conversationId(), reply.proposal().id(),
                new CardOutcomeRequest("DONE", 1, null), DISPATCHER);

        model.reply("Đã duyệt xong.", 900, 10);
        service.ask(user(DISPATCHER, reply.conversationId(), "Xong chưa?").withSupports("proposal_v2"));
        assertThat(memory.lastCard(conversationIdOf(reply))).get().extracting(CardState::okCount).isEqualTo(1);
        assertThat(contextOfCall(2)).contains("ứng dụng báo: đã xác nhận, thực hiện xong\n");
    }

    /**
     * Tên khách nạp lại từ thẻ gần nhất phải đúng chữ mà prompt đã đưa cho mô hình (nháy kép bỏ): mô hình chỉ chép được chữ
     * đó, nên bộ lọc ký hiệu nhận ra tên đứng liền trước ký hiệu ({@code Cửa hàng Sao Mai R1 đã đủ kiện}) và chỉ bỏ ký hiệu,
     * thay vì thay ký hiệu bằng tên có nháy kép rồi để tên đó lặp hai lần.
     */
    @Test
    void namesSeededFromTheLastCardAreTheSameFlattenedTextThePromptShowed() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory);
        model.reply("Chào bạn.", 900, 10);
        AssistantReply first = service.ask(user(DISPATCHER, null, "Chào").withSupports("proposal"));
        memory.remember(conversationIdOf(first), new CardState("k_AAAAAAAAAAAAAAAAAAAAAA",
                ActionProposal.ASSIGN_REQUIREMENTS, "TRIP-1A2B3C4D-5E6",
                List.of(new CardState.CardItem("R1", 90417L, "Cửa hàng \"Sao Mai\"", null)), CardState.OPEN, null,
                List.of(), T0, null));

        model.reply("Mình đã soạn thẻ cho Cửa hàng Sao Mai R1 đã đủ kiện nhé.", 900, 10);
        AssistantReply second = service.ask(user(DISPATCHER, first.conversationId(), "Soạn lại giúp tôi")
                .withSupports("proposal"));

        assertThat(contextOfCall(1)).contains("R1 \"Cửa hàng Sao Mai\"");
        assertThat(second.reply()).doesNotContain("R1").doesNotContain("\"").containsOnlyOnce("Cửa hàng Sao Mai");
    }

    /** Thẻ bị bỏ vì mô hình từ chối không đến được người dùng nên không được nhớ: thẻ cũ giữ nguyên. */
    @Test
    void aCardDroppedBecauseTheModelRefusedIsNotRemembered() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        AssistantService service = serviceRemembering(memory, cardTools());
        AssistantReply first = firstCardTurn(service);

        model.toolCall(PROPOSE, "{\"refs\":[\"R2\"],\"tripCode\":\"TRIP-1A2B3C4D-5E6\"}", 950, 25)
                .reply("", "refusal", 950, 2);
        AssistantReply refused = service.ask(user(DISPATCHER, first.conversationId(), "Soạn lại cho Điện máy Xanh")
                .withSupports("proposal"));

        assertThat(refused.proposal()).isNull();
        assertThat(memory.lastCard(conversationIdOf(first))).get().extracting(CardState::cardId)
                .isEqualTo(first.proposal().id());
    }

    @Test
    void aNewConversationThatNeverGotACardHasNothingRemembered() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        model.reply("Chào bạn.", 900, 10);

        AssistantReply reply = serviceRemembering(memory, cardTools())
                .ask(user(DISPATCHER, null, "Chào").withSupports("proposal"));

        assertThat(memory.lastCard(conversationIdOf(reply))).isEmpty();
    }

    /** Trí nhớ hỏng (đọc lẫn ghi đều ném lỗi) chỉ làm mất trí nhớ: lượt vẫn trả lời và thẻ vẫn đến người dùng. */
    @Test
    void aMemoryThatFailsNeverFailsTheTurn() {
        ConversationMemory broken = new ConversationMemory(new ConversationMemoryStore() {
            @Override
            public Optional<String> get(long conversationId) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public void put(long conversationId, String json, java.time.Duration ttl) {
                throw new IllegalStateException("redis down");
            }
        }, clock);
        AssistantService service = serviceRemembering(broken, cardTools());

        AssistantReply first = firstCardTurn(service);
        model.reply("Mình vẫn đây.", 900, 10);
        AssistantReply second = service.ask(user(DISPATCHER, first.conversationId(), "Còn đó không?")
                .withSupports("proposal"));

        assertThat(first.proposal()).isNotNull();
        assertThat(second.reply()).isEqualTo("Mình vẫn đây.");
    }

    @Test
    void theReplyCarriesTheIdOfTheSavedAssistantMessage() {
        model.reply("Câu một.", 900, 10).reply("Câu hai.", 900, 10);
        AssistantService service = service(model);

        AssistantReply first = service.ask(user(DISPATCHER, null, "Một"));
        AssistantReply second = service.ask(user(DISPATCHER, first.conversationId(), "Hai"));

        // Hai lượt cùng một hội thoại: USER, ASSISTANT, USER, ASSISTANT; mỗi câu trả lời mang mã của tin ASSISTANT lượt của nó
        List<AssistantMessage> saved = messages.findByConversationIdOrderByIdAsc(conversationIdOf(second));
        assertThat(saved).extracting(AssistantMessage::getRole).containsExactly(AssistantMessageRole.USER,
                AssistantMessageRole.ASSISTANT, AssistantMessageRole.USER, AssistantMessageRole.ASSISTANT);
        assertThat(first.replyId()).isEqualTo(String.valueOf(saved.get(1).getId()));
        assertThat(second.replyId()).isEqualTo(String.valueOf(saved.get(3).getId()));
        assertThat(second.replyId()).isNotEqualTo(first.replyId());
        assertThat(second.replyId()).matches("^[0-9]{1,19}$");
    }

    @Test
    void handoffIsOfferedFirstThenCreatedOnceForTheConversation() {
        SupportTicketService tickets = mock(SupportTicketService.class);
        when(tickets.createTicket(any())).thenReturn(SupportTicketResponse.builder().ticketCode("TKT-0042").build());
        String args = "{\"summary\":\"Không duyệt được phương án TRIP-1\",\"category\":\"ALGORITHM_ERROR\"}";
        model.toolCall("request_human_support", args, 900, 20).reply("Bạn muốn mình chuyển cho nhân viên không?", 1000, 15)
                .toolCall("request_human_support", args, 900, 20).reply("Đã chuyển, mã TKT-0042.", 1000, 15)
                .toolCall("request_human_support", args, 900, 20).reply("Yêu cầu TKT-0042 đã có.", 1000, 15);
        AssistantService service = service(model, new HandoffTool(tickets, conversations, transactionManager));

        AssistantReply offered = service.ask(user(DISPATCHER, null, "Cho tôi gặp nhân viên"));
        endRequest();
        AssistantReply created = service.ask(user(DISPATCHER, offered.conversationId(), "Có, chuyển giúp tôi"));
        endRequest();
        AssistantReply again = service.ask(user(DISPATCHER, offered.conversationId(), "Chuyển lại đi"));
        endRequest();

        assertThat(offered.handoff()).isEqualTo(new Handoff(true, null));
        assertThat(created.handoff()).isEqualTo(new Handoff(false, "TKT-0042"));
        assertThat(again.handoff()).isEqualTo(new Handoff(false, "TKT-0042"));
        ArgumentCaptor<CreateSupportTicketRequest> request = ArgumentCaptor.forClass(CreateSupportTicketRequest.class);
        verify(tickets, times(1)).createTicket(request.capture());
        assertThat(request.getValue().category()).isEqualTo(TicketCategory.ALGORITHM_ERROR);
        assertThat(request.getValue().description())
                .contains("Người dùng: Cho tôi gặp nhân viên", "Lumo: Bạn muốn mình chuyển cho nhân viên không?",
                        "Người dùng: Có, chuyển giúp tôi");
        AssistantConversation conversation = conversations.findByPublicId(offered.conversationId()).orElseThrow();
        assertThat(conversation.getHandoffTicketCode()).isEqualTo("TKT-0042");
        assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()))
                .filteredOn(message -> message.getRole() == AssistantMessageRole.ASSISTANT)
                .extracting(AssistantMessage::isHandoffOffered).containsExactly(true, false, false);
    }

    @Test
    void suggestedLinksComeBackOnlyForScreensTheCallerOpens() {
        model.toolCall("suggest_link", "{\"target\":\"OPTIMIZATION_SETUP\",\"tripCode\":\"TRIP-1\"}", 900, 20)
                .toolCall("suggest_link", "{\"target\":\"BILLING\"}", 900, 20)
                .reply("Mở Thiết lập tối ưu của TRIP-1.", 1000, 15);

        AssistantReply reply = service(model, linkTool("TRIP-1")).ask(user(DISPATCHER, null, "Chạy tối ưu TRIP-1 ở đâu?"));

        assertThat(reply.links())
                .containsExactly(new AssistantLink("Thiết lập tối ưu chuyến TRIP-1", "/chuyen/TRIP-1/toi-uu"));
        assertThat(reply.handoff().offered()).isFalse();
    }

    @Test
    void answerWrittenBeforeALinkSurvivesAnEmptyFinalMessage() {
        model.textThenToolCall("Chuyến TRIP-1 thiết lập tối ưu ở màn bên dưới.", "suggest_link",
                        "{\"target\":\"OPTIMIZATION_SETUP\",\"tripCode\":\"TRIP-1\"}", 900, 80)
                .emptyReply(950, 2);

        AssistantReply reply = service(model, linkTool("TRIP-1")).ask(user(DISPATCHER, null, "Chạy tối ưu TRIP-1 ở đâu?"));

        assertThat(reply.reply()).isEqualTo("Chuyến TRIP-1 thiết lập tối ưu ở màn bên dưới.");
        assertThat(reply.links())
                .containsExactly(new AssistantLink("Thiết lập tối ưu chuyến TRIP-1", "/chuyen/TRIP-1/toi-uu"));
        assertThat(reply.usage().inputTokens()).isEqualTo(1850);
        assertThat(reply.usage().outputTokens()).isEqualTo(82);
        assertThat(budget.recorded).containsExactly(1932L);
        AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
        assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()))
                .extracting(AssistantMessage::getContent)
                .containsExactly("Chạy tối ưu TRIP-1 ở đâu?", "Chuyến TRIP-1 thiết lập tối ưu ở màn bên dưới.");
    }

    @Test
    void openedScreenComesBackOnce() {
        model.toolCall("open_page", "{\"target\":\"TRIPS\"}", 900, 20)
                .reply("Mình đang mở màn Chuyến hàng.", 1000, 15)
                .reply("Chào bạn.", 900, 10);
        AssistantService service = service(model, linkTool(), openPageTool());

        AssistantReply opened = service.ask(
                canOpenScreens(userAt("/giam-sat", DISPATCHER, null, "Mở danh sách chuyến giúp tôi")));
        AssistantReply next = service.ask(
                canOpenScreens(userAt("/chuyen", DISPATCHER, opened.conversationId(), "Cảm ơn")));

        assertThat(opened.navigate()).isEqualTo(new AssistantLink("Chuyến hàng", "/chuyen"));
        assertThat(opened.navigate().to()).isEqualTo("/chuyen");
        assertThat(opened.links()).containsExactly(new AssistantLink("Chuyến hàng", "/chuyen"));
        assertThat(lastToolResult(model.prompts().get(1))).isEqualTo("{\"status\":\"OPENING\",\"label\":\"Chuyến hàng\"}");
        assertThat(next.navigate()).isNull();
    }

    @Test
    void screenAlreadyOpenIsNotOpenedAgainOrLinked() {
        model.toolCall("open_page", "{\"target\":\"TRIPS\"}", 900, 20)
                .toolCall("suggest_link", "{\"target\":\"TRIPS\"}", 900, 20)
                .reply("Bạn đang ở màn Chuyến hàng rồi.", 1000, 15);

        AssistantReply reply = service(model, linkTool(), openPageTool())
                .ask(canOpenScreens(user(DISPATCHER, null, "Mở danh sách chuyến")));

        assertThat(lastToolResult(model.prompts().get(1))).isEqualTo("{\"status\":\"ALREADY_OPEN\",\"label\":\"Chuyến hàng\"}");
        assertThat(lastToolResult(model.prompts().get(2))).isEqualTo("{\"status\":\"ALREADY_OPEN\",\"label\":\"Chuyến hàng\"}");
        assertThat(reply.navigate()).isNull();
        assertThat(reply.links()).isEmpty();
        assertThat(reply.reply()).isEqualTo("Bạn đang ở màn Chuyến hàng rồi.");
    }

    @Test
    void explanationWrittenBesideALinkToTheScreenOnViewIsNotLost() {
        model.textThenToolCall("Màn Chuyến hàng liệt kê các chuyến của công ty bạn.", "suggest_link",
                        "{\"target\":\"TRIPS\"}", 900, 40)
                .reply("Bạn đang ở đúng màn này.", 1000, 15);

        AssistantReply reply = service(model, linkTool()).ask(user(DISPATCHER, null, "Màn này dùng để làm gì?"));

        assertThat(lastToolResult(model.prompts().get(1)))
                .isEqualTo("{\"status\":\"ALREADY_OPEN\",\"label\":\"Chuyến hàng\"}");
        assertThat(reply.reply())
                .isEqualTo("Màn Chuyến hàng liệt kê các chuyến của công ty bạn.\n\nBạn đang ở đúng màn này.");
        assertThat(reply.links()).isEmpty();
        assertThat(reply.navigate()).isNull();
    }

    @Test
    void tripScreenTargetsWithoutACodeUseTheTripOnTheScreen() {
        CurrentTripResolver currentTrips = mock(CurrentTripResolver.class);
        when(currentTrips.tripCode(DISPATCHER, AssistantPage.of(new PageContext("/chuyen/14", null)), null))
                .thenReturn(Optional.of("TRIP-1A2B3C4D-5E6"));
        model.toolCall("open_page", "{\"target\":\"PLANNER\"}", 900, 20)
                .reply("Mình đang mở phương án của chuyến này.", 1000, 15);

        AssistantReply reply = serviceResolving(currentTrips, linkTool(), openPageTool()).ask(
                canOpenScreens(userAt("/chuyen/14", DISPATCHER, null, "Mở phương án xếp hàng của chuyến này")));

        assertThat(reply.navigate()).isEqualTo(new AssistantLink("Phương án xếp hàng chuyến TRIP-1A2B3C4D-5E6",
                "/chuyen/TRIP-1A2B3C4D-5E6/phuong-an"));
    }

    @Test
    void emptyMessageAfterAFailedOpenIsUnavailableNotTheFalseOpeningSentence() {
        model.textThenToolCall("Mình đang mở màn Bảng lương.", "open_page", "{\"target\":\"PAYROLL\"}", 900, 40)
                .emptyReply(950, 2);

        assertThatThrownBy(() -> service(model, linkTool(), openPageTool())
                .ask(canOpenScreens(user(DISPATCHER, null, "Mở bảng lương"))))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(budget.recorded).containsExactly(1892L);
        assertThat(conversations.count()).isZero();
        assertThat(messages.count()).isZero();
    }

    /** Màn đã mở mà mô hình không viết chữ nào: người dùng vẫn nghe nói màn nào đang mở, không phải lỗi. */
    @Test
    void openedScreenWithNothingWrittenSaysWhichScreenIsOpening() {
        model.toolCall("open_page", "{\"target\":\"TRIPS\"}", 900, 20).emptyReply(950, 2)
                .toolCall("open_page", "{\"target\":\"TRIPS\"}", 900, 20).reply("  ", 950, 2);
        AssistantService service = service(model, linkTool(), openPageTool());

        AssistantReply empty = service.ask(canOpenScreens(userAt("/giam-sat", DISPATCHER, null, "Mở chuyến giúp tôi")));
        AssistantReply blank = service.ask(canOpenScreens(userAt("/giam-sat", DISPATCHER, null, "Mở chuyến giúp tôi")));

        for (AssistantReply reply : List.of(empty, blank)) {
            assertThat(reply.reply()).isEqualTo("Mình đang mở màn Chuyến hàng.");
            assertThat(reply.navigate()).isEqualTo(new AssistantLink("Chuyến hàng", "/chuyen"));
            AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
            assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()))
                    .extracting(AssistantMessage::getContent)
                    .containsExactly("Mở chuyến giúp tôi", "Mình đang mở màn Chuyến hàng.");
        }
        assertThat(budget.recorded).containsExactly(1872L, 1872L);
    }

    @Test
    void openedScreenWithNothingWrittenSpeaksTheLanguageOfTheTurn() {
        model.toolCall("open_page", "{\"target\":\"TRIPS\"}", 900, 20).emptyReply(950, 2);
        AssistantAskCommand english = new AssistantAskCommand(null, "Open my trips", "en",
                new PageContext("/giam-sat", null), null, DISPATCHER, null, "10.0.0.5", AssistantChannel.APP)
                .withSupports(AssistantAskCommand.OPEN_PAGE);

        AssistantReply reply = service(model, linkTool(), openPageTool()).ask(english);

        assertThat(reply.reply()).isEqualTo("Opening Trips.");
        assertThat(reply.navigate()).isEqualTo(new AssistantLink("Trips", "/chuyen"));
    }

    @Test
    void nothingWrittenAndNothingOpenedIsStillUnavailable() {
        model.toolCall("open_page", "{\"target\":\"PAYROLL\"}", 900, 20).emptyReply(950, 2);

        assertThatThrownBy(() -> service(model, linkTool(), openPageTool())
                .ask(canOpenScreens(user(DISPATCHER, null, "Mở bảng lương"))))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(conversations.count()).isZero();
    }

    /** Mô hình từ chối sau khi open_page đã trả OPENING: câu từ chối không được kèm màn tự mở hay liên kết. */
    @Test
    void refusalAfterAnOpeningHasNoScreenToOpenAndNoLinks() {
        model.toolCall("open_page", "{\"target\":\"TRIPS\"}", 900, 20).reply("", "refusal", 950, 2);

        AssistantReply reply = service(model, linkTool(), openPageTool())
                .ask(canOpenScreens(userAt("/giam-sat", DISPATCHER, null, "Mở chuyến giúp tôi")));

        assertThat(reply.reply()).isEqualTo(
                "Mình không thể giúp với yêu cầu này. Bạn có thể hỏi mình về cách dùng LoadMaster.");
        assertThat(reply.navigate()).isNull();
        assertThat(reply.links()).isEmpty();
    }

    /** /chuyen/14/phuong-an: chuyến tra ra TRIP-… rồi mới so với màn PLANNER của chính chuyến đó. */
    @Test
    void openingThePlannerOfTheTripOnTheAddressIsAlreadyOpen() {
        CurrentTripResolver currentTrips = mock(CurrentTripResolver.class);
        when(currentTrips.tripCode(DISPATCHER, AssistantPage.of(new PageContext("/chuyen/14/phuong-an", null)), null))
                .thenReturn(Optional.of("TRIP-1A2B3C4D-5E6"));
        model.toolCall("open_page", "{\"target\":\"PLANNER\"}", 900, 20)
                .reply("Bạn đang ở đúng màn Phương án xếp hàng của chuyến này.", 1000, 15);

        AssistantReply reply = serviceResolving(currentTrips, linkTool(), openPageTool()).ask(
                canOpenScreens(userAt("/chuyen/14/phuong-an", DISPATCHER, null, "Mở phương án của chuyến này")));

        assertThat(lastToolResult(model.prompts().get(1))).isEqualTo(
                "{\"status\":\"ALREADY_OPEN\",\"label\":\"Phương án xếp hàng chuyến TRIP-1A2B3C4D-5E6\"}");
        assertThat(reply.navigate()).isNull();
        assertThat(reply.links()).isEmpty();
    }

    @Test
    void emptyMessageWithNothingWrittenIsUnavailableButTheTokensStillCount() {
        model.emptyReply(900, 3);

        assertThatThrownBy(() -> service(model).ask(guest(null, "Xin chào", GUEST_KEY)))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(budget.recorded).containsExactly(903L);
        assertThat(conversations.count()).isZero();
        assertThat(messages.count()).isZero();
    }

    @Test
    void emptyMessageAfterAPreambleIsUnavailableNotTheHalfSentence() {
        model.textThenToolCall("Để mình xem chuyến TRIP-1.", "get_trip", "{\"tripCode\":\"TRIP-1\"}", 900, 30)
                .emptyReply(950, 2);

        assertThatThrownBy(() -> service(model).ask(user(DISPATCHER, null, "TRIP-1 thế nào?")))
                .extracting(e -> ((AppException) e).getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE);
        assertThat(budget.recorded).containsExactly(1882L);
        assertThat(conversations.count()).isZero();
        assertThat(messages.count()).isZero();
    }

    @Test
    void viewerCommandsAreCheckedAgainstThePlanOnScreenAndSavedWithTheAnswer() {
        LoadPlanQueryService loadPlans = mock(LoadPlanQueryService.class);
        List<PlacementDetailResponse> placements = new ArrayList<>();
        for (int i = 1; i <= 120; i++) {
            placements.add(PlacementDetailResponse.builder().id((long) i).packageCode("PK-" + i).stepSequence(i)
                    .build());
        }
        when(loadPlans.getPlan(42L)).thenReturn(LoadPlanDetailResponse.builder().id(42L).placements(placements)
                .unplaced(List.of()).build());
        model.toolCall("select_package", "{\"packageCode\":\"pk-7\"}", 900, 20)
                .toolCall("set_camera_preset", "{\"preset\":\"bay-len\"}", 900, 20)
                .toolCall("set_step", "{\"step\":9999}", 900, 20)
                .toolCall("select_package", "{\"packageCode\":\"OTHER-1\"}", 900, 20)
                .toolCall("set_camera_preset", "{\"preset\":\"cua-sau\"}", 900, 20)
                .reply("Mình đã chọn PK-7 và đổi sang góc cửa sau.", 1000, 15);
        AssistantService service = service(model, new ViewerActionTools(loadPlans));
        AssistantAskCommand fromPlanner = new AssistantAskCommand(null, "PK-7 nằm đâu?", "vi",
                new PageContext("/chuyen/TRIP-1/phuong-an", null), new ViewerContext("TRIP-1", "42", null),
                DISPATCHER, null, "10.0.0.5", AssistantChannel.APP);

        AssistantReply reply = service.ask(fromPlanner);

        assertThat(reply.uiActions()).containsExactly(
                new UiAction("selectPackage", "PK-7", null, null, null, null),
                new UiAction("setCameraPreset", null, "cua-sau", null, null, null));
        verify(loadPlans, times(1)).getPlan(42L);
        AssistantConversation conversation = conversations.findByPublicId(reply.conversationId()).orElseThrow();
        assertThat(messages.findByConversationIdOrderByIdAsc(conversation.getId()).get(1).getUiActions())
                .containsExactly(Map.of("type", "selectPackage", "packageCode", "PK-7"),
                        Map.of("type", "setCameraPreset", "preset", "cua-sau"));

        model.reply("Bạn mở khung 3D để mình chọn kiện nhé.", 10, 2);
        AssistantReply outside = service.ask(user(DISPATCHER, null, "Chọn PK-7"));
        assertThat(offeredTools(model.prompts().getLast())).containsExactly("get_trip");
        assertThat(outside.uiActions()).isEmpty();
    }

    /** Hỏi từ khung 3D (có phương án đang mở) dùng mức suy nghĩ riêng; hỏi ở nơi khác, hay mã phương án sai dạng, thì không. */
    @Test
    void askingFromTheViewerUsesTheViewerEffortAndOtherTurnsKeepTheModelsOwn() {
        properties.setViewerEffort("medium");
        model.answerAlways("Được.", 10, 2);
        AssistantService service = service(model, new ViewerActionTools(mock(LoadPlanQueryService.class)));

        for (String plan : new String[] {"42", "abc", null}) {
            service.ask(new AssistantAskCommand(null, "PK-7 nằm đâu?", "vi", new PageContext("/chuyen/TRIP-1/phuong-an", null),
                    new ViewerContext("TRIP-1", plan, null), DISPATCHER, null, "10.0.0.5", AssistantChannel.APP));
        }
        service.ask(user(DISPATCHER, null, "Chuyến nào trễ?"));

        assertThat(model.prompts()).extracting(sent -> {
            AnthropicChatOptions options = (AnthropicChatOptions) sent.getOptions();
            return options.getOutputConfig() == null ? null : options.getOutputConfig().effort().orElse(null);
        }).containsExactly(OutputConfig.Effort.MEDIUM, null, null, null);
    }

    @Test
    void realRegistryGivesGuestsOnlyPricingAndLinksAndPlatformRolesNoHandoff() {
        assertThat(toolNames(ToolScope.ofGuest()))
                .containsExactlyInAnyOrder("get_pricing_plans", "suggest_link");
        assertThat(toolNames(ToolScope.ofGuest().withOpenPages()))
                .containsExactlyInAnyOrder("get_pricing_plans", "suggest_link", "open_page");
        for (UserRole role : List.of(UserRole.SYSTEM_ADMIN, UserRole.SYSTEM_MANAGER, UserRole.SYSTEM_SUPPORTER)) {
            assertThat(toolNames(ToolScope.of(role))).as(role.name()).doesNotContain("request_human_support", "open_page")
                    .contains("suggest_link");
            assertThat(toolNames(ToolScope.of(role).withOpenPages())).as(role.name())
                    .doesNotContain("request_human_support").contains("suggest_link", "open_page");
        }
        assertThat(toolNames(ToolScope.of(UserRole.DRIVER))).contains("request_human_support", "get_my_payroll");
        registry.toolsFor(ToolScope.of(UserRole.DISPATCHER), new ToolCallLog()).forEach(tool ->
                assertThat(tool.getToolDefinition().inputSchema()).as(tool.getToolDefinition().name())
                        .doesNotContain("ToolContext").doesNotContain("\"context\""));
    }

    private List<String> toolNames(ToolScope scope) {
        return registry.toolsFor(scope, new ToolCallLog()).stream().map(tool -> tool.getToolDefinition().name())
                .toList();
    }

    /** Mỗi lượt hỏi là một yêu cầu riêng: ghi xuống và đọc lại từ cơ sở dữ liệu ở lượt sau. */
    private void endRequest() {
        entityManager.flush();
        entityManager.clear();
    }

    private static List<String> offeredTools(Prompt prompt) {
        return prompt.getOptions() instanceof ToolCallingChatOptions options
                ? options.getToolCallbacks().stream().map(tool -> tool.getToolDefinition().name()).toList()
                : List.of();
    }

    /** Công cụ giả của điều phối viên: ghi lại mã chuyến được hỏi. */
    public static final class TripTools implements AssistantTool {
        private final List<String> asked = new ArrayList<>();

        @Override
        public Set<UserRole> roles() {
            return Set.of(UserRole.DISPATCHER);
        }

        @Tool(name = "get_trip", description = "Một chuyến của công ty")
        public Map<String, Object> getTrip(@ToolParam(description = "Mã chuyến") String tripCode) {
            asked.add(tripCode);
            return Map.of("tripCode", tripCode, "status", "PLANNED");
        }
    }

    private AssistantConversation existingConversation(Long userId, String guestKey, AssistantChannel channel) {
        return conversations.save(AssistantConversation.builder()
                .publicId("c_" + (userId == null ? guestKey.substring(0, 12) : "user" + userId + "conv01"))
                .userId(userId).companyId(userId == null ? null : 1L).guestKey(guestKey).channel(channel)
                .createdAt(T0).updatedAt(T0).build());
    }

    private static final class RecordingBudget implements AssistantBudget {
        private final List<Long> recorded = new ArrayList<>();
        private boolean exhausted;

        @Override
        public void ensureAvailable() {
            if (exhausted) {
                throw new AppException(ErrorCode.ASSISTANT_BUDGET_EXCEEDED);
            }
        }

        @Override
        public void record(long tokens) {
            recorded.add(tokens);
        }

        @Override
        public long remaining() {
            return exhausted ? 0 : Long.MAX_VALUE;
        }
    }
}
