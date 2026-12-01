package fu.se184491.loadmaster_be.service.assistant;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.AssistantMessageRole;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.request.assistant.AssistantFeedbackRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.AssistantPublicFeedbackRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.CardOutcomeRequest;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.TripLoadPlansResponse;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.entity.assistant.AssistantConversation;
import fu.se184491.loadmaster_be.entity.assistant.AssistantMessage;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.assistant.AssistantConversationRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantMessageRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.service.assistant.card.ActionCards;
import fu.se184491.loadmaster_be.service.assistant.card.ApprovePlanCard;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantBudget;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantRateLimiter;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Rating;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Reason;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.TurnFailure;
import fu.se184491.loadmaster_be.service.assistant.loop.AssistantLoop;
import fu.se184491.loadmaster_be.service.assistant.memory.ConversationMemory;
import fu.se184491.loadmaster_be.service.assistant.memory.ConversationMemoryStore;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantAskCommand;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantCaller;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantReply;
import fu.se184491.loadmaster_be.service.assistant.model.PageContext;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import fu.se184491.loadmaster_be.service.assistant.support.FakeChatModel;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.service.assistant.support.RecordingLearningStore;
import fu.se184491.loadmaster_be.service.assistant.support.RecordingLearningStore.Card;
import fu.se184491.loadmaster_be.service.assistant.support.RecordingLearningStore.Decision;
import fu.se184491.loadmaster_be.service.assistant.support.RecordingLearningStore.Feedback;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import fu.se184491.loadmaster_be.service.assistant.tool.action.ProposeActionTool;
import fu.se184491.loadmaster_be.service.assistant.tool.action.ProposeAssignTool;
import fu.se184491.loadmaster_be.service.assistant.tool.data.RequirementsListTool;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * Lượt hỏi và các API của trợ lý ghi tín hiệu học thế nào: lượt hỏng, thẻ, kết cục thẻ, đánh giá. Kho tín hiệu là bản
 * giả ghi lại lời gọi ({@link RecordingLearningStore}); chỗ ghi SQL thật có {@code JdbcLearningStoreTest}. Chạy trên H2 như
 * {@link AssistantServiceTest}.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:assistant-repository;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
class AssistantLearningTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");
    private static final String GUEST_KEY = "guest-key-0123456789";
    private static final String TRIP = "TRIP-1A2B3C4D-5E6";
    private static final String LIST_REQUIREMENTS = "list_delivery_requirements";
    private static final String PROPOSE = "propose_assign_requirements";
    private static final String PROPOSE_BOTH = "{\"refs\":[\"R1\",\"R2\"],\"tripCode\":\"" + TRIP + "\"}";
    private static final AssistantCaller DISPATCHER =
            new AssistantCaller(8L, 1L, UserRole.DISPATCHER, "Vận tải Long Bình", "Pro");
    private static final AssistantCaller OTHER_DISPATCHER =
            new AssistantCaller(9L, 1L, UserRole.DISPATCHER, "Vận tải Long Bình", "Pro");

    @Autowired private AssistantConversationRepository conversations;
    @Autowired private AssistantMessageRepository messages;
    @Autowired private AssistantToolCallRepository toolCalls;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private AssistantPromptBuilder promptBuilder;
    @Autowired private AssistantLoop loop;

    @MockitoBean private JwtDecoder jwtDecoder;

    private final FakeChatModel model = new FakeChatModel();
    private final AssistantProperties properties = new AssistantProperties();
    private final MutableClock clock = new MutableClock(T0);
    private final RecordingLearningStore learning = new RecordingLearningStore();
    private final ConversationMemory memory = new ConversationMemory(null, clock);
    private final ExhaustibleBudget budget = new ExhaustibleBudget();
    private AssistantRateLimiter limiter = (key, limit) -> { };

    @BeforeEach
    void enable() {
        properties.setEnabled(true);
    }

    // ---- Dựng ----

    private AssistantService service(ChatModel chatModel, AssistantTool... extra) {
        return build(chatModel, promptBuilder, memory, learning, extra);
    }

    private AssistantService build(ChatModel chatModel, AssistantPromptBuilder prompts, ConversationMemory remembering,
                                   LearningStore store, AssistantTool... extra) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory(
                chatModel == null ? Map.<String, Object>of() : Map.<String, Object>of("assistantChatModel", chatModel));
        ObjectProvider<ChatModel> provider = beans.getBeanProvider(ChatModel.class);
        List<AssistantTool> all = new ArrayList<>(List.of(new TripTools()));
        all.addAll(List.of(extra));
        AssistantToolRegistry tools = new AssistantToolRegistry(all, toolCalls, clock);
        return new AssistantService(provider, properties, limiter, budget, prompts, loop, tools, conversations,
                messages, transactionManager, clock, null, null, null, remembering, store);
    }

    private static AssistantAskCommand guest(String conversationId, String message, String guestKey) {
        return new AssistantAskCommand(conversationId, message, "vi", new PageContext("/gioi-thieu", null), null,
                null, guestKey, "203.0.113.7", AssistantChannel.PUBLIC);
    }

    private static AssistantAskCommand user(AssistantCaller caller, String conversationId, String message) {
        return new AssistantAskCommand(conversationId, message, "vi", new PageContext("/chuyen", null), null,
                caller, null, "10.0.0.5", AssistantChannel.APP);
    }

    private AssistantConversation existingConversation(Long userId, String guestKey, AssistantChannel channel) {
        return conversations.save(AssistantConversation.builder()
                .publicId("c_" + (userId == null ? guestKey.substring(0, 12) : "user" + userId + "conv01"))
                .userId(userId).companyId(userId == null ? null : 1L).guestKey(guestKey).channel(channel)
                .createdAt(T0).updatedAt(T0).build());
    }

    private static ErrorCode codeOf(Throwable error) {
        return ((AppException) error).getErrorCode();
    }

    // ---- Lượt hỏng ----

    @Test
    void aTurnThatFailsAfterTheGatesRecordsOneFailureWithWhatItCostAndRethrowsTheSameError() {
        // Vòng đầu công cụ (900 + 20 token), vòng sau mô hình hỏng; mỗi lần gọi mô hình tốn 1,25 giây
        FakeChatModel fake = new FakeChatModel().toolCall("get_trip", "{\"tripCode\":\"TRIP-1\"}", 900, 20)
                .fail(new RuntimeException("Câu hỏi riêng tư không được lọt vào đây"));
        AssistantService service = service(advancing(fake, Duration.ofMillis(1250)));

        assertThatThrownBy(() -> service.ask(user(DISPATCHER, null, "  Chuyến TRIP-1 sao rồi?  ")))
                .isInstanceOf(AppException.class).satisfies(e -> assertThat(codeOf(e))
                        .isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE));

        assertThat(learning.failures).containsExactly(new TurnFailure(null, 8L, 1L, AssistantChannel.APP,
                "Chuyến TRIP-1 sao rồi?", "ASSISTANT_UNAVAILABLE", 2500, 920, T0.plusMillis(2500)));
        assertThat(conversations.count()).as("lượt hỏng không để lại hội thoại").isZero();
    }

    @Test
    void anEmptyAnswerIsAFailureToo() {
        model.emptyReply(900, 2);

        assertThatThrownBy(() -> service(model).ask(user(DISPATCHER, null, "Xin chào")))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE));

        assertThat(learning.failures).singleElement().satisfies(failure -> {
            assertThat(failure.errorCode()).isEqualTo("ASSISTANT_UNAVAILABLE");
            assertThat(failure.tokens()).isEqualTo(902);
        });
    }

    @Test
    void anUnexpectedErrorIsRecordedAsUnexpectedAndTheVerySameExceptionIsRethrown() {
        RuntimeException boom = new IllegalStateException("lỗi không liên quan tới mô hình");
        AssistantPromptBuilder broken = spy(promptBuilder);
        doThrow(boom).when(broken).systemText(any());
        AssistantService service = build(model, broken, memory, learning);

        assertThatThrownBy(() -> service.ask(user(DISPATCHER, null, "Xin chào"))).isSameAs(boom);

        assertThat(learning.failures).singleElement().satisfies(failure -> {
            assertThat(failure.errorCode()).isEqualTo("UNEXPECTED");
            assertThat(failure.question()).isEqualTo("Xin chào");
            assertThat(failure.tokens()).isZero();
        });
    }

    @Test
    void aFailureInAnExistingConversationKeepsItsIdAndAGuestFailureHasNoUser() {
        AssistantConversation mine = existingConversation(8L, null, AssistantChannel.APP);
        AssistantConversation theirs = existingConversation(null, GUEST_KEY, AssistantChannel.PUBLIC);
        model.fail(new RuntimeException("mạng đứt")).fail(new RuntimeException("mạng đứt"));
        AssistantService service = service(model);

        assertThatThrownBy(() -> service.ask(user(DISPATCHER, mine.getPublicId(), "Hỏi tiếp")))
                .isInstanceOf(AppException.class);
        assertThatThrownBy(() -> service.ask(guest(theirs.getPublicId(), "Gói Pro?", GUEST_KEY)))
                .isInstanceOf(AppException.class);

        assertThat(learning.failures).extracting(TurnFailure::conversationId, TurnFailure::userId,
                        TurnFailure::companyId, TurnFailure::channel)
                .containsExactly(
                        tuple(mine.getId(), 8L, 1L, AssistantChannel.APP),
                        tuple(theirs.getId(), null, null, AssistantChannel.PUBLIC));
    }

    @Test
    void aTurnThatFailedBecauseOfTheDatabaseIsNotRecordedBecauseTheSameDatabaseJustFailed() {
        // Lỗi DB ở ngay lượt, hoặc nằm sâu trong chuỗi nguyên nhân (bị bọc một hai lớp)
        for (RuntimeException dbError : List.of(
                new DataAccessResourceFailureException("DB không với tới"),
                new IllegalStateException("bọc", new CannotCreateTransactionException("hết kết nối")),
                new IllegalStateException("bọc sâu", new RuntimeException("giữa", new DataAccessResourceFailureException("DB"))))) {
            AssistantPromptBuilder broken = spy(promptBuilder);
            doThrow(dbError).when(broken).systemText(any());

            assertThatThrownBy(() -> build(model, broken, memory, learning).ask(user(DISPATCHER, null, "Xin chào")))
                    .isSameAs(dbError);
        }

        assertThat(learning.failureCalls).as("không ghi, cũng không thử ghi").isZero();
    }

    @Test
    void aTurnThatFailedBecauseOfOtherTransientDatabaseTroubleIsNotRecordedEither() {
        for (RuntimeException dbError : List.of(
                new QueryTimeoutException("quá giờ truy vấn"),
                new TransientDataAccessResourceException("hết kết nối thoáng qua"),
                new CannotAcquireLockException("tranh khoá"),
                new RecoverableDataAccessException("kết nối đứt, thử lại được"),
                new TransactionTimedOutException("giao dịch quá giờ"),
                new IllegalStateException("bọc", new TransactionTimedOutException("giao dịch quá giờ")))) {
            AssistantPromptBuilder broken = spy(promptBuilder);
            doThrow(dbError).when(broken).systemText(any());

            assertThatThrownBy(() -> build(model, broken, memory, learning).ask(user(DISPATCHER, null, "Xin chào")))
                    .isSameAs(dbError);
        }

        assertThat(learning.failureCalls).isZero();
    }

    /** Lỗi dữ liệu (vi phạm ràng buộc, SQL sai) không nói DB hỏng: DB vẫn với tới được nên lượt hỏng vẫn đáng ghi. */
    @Test
    void aTurnThatFailedOnADataFaultOfTheDatabaseIsStillRecorded() {
        List<RuntimeException> dataFaults = List.of(
                new DataIntegrityViolationException("vi phạm ràng buộc"),
                new IllegalStateException("bọc", new DataIntegrityViolationException("vi phạm ràng buộc, sâu")),
                new TransactionSystemException("commit không thành"));
        for (RuntimeException dataFault : dataFaults) {
            AssistantPromptBuilder broken = spy(promptBuilder);
            doThrow(dataFault).when(broken).systemText(any());

            assertThatThrownBy(() -> build(model, broken, memory, learning).ask(user(DISPATCHER, null, "Xin chào")))
                    .isSameAs(dataFault);
        }

        assertThat(learning.failures).hasSize(dataFaults.size())
                .allSatisfy(failure -> assertThat(failure.errorCode()).isEqualTo("UNEXPECTED"));
    }

    @Test
    void aBugInsideTheFailureRecordingIsOneWarnWithoutTheStackAndTheStackIsOnlyAtDebug() {
        Logger logger = (Logger) LoggerFactory.getLogger(AssistantService.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        try {
            AssistantPromptBuilder broken = spy(promptBuilder);
            doThrow(new IllegalStateException("lỗi gốc của lượt hỏi")).when(broken).systemText(any());
            learning.failureError = new NullPointerException("lỗi lập trình trong kho tín hiệu");

            assertThatThrownBy(() -> build(model, broken, memory, learning).ask(user(DISPATCHER, null, "Xin chào")))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            logger.setAdditive(true);
            logger.setLevel(null);
            logger.detachAppender(logs);
            logs.stop();
        }

        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("NullPointerException").doesNotContain("lập trình");
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.DEBUG).singleElement()
                .satisfies(event -> assertThat(event.getThrowableProxy().getClassName())
                        .isEqualTo("java.lang.NullPointerException"));
    }

    @Test
    void aBugInsideTheFailureRecordingNeverReplacesTheOriginalError() {
        RuntimeException original = new IllegalStateException("lỗi gốc của lượt hỏi");
        AssistantPromptBuilder broken = spy(promptBuilder);
        doThrow(original).when(broken).systemText(any());
        learning.failureError = new NullPointerException("lỗi lập trình trong kho tín hiệu");

        assertThatThrownBy(() -> build(model, broken, memory, learning).ask(user(DISPATCHER, null, "Xin chào")))
                .isSameAs(original);
        // Lỗi trả về cho người dùng vẫn là lỗi cũ của lượt hỏng, không phải lỗi của kho
        model.fail(new RuntimeException("mô hình hỏng"));
        assertThatThrownBy(() -> service(model).ask(user(DISPATCHER, null, "Xin chào")))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.ASSISTANT_UNAVAILABLE));

        assertThat(learning.failureCalls).isEqualTo(2);
    }

    @Test
    void aSuccessfulTurnRecordsNoFailure() {
        model.reply("Xin chào!", 900, 10);

        service(model).ask(user(DISPATCHER, null, "Xin chào"));

        assertThat(learning.failures).isEmpty();
    }

    @Test
    void gatesAndAForeignConversationAreNotTurnFailures() {
        AssistantConversation theirs = existingConversation(9L, null, AssistantChannel.APP);
        AssistantService service = service(model);

        // Không có mô hình, cờ tắt
        assertThatThrownBy(() -> build(null, promptBuilder, memory, learning).ask(user(DISPATCHER, null, "Chào")))
                .isInstanceOf(AppException.class);
        properties.setEnabled(false);
        assertThatThrownBy(() -> service.ask(user(DISPATCHER, null, "Chào"))).isInstanceOf(AppException.class);
        properties.setEnabled(true);
        // Câu hỏi rỗng, quá dài, thiếu cả người gọi lẫn mã khách
        assertThatThrownBy(() -> service.ask(user(DISPATCHER, null, "   "))).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> service.ask(user(DISPATCHER, null, "a".repeat(1001)))).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> service.ask(guest(null, "Chào", null))).isInstanceOf(AppException.class);
        // Giới hạn lượt, ngân sách ngày
        limiter = (key, limit) -> {
            throw new AppException(ErrorCode.ASSISTANT_RATE_LIMITED);
        };
        assertThatThrownBy(() -> service(model).ask(user(DISPATCHER, null, "Chào"))).isInstanceOf(AppException.class);
        limiter = (key, limit) -> { };
        budget.exhausted = true;
        assertThatThrownBy(() -> service(model).ask(user(DISPATCHER, null, "Chào"))).isInstanceOf(AppException.class);
        budget.exhausted = false;
        // Hội thoại của người khác, mã sai dạng
        assertThatThrownBy(() -> service.ask(user(DISPATCHER, theirs.getPublicId(), "Chào")))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> service.ask(user(DISPATCHER, "bad-id", "Chào")))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        assertThat(learning.failures).isEmpty();
        assertThat(model.calls()).isZero();
    }

    // ---- Thẻ ----

    @Test
    void aProposalIsRecordedAsACardOfTheSavedAssistantMessage() {
        AssistantReply reply = firstCardTurn(service(model, cardTools()));

        assertThat(learning.cards).containsExactly(new Card(reply.proposal().id(), Long.parseLong(reply.replyId()),
                ActionProposal.ASSIGN_REQUIREMENTS, TRIP, 2, T0));
        assertThat(messages.findById(Long.parseLong(reply.replyId()))).get()
                .extracting(AssistantMessage::getRole).isEqualTo(AssistantMessageRole.ASSISTANT);
    }

    @Test
    void theCardIsRecordedEvenWhenTheConversationMemoryIsOff() {
        AssistantService service = build(model, promptBuilder, null, learning, cardTools());

        AssistantReply reply = firstCardTurn(service);

        assertThat(learning.cards).extracting(Card::cardId).containsExactly(reply.proposal().id());
    }

    @Test
    void aTurnWithoutACardOrWithARefusedCardRecordsNone() {
        model.reply("Mình có thể giúp gì?", 900, 10);
        service(model, cardTools()).ask(user(DISPATCHER, null, "Chào").withSupports("proposal"));
        assertThat(learning.cards).isEmpty();

        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20).toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("Mình không thể giúp việc này.", "refusal", 1000, 15);
        AssistantReply refused = service(model, cardTools()).ask(user(DISPATCHER, null, "Đưa hai yêu cầu vào chuyến")
                .withSupports("proposal"));

        assertThat(refused.proposal()).isNull();
        assertThat(learning.cards).isEmpty();
    }

    @Test
    void theFirstOutcomeTheAppReportsIsRecordedAndReportingItAgainChangesNothing() {
        AssistantService service = service(model, cardTools());
        AssistantReply reply = firstCardTurn(service);
        String cardId = reply.proposal().id();

        service.recordCardOutcome(reply.conversationId(), cardId, new CardOutcomeRequest("PARTIAL", 1,
                List.of(new CardOutcomeRequest.Failure(1, "TRIP_NOT_EDITABLE"))), DISPATCHER);
        service.recordCardOutcome(reply.conversationId(), cardId, new CardOutcomeRequest("DONE", 2, null), DISPATCHER);
        service.recordCardOutcome(reply.conversationId(), cardId, new CardOutcomeRequest("DISMISSED", 0, null),
                DISPATCHER);

        assertThat(learning.decisions).containsExactly(
                new Decision(cardId, "PARTIAL", 1, List.of("TRIP_NOT_EDITABLE"), T0));
    }

    /** Thẻ một việc không có dòng: bảng học ghi một "dòng", và kết cục của nó được đếm trên đúng một dòng đó. */
    @Test
    void aSingleTaskCardIsRecordedAsOneLineAndItsOutcomeIsCountedAgainstThatOneLine() {
        AssistantService service = service(model, planCardTools());
        model.toolCall("propose_action", "{\"action\":\"APPROVE_PLAN\",\"option\":\"B\",\"tripCode\":\"" + TRIP + "\"}",
                950, 25).reply("Mình đã soạn thẻ duyệt phương án B, bạn kiểm lại nhé.", 1000, 15);

        AssistantReply reply = service.ask(user(DISPATCHER, null, "Duyệt phương án B của chuyến " + TRIP)
                .withSupports("proposal_v2"));
        String cardId = reply.proposal().id();

        assertThat(learning.cards).containsExactly(new Card(cardId, Long.parseLong(reply.replyId()),
                ActionProposal.APPROVE_PLAN, TRIP, 1, T0));
        assertThatThrownBy(() -> service.recordCardOutcome(reply.conversationId(), cardId,
                new CardOutcomeRequest("DONE", 2, null), DISPATCHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.INVALID_INPUT));
        assertThat(learning.decisions).isEmpty();

        service.recordCardOutcome(reply.conversationId(), cardId, new CardOutcomeRequest("FAILED", 0,
                List.of(new CardOutcomeRequest.Failure(0, "PLAN_STALE"))), DISPATCHER);

        assertThat(learning.decisions).containsExactly(new Decision(cardId, "FAILED", 0, List.of("PLAN_STALE"), T0));
    }

    /** Redis chậm thì mỗi lần đọc là một lần chờ: báo kết cục chỉ được đọc thẻ gần nhất một lần. */
    @Test
    void reportingAnOutcomeReadsTheRememberedCardFromTheStoreOnce() {
        Map<Long, String> saved = new HashMap<>();
        int[] reads = {0};
        ConversationMemory inRedis = new ConversationMemory(new ConversationMemoryStore() {
            @Override
            public Optional<String> get(long conversationId) {
                reads[0]++;
                return Optional.ofNullable(saved.get(conversationId));
            }

            @Override
            public void put(long conversationId, String json, Duration ttl) {
                saved.put(conversationId, json);
            }
        }, clock);
        AssistantService service = build(model, promptBuilder, inRedis, learning, cardTools());
        AssistantReply reply = firstCardTurn(service);
        reads[0] = 0;

        service.recordCardOutcome(reply.conversationId(), reply.proposal().id(),
                new CardOutcomeRequest("PARTIAL", 1, List.of(new CardOutcomeRequest.Failure(1, "TRIP_NOT_EDITABLE"))),
                DISPATCHER);

        assertThat(reads[0]).isEqualTo(1);
        assertThat(learning.decisions).containsExactly(
                new Decision(reply.proposal().id(), "PARTIAL", 1, List.of("TRIP_NOT_EDITABLE"), T0));
        assertThat(inRedis.lastCard(conversations.findByPublicId(reply.conversationId()).orElseThrow().getId()))
                .get().extracting(card -> card.status()).isEqualTo("PARTIAL");
    }

    @Test
    void anOutcomeThatIsRejectedRecordsNothing() {
        AssistantService service = service(model, cardTools());
        AssistantReply reply = firstCardTurn(service);
        String cardId = reply.proposal().id();
        CardOutcomeRequest done = new CardOutcomeRequest("DONE", 2, null);

        assertThatThrownBy(() -> service.recordCardOutcome(reply.conversationId(), cardId, done, OTHER_DISPATCHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> service.recordCardOutcome(reply.conversationId(), "k_AAAAAAAAAAAAAAAAAAAAAA", done,
                DISPATCHER)).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThatThrownBy(() -> service.recordCardOutcome(reply.conversationId(), cardId,
                new CardOutcomeRequest("DONE", 3, null), DISPATCHER))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.INVALID_INPUT));

        assertThat(learning.decisions).isEmpty();
    }

    // ---- Đánh giá trong ứng dụng ----

    @Test
    void anAppUserRatesTheirOwnReplyAndCanChangeTheirMind() {
        AssistantService service = service(model);
        model.reply("Chuyến đang chạy.", 900, 10);
        AssistantReply reply = service.ask(user(DISPATCHER, null, "Chuyến nào đang chạy?"));
        long replyId = Long.parseLong(reply.replyId());

        service.recordFeedback(DISPATCHER, new AssistantFeedbackRequest(reply.conversationId(), reply.replyId(),
                "DOWN", "WRONG", "Sai rồi"));
        clock.set(T0.plusSeconds(40));
        service.recordFeedback(DISPATCHER, new AssistantFeedbackRequest(reply.conversationId(), reply.replyId(),
                "UP", null, null));

        assertThat(learning.feedbacks).containsExactly(
                new Feedback(replyId, Rating.DOWN, Reason.WRONG, "Sai rồi", T0),
                new Feedback(replyId, Rating.UP, null, null, T0.plusSeconds(40)));
    }

    @Test
    void feedbackThatDoesNotBelongToTheCallerIsNotFoundAndNothingIsRecorded() {
        AssistantService service = service(model);
        model.reply("Một.", 900, 10).reply("Hai.", 900, 10).reply("Ba.", 900, 10);
        AssistantReply mine = service.ask(user(DISPATCHER, null, "Câu của tôi"));
        AssistantReply myOther = service.ask(user(DISPATCHER, null, "Câu khác của tôi"));
        AssistantReply guestReply = service.ask(guest(null, "Câu của khách", GUEST_KEY));
        long userMessageId = messages.findByConversationIdOrderByIdAsc(
                conversations.findByPublicId(mine.conversationId()).orElseThrow().getId()).getFirst().getId();
        assertThat(messages.findById(userMessageId)).get().extracting(AssistantMessage::getRole)
                .isEqualTo(AssistantMessageRole.USER);

        for (AssistantFeedbackRequest request : List.of(
                // tin của hội thoại khác (cũng của chính người gọi)
                new AssistantFeedbackRequest(mine.conversationId(), myOther.replyId(), "UP", null, null),
                // tin của người dùng
                new AssistantFeedbackRequest(mine.conversationId(), String.valueOf(userMessageId), "UP", null, null),
                // tin không có, hội thoại không có, mã sai dạng
                new AssistantFeedbackRequest(mine.conversationId(), "999999", "UP", null, null),
                new AssistantFeedbackRequest("c_AAAAAAAAAAAAAAAAAAAAAA", mine.replyId(), "UP", null, null),
                new AssistantFeedbackRequest("bad-id", mine.replyId(), "UP", null, null),
                // hội thoại của khách
                new AssistantFeedbackRequest(guestReply.conversationId(), guestReply.replyId(), "UP", null, null))) {
            assertThatThrownBy(() -> service.recordFeedback(DISPATCHER, request))
                    .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        }
        // người khác không chấm được câu trả lời của mình
        assertThatThrownBy(() -> service.recordFeedback(OTHER_DISPATCHER,
                new AssistantFeedbackRequest(mine.conversationId(), mine.replyId(), "DOWN", "WRONG", null)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));

        assertThat(learning.feedbacks).isEmpty();
    }

    // ---- Đánh giá của khách ----

    @Test
    void aGuestRatesTheirOwnReplyOnlyWithTheirOwnKey() {
        AssistantService service = service(model);
        model.reply("Gói Pro 1,2 triệu.", 900, 10).reply("Xin chào.", 900, 10);
        AssistantReply reply = service.ask(guest(null, "Gói Pro giá bao nhiêu?", GUEST_KEY));
        AssistantReply appReply = service.ask(user(DISPATCHER, null, "Chào"));

        service.recordPublicFeedback(new AssistantPublicFeedbackRequest(reply.conversationId(), GUEST_KEY,
                reply.replyId(), "DOWN", "MISSING", "Thiếu giá năm"));
        assertThat(learning.feedbacks).containsExactly(new Feedback(Long.parseLong(reply.replyId()), Rating.DOWN,
                Reason.MISSING, "Thiếu giá năm", T0));

        for (AssistantPublicFeedbackRequest request : List.of(
                new AssistantPublicFeedbackRequest(reply.conversationId(), "guest-key-of-someone-else", reply.replyId(),
                        "UP", null, null),
                // hội thoại trong ứng dụng không chấm được từ cửa công khai, dù đoán đúng mọi mã
                new AssistantPublicFeedbackRequest(appReply.conversationId(), GUEST_KEY, appReply.replyId(), "UP", null,
                        null))) {
            assertThatThrownBy(() -> service.recordPublicFeedback(request))
                    .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        }
        assertThat(learning.feedbacks).hasSize(1);
    }

    @Test
    void withoutTheLearningTablesFeedbackIsUnavailableNotAServerError() {
        AssistantService service = service(model);
        model.reply("Xin chào.", 900, 10).reply("Chào bạn.", 900, 10);
        AssistantReply appReply = service.ask(user(DISPATCHER, null, "Chào"));
        AssistantReply guestReply = service.ask(guest(null, "Chào", GUEST_KEY));
        learning.available = false;

        assertThatThrownBy(() -> service.recordFeedback(DISPATCHER, new AssistantFeedbackRequest(
                appReply.conversationId(), appReply.replyId(), "UP", null, null)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE));
        assertThatThrownBy(() -> service.recordPublicFeedback(new AssistantPublicFeedbackRequest(
                guestReply.conversationId(), GUEST_KEY, guestReply.replyId(), "UP", null, null)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE));
        // Không có kho nào (test dựng tay) thì cũng vậy
        assertThatThrownBy(() -> build(model, promptBuilder, memory, null).recordFeedback(DISPATCHER,
                new AssistantFeedbackRequest(appReply.conversationId(), appReply.replyId(), "UP", null, null)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE));

        assertThat(learning.feedbacks).isEmpty();
        // Mọi thứ khác của lượt hỏi vẫn chạy khi kho tắt
        model.reply("Vẫn trả lời.", 900, 10);
        assertThat(service.ask(user(DISPATCHER, appReply.conversationId(), "Hỏi tiếp")).reply())
                .isEqualTo("Vẫn trả lời.");
    }

    @Test
    void aFeedbackThatCouldNotBeStoredIsReportedAsUnavailableNotAsSuccess() {
        AssistantService service = service(model);
        model.reply("Xin chào.", 900, 10).reply("Chào bạn.", 900, 10);
        AssistantReply appReply = service.ask(user(DISPATCHER, null, "Chào"));
        AssistantReply guestReply = service.ask(guest(null, "Chào", GUEST_KEY));
        AssistantFeedbackRequest appRequest = new AssistantFeedbackRequest(appReply.conversationId(),
                appReply.replyId(), "UP", null, null);
        learning.feedbackStored = false;

        assertThatThrownBy(() -> service.recordFeedback(DISPATCHER, appRequest))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE));
        assertThatThrownBy(() -> service.recordPublicFeedback(new AssistantPublicFeedbackRequest(
                guestReply.conversationId(), GUEST_KEY, guestReply.replyId(), "UP", null, null)))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE));
        assertThat(learning.feedbacks).as("kho thật sự được gọi, nó báo không ghi được").hasSize(2);

        learning.feedbackStored = true;
        assertThatCode(() -> service.recordFeedback(DISPATCHER, appRequest)).doesNotThrowAnyException();
    }

    // ---- Công cụ và mô hình giả ----

    private AssistantReply firstCardTurn(AssistantService service) {
        model.toolCall(LIST_REQUIREMENTS, "{}", 900, 20)
                .toolCall(PROPOSE, PROPOSE_BOTH, 950, 25)
                .reply("Mình đã soạn thẻ đưa 2 yêu cầu vào chuyến này, bạn kiểm lại nhé.", 1000, 15);
        return service.ask(user(DISPATCHER, null, "Đưa hai yêu cầu đầu tiên vào chuyến " + TRIP)
                .withSupports("proposal"));
    }

    /** Hai công cụ của luồng soạn thẻ trên dịch vụ giả của công ty 1: hai yêu cầu chờ xếp chuyến và chuyến {@link #TRIP}. */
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
        when(trips.requireTrip(TRIP, 1L)).thenReturn(
                Trip.builder().id(40914L).tripCode(TRIP).tripName("Chuyến Bình Dương sáng 30/11")
                        .status(TripStatus.PLANNED).build());
        return new AssistantTool[]{new RequirementsListTool(currentUser, requirements),
                new ProposeAssignTool(currentUser, trips, requirements)};
    }

    /** Công cụ soạn thẻ duyệt phương án xếp hàng: chuyến {@link #TRIP} Đã lập kế hoạch có phương án B chưa duyệt. */
    private static AssistantTool[] planCardTools() {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(1L);
        TripLookupHelper trips = mock(TripLookupHelper.class);
        when(trips.requireTrip(TRIP, 1L)).thenReturn(Trip.builder().id(40914L).tripCode(TRIP)
                .status(TripStatus.PLANNED).build());
        LoadPlanQueryService loadPlans = mock(LoadPlanQueryService.class);
        when(loadPlans.getTripLoadPlans(40914L)).thenReturn(TripLoadPlansResponse.builder().tripId(40914L)
                .plans(List.of(LoadPlanDetailResponse.builder().id(3_200_456L).tripId(40914L).jobId(11L)
                        .candidateLabel("B").approved(false).stale(false).build())).build());
        return new AssistantTool[]{new ProposeActionTool(new ActionCards(List.of(
                new ApprovePlanCard(currentUser, trips, loadPlans))))};
    }

    /** Công cụ giả của điều phối viên. */
    public static final class TripTools implements AssistantTool {
        @Override
        public Set<UserRole> roles() {
            return Set.of(UserRole.DISPATCHER);
        }

        @Tool(name = "get_trip", description = "Một chuyến của công ty")
        public Map<String, Object> getTrip(@ToolParam(description = "Mã chuyến") String tripCode) {
            return Map.of("tripCode", tripCode, "status", "PLANNED");
        }
    }

    /** Mỗi lần gọi mô hình tốn {@code perCall} (đồng hồ của test chạy tới), rồi trả lời như mô hình bọc bên trong. */
    private ChatModel advancing(ChatModel inner, Duration perCall) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                clock.set(clock.instant().plus(perCall));
                return inner.call(prompt);
            }

            @Override
            public ChatOptions getOptions() {
                return inner.getOptions();
            }
        };
    }

    private static final class ExhaustibleBudget implements AssistantBudget {
        private boolean exhausted;

        @Override
        public void ensureAvailable() {
            if (exhausted) {
                throw new AppException(ErrorCode.ASSISTANT_BUDGET_EXCEEDED);
            }
        }

        @Override
        public void record(long tokens) {
        }

        @Override
        public long remaining() {
            return exhausted ? 0 : Long.MAX_VALUE;
        }
    }
}
