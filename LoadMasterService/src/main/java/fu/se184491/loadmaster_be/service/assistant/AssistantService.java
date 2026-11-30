package fu.se184491.loadmaster_be.service.assistant;

import fu.se184491.loadmaster_be.config.assistant.AssistantModelConfig;
import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.AssistantMessageRole;
import fu.se184491.loadmaster_be.constant.assistant.AssistantRoute;
import fu.se184491.loadmaster_be.dto.request.assistant.CardOutcomeRequest;
import fu.se184491.loadmaster_be.dto.response.assistant.AssistantConversationResponse;
import fu.se184491.loadmaster_be.entity.assistant.AssistantConversation;
import fu.se184491.loadmaster_be.entity.assistant.AssistantMessage;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.assistant.AssistantConversationRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantMessageRepository;
import fu.se184491.loadmaster_be.service.assistant.cache.GuestReplyCache;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantBudget;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantRateLimiter;
import fu.se184491.loadmaster_be.service.assistant.loop.AssistantLoop;
import fu.se184491.loadmaster_be.service.assistant.loop.LoopResult;
import fu.se184491.loadmaster_be.service.assistant.loop.TokenMeter;
import fu.se184491.loadmaster_be.service.assistant.memory.CardState;
import fu.se184491.loadmaster_be.service.assistant.memory.ConversationMemory;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantAskCommand;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantCaller;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantPage;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantReply;
import fu.se184491.loadmaster_be.service.assistant.model.Handoff;
import fu.se184491.loadmaster_be.service.assistant.model.TokenUsage;
import fu.se184491.loadmaster_be.service.assistant.model.UiAction;
import fu.se184491.loadmaster_be.service.assistant.model.ViewerContext;
import fu.se184491.loadmaster_be.service.assistant.output.UiActionValidator;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import fu.se184491.loadmaster_be.service.assistant.stats.RouteStatsService;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolCallLog;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Một lượt hỏi: cờ → độ dài → giới hạn lượt → ngân sách → hội thoại → mô hình → lưu. Mô hình được gọi ngoài giao dịch;
 * hội thoại mới chỉ được lưu khi mô hình trả lời được, nên lượt lỗi không để lại gì.
 *
 * <p>Lượt đầu của khách ở trang công khai đi qua {@link GuestReplyCache} sau giới hạn lượt: trúng đệm thì không chạm
 * ngân sách, không gọi mô hình, vẫn mở hội thoại mới và lưu cặp hỏi / đáp. Lượt khách nào cũng được đếm vào
 * {@link RouteStatsService} ({@code MODEL} hoặc {@code CACHED}), không kèm gì nhận diện người hỏi.
 */
@Service
public class AssistantService {

    private static final Pattern CONVERSATION_ID = Pattern.compile("^c_[A-Za-z0-9_-]{8,38}$");
    private static final Pattern PLAN_ID = Pattern.compile("^[0-9]{1,19}$");
    /** Lý do dừng của lượt trúng đệm, chỉ dùng trong bộ nhớ. */
    private static final String CACHED_STOP = "cached";
    /** {@code EMPTY}: mô hình kết thúc bằng tin không có nội dung. */
    private static final Set<String> UNCACHEABLE_STOPS = Set.of(AssistantLoop.REFUSAL, "max_tokens", AssistantLoop.EMPTY);
    /** Công cụ nói rõ chủ đề (mã chủ đề trùng với bộ câu soạn sẵn của trang công khai). */
    private static final Map<String, String> TOOL_TOPICS = Map.of("get_pricing_plans", "plans");

    private final ObjectProvider<ChatModel> chatModels;
    private final AssistantProperties properties;
    private final AssistantRateLimiter rateLimiter;
    private final AssistantBudget budget;
    private final AssistantPromptBuilder promptBuilder;
    private final AssistantLoop loop;
    private final AssistantToolRegistry tools;
    private final AssistantConversationRepository conversations;
    private final AssistantMessageRepository messages;
    private final TransactionTemplate transactions;
    private final Clock clock;
    /** {@code null}: không dùng đệm (test dựng tay). */
    private final GuestReplyCache replyCache;
    /** {@code null}: không đếm (test dựng tay). */
    private final RouteStatsService routeStats;
    /** {@code null}: không tra chuyến đang mở (test dựng tay). */
    private final CurrentTripResolver currentTrips;
    /** {@code null}: không nhớ thẻ giữa các lượt (test dựng tay). */
    private final ConversationMemory memory;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public AssistantService(@Qualifier(AssistantModelConfig.MODEL_BEAN) ObjectProvider<ChatModel> chatModels,
                            AssistantProperties properties, AssistantRateLimiter rateLimiter, AssistantBudget budget,
                            AssistantPromptBuilder promptBuilder, AssistantLoop loop, AssistantToolRegistry tools,
                            AssistantConversationRepository conversations, AssistantMessageRepository messages,
                            PlatformTransactionManager transactionManager, GuestReplyCache replyCache,
                            RouteStatsService routeStats, CurrentTripResolver currentTrips,
                            ConversationMemory memory) {
        this(chatModels, properties, rateLimiter, budget, promptBuilder, loop, tools, conversations, messages,
                transactionManager, Clock.systemUTC(), replyCache, routeStats, currentTrips, memory);
    }

    AssistantService(ObjectProvider<ChatModel> chatModels, AssistantProperties properties,
                     AssistantRateLimiter rateLimiter, AssistantBudget budget, AssistantPromptBuilder promptBuilder,
                     AssistantLoop loop, AssistantToolRegistry tools, AssistantConversationRepository conversations,
                     AssistantMessageRepository messages, PlatformTransactionManager transactionManager, Clock clock) {
        this(chatModels, properties, rateLimiter, budget, promptBuilder, loop, tools, conversations, messages,
                transactionManager, clock, null, null, null);
    }

    AssistantService(ObjectProvider<ChatModel> chatModels, AssistantProperties properties,
                     AssistantRateLimiter rateLimiter, AssistantBudget budget, AssistantPromptBuilder promptBuilder,
                     AssistantLoop loop, AssistantToolRegistry tools, AssistantConversationRepository conversations,
                     AssistantMessageRepository messages, PlatformTransactionManager transactionManager, Clock clock,
                     GuestReplyCache replyCache, RouteStatsService routeStats, CurrentTripResolver currentTrips) {
        this(chatModels, properties, rateLimiter, budget, promptBuilder, loop, tools, conversations, messages,
                transactionManager, clock, replyCache, routeStats, currentTrips, null);
    }

    AssistantService(ObjectProvider<ChatModel> chatModels, AssistantProperties properties,
                     AssistantRateLimiter rateLimiter, AssistantBudget budget, AssistantPromptBuilder promptBuilder,
                     AssistantLoop loop, AssistantToolRegistry tools, AssistantConversationRepository conversations,
                     AssistantMessageRepository messages, PlatformTransactionManager transactionManager, Clock clock,
                     GuestReplyCache replyCache, RouteStatsService routeStats, CurrentTripResolver currentTrips,
                     ConversationMemory memory) {
        this.replyCache = replyCache;
        this.routeStats = routeStats;
        this.currentTrips = currentTrips;
        this.memory = memory;
        this.chatModels = chatModels;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.budget = budget;
        this.promptBuilder = promptBuilder;
        this.loop = loop;
        this.tools = tools;
        this.conversations = conversations;
        this.messages = messages;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public AssistantReply ask(AssistantAskCommand command) {
        ChatModel model = properties.isEnabled() ? chatModels.getIfAvailable() : null;
        if (model == null) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        String question = command.message() == null ? "" : command.message().strip();
        if (question.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        if (question.codePointCount(0, question.length()) > properties.getMaxMessageChars()) {
            throw new AppException(ErrorCode.ASSISTANT_MESSAGE_TOO_LONG);
        }
        AssistantCaller caller = command.caller();
        if (caller == null && !StringUtils.hasText(command.guestKey())) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        if (caller != null) {
            rateLimiter.check("user:" + caller.userId(), properties.getUserPerHour());
        } else {
            rateLimiter.check("ip:" + Objects.requireNonNullElse(command.clientIp(), "unknown"),
                    properties.getGuestPerHour());
        }
        String locale = AssistantPromptBuilder.normalizeLocale(command.locale());
        boolean guestTurn = caller == null && command.channel() == AssistantChannel.PUBLIC;
        Optional<String> cacheKey = replyCache == null ? Optional.empty()
                : replyCache.keyFor(command, question, locale);
        if (cacheKey.isPresent()) {
            Optional<GuestReplyCache.Entry> hit = replyCache.get(cacheKey.get());
            if (hit.isPresent()) {
                return replay(command, question, locale, hit.get());
            }
        }
        budget.ensureAvailable();

        // Sau vòng gọi mô hình thực thể này là detached (ModelCallScope nhả EntityManager của request): chỉ còn dùng cho
        // save, tức merge (hội thoại không có quan hệ lazy nào)
        AssistantConversation conversation = ownedConversation(command);
        Instant askedAt = clock.instant();
        List<AssistantMessage> latest = latestMessages(conversation);
        AssistantPage page = AssistantPage.of(command.page());
        String currentTripCode = currentTrips == null ? null
                : currentTrips.tripCode(caller, page, command.viewer()).orElse(null);
        // Thẻ gần nhất của hội thoại này (chỉ người đăng nhập mới có thẻ): đọc trước khi gọi mô hình, một lần
        CardState lastCard = recalledCard(caller, conversation);
        Prompt prompt = new Prompt(promptMessages(command, page, currentTripCode, lastCard, latest, question, locale,
                askedAt));
        AssistantTurn turn = turnOf(caller, conversation, latest, question, locale, command.viewer(), page,
                currentTripCode, lastCard, command.supportsOpenPage(), command.supportsProposal());

        // Token của mọi lần gọi mô hình tính vào hạn mức, kể cả khi lượt hỏng ở vòng sau
        ToolCallLog toolLog = new ToolCallLog();
        List<ToolCallback> callbacks = tools.toolsFor(turn, toolLog);
        TokenMeter meter = new TokenMeter();
        LoopResult result;
        try {
            result = loop.run(model, prompt, callbacks, locale, meter);
        } finally {
            long spent = meter.total().total();
            if (spent > 0) {
                budget.record(spent);
            }
        }
        // Mô hình từ chối thì câu từ chối đứng một mình: không màn tự mở, không thẻ, không liên kết do công cụ gắn trước đó
        boolean refused = AssistantLoop.REFUSAL.equals(result.stopReason());
        AssistantLink navigate = refused ? null : turn.navigate();
        ActionProposal proposal = refused ? null : turn.proposal();
        List<AssistantLink> links = refused ? List.of() : turn.links();
        // Ký hiệu R1, R2… là của máy chủ và mô hình: nếu mô hình lỡ viết ra thì bỏ trước khi lưu, trả về hay đệm
        LoopResult answer = withText(withoutRefs(result, turn), navigate, proposal, locale);

        String modelName = StringUtils.hasText(answer.model()) ? answer.model() : properties.getModel();
        // Lọc lần cuối theo whitelist trên đúng phương án công cụ đã đọc; không đọc được phương án thì không có lệnh nào
        List<UiAction> uiActions = UiActionValidator.filter(turn.uiActions(), turn.loadedViewerPlan().orElse(null));
        Saved saved = Objects.requireNonNull(transactions.execute(status ->
                save(command, conversation, question, answer, modelName, askedAt, toolLog, turn, uiActions)));
        // Chỉ nhớ thẻ đã thật sự đến người dùng (proposal đã null khi mô hình từ chối), và sau khi lượt đã lưu
        rememberCard(caller, saved.conversation().getId(), proposal, turn);
        String topicId = guestTurn ? topicOf(toolLog) : null;
        if (guestTurn && routeStats != null) {
            routeStats.record(AssistantRoute.MODEL, topicId, locale);
        }
        if (cacheKey.isPresent() && cacheable(answer, turn, toolLog, uiActions)) {
            replyCache.put(cacheKey.get(), new GuestReplyCache.Entry(answer.text(), links, modelName, topicId));
        }
        return new AssistantReply(saved.conversation().getPublicId(), saved.replyId(), answer.text(), uiActions, links,
                navigate, proposal, new Handoff(turn.handoffOffered(), turn.reportedTicketCode()), answer.usage());
    }

    /** Thẻ gần nhất của một hội thoại đã có của người đăng nhập, hoặc {@code null} (hội thoại mới, khách, chưa có thẻ). */
    private CardState recalledCard(AssistantCaller caller, AssistantConversation conversation) {
        if (memory == null || caller == null || conversation == null) {
            return null;
        }
        return memory.lastCard(conversation.getId()).orElse(null);
    }

    /**
     * Nhớ thẻ vừa gửi, thay thẻ cũ của hội thoại. Mất trí nhớ không bao giờ làm hỏng lượt: {@link ConversationMemory} không
     * ném lỗi, và đây chỉ dựng thẻ từ dữ liệu của lượt.
     */
    private void rememberCard(AssistantCaller caller, Long conversationId, ActionProposal proposal,
                              AssistantTurn turn) {
        if (memory == null || caller == null || proposal == null) {
            return;
        }
        memory.remember(conversationId, CardState.opened(proposal, turn::refOf, clock.instant()));
    }

    /** Chữ của mô hình sau khi bỏ ký hiệu yêu cầu của lượt này ({@link AssistantTurn#withoutIssuedRefs}); không đổi thì giữ nguyên kết quả. */
    private static LoopResult withoutRefs(LoopResult result, AssistantTurn turn) {
        String text = turn.withoutIssuedRefs(result.text());
        return text == result.text() ? result : new LoopResult(text, result.usage(), result.stopReason(), result.model());
    }

    /**
     * Màn đã mở hay thẻ đã soạn mà mô hình không viết chữ nào: nói điều đã làm thay vì báo lỗi. Có cả thẻ lẫn màn mở thì
     * câu về thẻ thắng, vì người dùng cần biết có thẻ để kiểm và bấm Xác nhận. Không có chữ, không màn nào mở và không
     * thẻ nào thì lượt hỏng. Hai câu này không bao giờ vào đệm ({@link #cacheable}: lượt có {@code navigate} hay thẻ
     * không được đệm).
     */
    private static LoopResult withText(LoopResult result, AssistantLink navigate, ActionProposal proposal,
                                       String locale) {
        if (!result.text().isBlank()) {
            return result;
        }
        if (navigate == null && proposal == null) {
            throw new AppException(ErrorCode.ASSISTANT_UNAVAILABLE);
        }
        boolean english = "en".equals(locale);
        String text;
        if (proposal != null) {
            text = english
                    ? "I've prepared a proposal card below. Check it, then press Confirm."
                    : "Mình đã soạn thẻ đề xuất bên dưới, bạn kiểm lại rồi bấm Xác nhận.";
        } else {
            text = english
                    ? "Opening " + navigate.label() + "."
                    : "Mình đang mở màn " + navigate.label() + ".";
        }
        return new LoopResult(text, result.usage(), result.stopReason(), result.model());
    }

    /**
     * Lượt trúng đệm: không ngân sách, không mô hình. Vẫn mở hội thoại mới và lưu cặp hỏi / đáp (token 0) để câu hỏi tiếp
     * theo có ngữ cảnh như lượt gốc.
     */
    private AssistantReply replay(AssistantAskCommand command, String question, String locale,
                                  GuestReplyCache.Entry cached) {
        Instant askedAt = clock.instant();
        LoopResult result = new LoopResult(cached.text(), TokenUsage.ZERO, CACHED_STOP, cached.model());
        AssistantTurn turn = new AssistantTurn(ToolScope.ofGuest(), locale, null, false, null, List.of());
        Saved saved = Objects.requireNonNull(transactions.execute(status -> save(command, null, question, result,
                cached.model(), askedAt, new ToolCallLog(), turn, List.of())));
        if (routeStats != null) {
            routeStats.record(AssistantRoute.CACHED, cached.topicId(), locale);
        }
        // Lượt mở màn hay soạn thẻ không bao giờ vào đệm (cacheable), nên câu trả lời đã lưu không có màn để mở lại, không có thẻ.
        // replyId là tin vừa lưu cho lượt này, không phải tin của lượt gốc mà đệm lấy chữ từ đó
        return new AssistantReply(saved.conversation().getPublicId(), saved.replyId(), cached.text(), List.of(),
                cached.links(), null, null, Handoff.none(), TokenUsage.ZERO);
    }

    /**
     * Chỉ đệm câu trả lời trọn vẹn của lượt bình thường: không từ chối, không bị cắt vì {@code max_tokens}, không mời
     * chuyển nhân viên hay tạo yêu cầu hỗ trợ, không lệnh khung 3D, không mở màn, không soạn thẻ, không công cụ nào lỗi.
     */
    private static boolean cacheable(LoopResult result, AssistantTurn turn, ToolCallLog toolLog,
                                     List<UiAction> uiActions) {
        return StringUtils.hasText(result.text()) && !UNCACHEABLE_STOPS.contains(result.stopReason())
                && !turn.handoffOffered() && turn.reportedTicketCode() == null && uiActions.isEmpty()
                && turn.navigate() == null && turn.proposal() == null
                && toolLog.entries().stream().allMatch(ToolCallLog.Entry::ok);
    }

    /** Chủ đề suy được không tốn gì: từ công cụ mô hình đã gọi. Không có thì {@code null}. */
    private static String topicOf(ToolCallLog toolLog) {
        for (String name : toolLog.toolNames()) {
            String topic = TOOL_TOPICS.get(name);
            if (topic != null) {
                return topic;
            }
        }
        return null;
    }

    /** Đọc lại một hội thoại trong ứng dụng của chính người gọi; của người khác, của khách hay mã sai dạng thì như không có. */
    public AssistantConversationResponse conversation(String publicId, AssistantCaller caller) {
        AssistantConversation conversation = ownedAppConversation(publicId, caller);
        List<AssistantConversationResponse.Item> items = messages
                .findByConversationIdOrderByIdAsc(conversation.getId()).stream()
                .map(message -> new AssistantConversationResponse.Item(
                        message.getRole().name().toLowerCase(Locale.ROOT), message.getContent(),
                        message.getCreatedAt()))
                .toList();
        return new AssistantConversationResponse(conversation.getPublicId(), items);
    }

    /**
     * Kết cục của thẻ do ứng dụng báo về sau khi người dùng bấm (hoặc bỏ qua). Hội thoại phải là của chính người gọi
     * trong ứng dụng, và thẻ phải là thẻ gần nhất của nó: không thì như không có ({@code RESOURCE_NOT_FOUND}, không
     * lộ gì). Báo lại cho thẻ đã có kết cục là thành công và giữ kết cục đầu. {@code okCount} lớn hơn số dòng của thẻ là
     * {@code INVALID_INPUT}; dòng lỗi trỏ ra ngoài thẻ bị bỏ qua. Không ghi gì vào dữ liệu nghiệp vụ.
     */
    public void recordCardOutcome(String conversationPublicId, String cardId, CardOutcomeRequest outcome,
                                  AssistantCaller caller) {
        AssistantConversation conversation = ownedAppConversation(conversationPublicId, caller);
        if (memory == null || cardId == null || !ActionProposal.ID_FORMAT.matcher(cardId).matches()) {
            throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        CardState card = memory.lastCard(conversation.getId()).filter(last -> cardId.equals(last.cardId()))
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        if (outcome.okCount() > card.items().size()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        if (!memory.decide(conversation.getId(), cardId, outcome.status(), outcome.okCount(),
                failuresOf(outcome, card))) {
            throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
        }
    }

    /** Dòng lỗi theo ký hiệu của yêu cầu trên thẻ: chỉ số ngoài thẻ bị bỏ, mỗi yêu cầu giữ lỗi đầu tiên. */
    private static List<CardState.Failure> failuresOf(CardOutcomeRequest outcome, CardState card) {
        Map<String, CardState.Failure> byRef = new LinkedHashMap<>();
        for (CardOutcomeRequest.Failure failure : outcome.failures() == null
                ? List.<CardOutcomeRequest.Failure>of() : outcome.failures()) {
            if (failure == null || failure.itemIndex() >= card.items().size()) {
                continue;
            }
            String ref = card.items().get(failure.itemIndex()).ref();
            if (ref != null) {
                byRef.putIfAbsent(ref, new CardState.Failure(ref, failure.code()));
            }
        }
        return List.copyOf(byRef.values());
    }

    /** Hội thoại trong ứng dụng của chính người gọi; của người khác, của khách hay mã sai dạng thì như không có. */
    private AssistantConversation ownedAppConversation(String publicId, AssistantCaller caller) {
        if (publicId == null || !CONVERSATION_ID.matcher(publicId).matches()) {
            throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        return conversations.findByPublicId(publicId)
                .filter(found -> found.getChannel() == AssistantChannel.APP
                        && Objects.equals(found.getUserId(), caller.userId()))
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    /** Hội thoại cũ của đúng người hỏi, hoặc {@code null} khi mở hội thoại mới. Của người khác thì như không có. */
    private AssistantConversation ownedConversation(AssistantAskCommand command) {
        String id = command.conversationId();
        if (!StringUtils.hasText(id)) {
            return null;
        }
        if (!CONVERSATION_ID.matcher(id).matches()) {
            throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        AssistantConversation conversation = conversations.findByPublicId(id)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!isOwner(conversation, command)) {
            throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        return conversation;
    }

    private static boolean isOwner(AssistantConversation conversation, AssistantAskCommand command) {
        if (conversation.getChannel() != command.channel()) {
            return false;
        }
        AssistantCaller caller = command.caller();
        if (caller != null) {
            return Objects.equals(conversation.getUserId(), caller.userId());
        }
        return conversation.getUserId() == null && Objects.equals(conversation.getGuestKey(), command.guestKey());
    }

    private List<Message> promptMessages(AssistantAskCommand command, AssistantPage page, String currentTripCode,
                                         CardState lastCard, List<AssistantMessage> latest, String question,
                                         String locale, Instant askedAt) {
        List<Message> out = new ArrayList<>();
        out.add(new SystemMessage(promptBuilder.systemText(command.channel())));
        out.addAll(history(latest));
        String context = promptBuilder.turnContext(command.caller(), page, command.viewer(), currentTripCode, lastCard,
                locale, askedAt);
        out.add(new UserMessage(context + "\n\n" + question));
        return out;
    }

    /** Các tin gần nhất của hội thoại, cũ trước; hội thoại mới thì rỗng. */
    private List<AssistantMessage> latestMessages(AssistantConversation conversation) {
        if (conversation == null) {
            return List.of();
        }
        List<AssistantMessage> latest = new ArrayList<>(messages.findByConversationIdOrderByIdDesc(
                conversation.getId(), PageRequest.of(0, properties.getHistoryMessages())));
        Collections.reverse(latest);
        return latest;
    }

    /**
     * Lượt hỏi cho công cụ hành động. Lời mời chuyển nhân viên chỉ tính khi tin trợ lý liền trước mang
     * {@code handoff_offered}; các tin gần nhất cộng câu hỏi này đi vào mô tả của yêu cầu hỗ trợ. {@code opensPages}:
     * ứng dụng khách khai mở được màn, nên công cụ mở màn được mời mô hình dùng. {@code showsProposals}: ứng dụng khách
     * khai vẽ được thẻ đề xuất, nên kết quả công cụ có ký hiệu để dựng thẻ và công cụ soạn thẻ được mời điều phối viên dùng.
     * {@code lastCard}: thẻ gần nhất của hội thoại (hoặc {@code null}); ký hiệu các dòng của nó được nạp lại để lượt này
     * soạn lại được thẻ mà không phải đọc lại danh sách.
     */
    private static AssistantTurn turnOf(AssistantCaller caller, AssistantConversation conversation,
                                        List<AssistantMessage> latest, String question, String locale,
                                        ViewerContext viewer, AssistantPage page, String currentTripCode,
                                        CardState lastCard, boolean opensPages, boolean showsProposals) {
        AssistantMessage previous = latest.isEmpty() ? null : latest.getLast();
        boolean invited = previous != null && previous.getRole() == AssistantMessageRole.ASSISTANT
                && previous.isHandoffOffered();
        List<AssistantTurn.Line> recent = new ArrayList<>(latest.size() + 1);
        for (AssistantMessage message : latest) {
            recent.add(new AssistantTurn.Line(message.getRole() == AssistantMessageRole.USER, message.getContent()));
        }
        recent.add(new AssistantTurn.Line(true, question));
        Long viewerPlanId = caller == null ? null : viewerPlanId(viewer);
        ToolScope scope = viewerPlanId == null ? scopeOf(caller) : scopeOf(caller).withViewer();
        scope = opensPages ? scope.withOpenPages() : scope;
        scope = showsProposals ? scope.withProposals() : scope;
        AssistantTurn turn = new AssistantTurn(scope, locale, conversation == null ? null : conversation.getId(), invited,
                conversation == null ? null : conversation.getHandoffTicketCode(), recent, viewerPlanId,
                currentTripCode, page.pathFor(currentTripCode));
        if (lastCard != null) {
            for (CardState.CardItem item : lastCard.items()) {
                turn.seedRef(item.ref(), item.requirementId(), item.customerName(), item.destination());
            }
        }
        return turn;
    }

    /** Mã phương án khung 3D gửi kèm (chuỗi số); sai dạng thì như không có. */
    private static Long viewerPlanId(ViewerContext viewer) {
        if (viewer == null || viewer.loadPlanId() == null || !PLAN_ID.matcher(viewer.loadPlanId()).matches()) {
            return null;
        }
        try {
            return Long.valueOf(viewer.loadPlanId());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Các tin gần nhất cho mô hình, chỉ chữ. Lượt đầu phải là của người dùng nên bỏ tin trợ lý đứng đầu. */
    private static List<Message> history(List<AssistantMessage> messagesOldestFirst) {
        List<AssistantMessage> latest = new ArrayList<>(messagesOldestFirst);
        while (!latest.isEmpty() && latest.getFirst().getRole() != AssistantMessageRole.USER) {
            latest.removeFirst();
        }
        List<Message> out = new ArrayList<>(latest.size());
        for (AssistantMessage message : latest) {
            out.add(message.getRole() == AssistantMessageRole.USER
                    ? new UserMessage(message.getContent())
                    : new org.springframework.ai.chat.messages.AssistantMessage(message.getContent()));
        }
        return out;
    }

    /** Hội thoại đã lưu và mã tin trợ lý vừa lưu cho lượt này (chuỗi số). */
    private record Saved(AssistantConversation conversation, String replyId) {
    }

    private Saved save(AssistantAskCommand command, AssistantConversation existing, String question,
                       LoopResult result, String modelName, Instant askedAt,
                       ToolCallLog toolLog, AssistantTurn turn, List<UiAction> uiActions) {
        Instant answeredAt = clock.instant();
        AssistantConversation conversation = existing != null ? existing : newConversation(command, askedAt);
        conversation.setUpdatedAt(answeredAt);
        conversation = conversations.save(conversation);
        messages.save(AssistantMessage.builder()
                .conversationId(conversation.getId()).role(AssistantMessageRole.USER).content(question)
                .createdAt(askedAt).build());
        AssistantMessage answer = messages.save(AssistantMessage.builder()
                .conversationId(conversation.getId()).role(AssistantMessageRole.ASSISTANT).content(result.text())
                .inputTokens(result.usage().inputTokens()).outputTokens(result.usage().outputTokens())
                .handoffOffered(turn.handoffOffered()).uiActions(UiActionValidator.toMaps(uiActions))
                .model(modelName).createdAt(answeredAt).build());
        tools.save(toolLog, answer.getId());
        return new Saved(conversation, String.valueOf(answer.getId()));
    }

    private static ToolScope scopeOf(AssistantCaller caller) {
        return caller == null || caller.role() == null ? ToolScope.ofGuest() : ToolScope.of(caller.role());
    }

    private AssistantConversation newConversation(AssistantAskCommand command, Instant now) {
        AssistantCaller caller = command.caller();
        return AssistantConversation.builder()
                .publicId(newPublicId())
                .userId(caller == null ? null : caller.userId())
                .companyId(caller == null ? null : caller.companyId())
                .guestKey(caller == null ? command.guestKey() : null)
                .channel(command.channel())
                .createdAt(now).updatedAt(now)
                .build();
    }

    private String newPublicId() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return "c_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
