package fu.se184491.loadmaster_be.service.assistant;

import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.repository.assistant.AssistantConversationRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantMessageRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.repository.billing.SubscriptionPlanRepository;
import fu.se184491.loadmaster_be.service.assistant.cache.GuestReplyCache;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantBudget;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantRateLimiter;
import fu.se184491.loadmaster_be.service.assistant.learning.ApprovedKnowledge;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.loop.AssistantLoop;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantAskCommand;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import fu.se184491.loadmaster_be.service.assistant.support.FakeChatModel;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Câu trả lời của khách chỉ được cất dưới khoá của ĐÚNG phiên bản prompt mà mô hình đã đọc: khối kiến thức đổi giữa lúc tính
 * khoá đệm và lúc dựng prompt thì lượt đó vẫn lấy một bản chữ duy nhất cho cả hai (tránh cất câu trả lời của bản này dưới
 * khoá của bản kia rồi phát lại nhầm sau đó).
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:assistant-repository;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
class AssistantReplyCacheKnowledgeTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");
    private static final String GUEST_KEY = "guest-key-0123456789";
    private static final String QUESTION = "Giờ làm việc của LoadMaster?";

    @Autowired private AssistantConversationRepository conversations;
    @Autowired private AssistantMessageRepository messages;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private AssistantLoop loop;
    @Autowired private AssistantToolCallRepository toolCalls;

    @MockitoBean private JwtDecoder jwtDecoder;

    private final FakeChatModel model = new FakeChatModel();
    private final AssistantProperties properties = new AssistantProperties();
    private final MutableClock clock = new MutableClock(T0);
    private final KnowledgeStore store = mock(KnowledgeStore.class);
    private final ApprovedKnowledge knowledge = new ApprovedKnowledge(store, clock);
    private final SubscriptionPlanRepository planRepository = mock(SubscriptionPlanRepository.class);

    @BeforeEach
    void setUp() {
        properties.setEnabled(true);
        when(planRepository.findByActiveTrue()).thenReturn(List.of());
        when(store.available()).thenReturn(true);
    }

    private static Entry entry(String title, String body) {
        return new Entry(1, KnowledgeStatus.APPROVED, AssistantChannel.PUBLIC, title, body, null, null, 0, 7L, T0, 7L, T0, T0);
    }

    /**
     * Prompt mà việc DỰNG chữ system lần đầu trả bản 1 rồi — ngay sau đó, trước lần dựng kế tiếp — người duyệt đổi kiến
     * thức: lần dựng thứ hai trở đi trả bản 2. Ghi lại mọi bản đã trả.
     */
    private final class FlippingPromptBuilder extends AssistantPromptBuilder {
        final List<String> returned = new ArrayList<>();

        FlippingPromptBuilder() {
            super(knowledge);
        }

        @Override
        public String systemText(AssistantChannel channel) {
            String text = super.systemText(channel);
            returned.add(text);
            if (returned.size() == 1) {
                doReturn(List.of(entry("Giờ làm việc", "Từ 8 giờ đến 17 giờ."), entry("Hotline", "Gọi 1900 6868."))).when(store).approved();
                knowledge.invalidate();
            }
            return text;
        }
    }

    private AssistantService service(AssistantPromptBuilder builder, GuestReplyCache cache) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory(
                Map.<String, Object>of("assistantChatModel", (ChatModel) model));
        AssistantRateLimiter limiter = (key, limit) -> { };
        AssistantBudget budget = new AssistantBudget() {
            @Override
            public void ensureAvailable() {
            }

            @Override
            public void record(long tokens) {
            }

            @Override
            public long remaining() {
                return Long.MAX_VALUE;
            }
        };
        AssistantToolRegistry tools = new AssistantToolRegistry(List.of(), toolCalls, clock);
        return new AssistantService(beans.getBeanProvider(ChatModel.class), properties, limiter, budget, builder, loop, tools,
                conversations, messages, transactionManager, clock, cache, null, null);
    }

    private static AssistantAskCommand guest() {
        return new AssistantAskCommand(null, QUESTION, "vi", null, null, null, GUEST_KEY, "203.0.113.7",
                AssistantChannel.PUBLIC);
    }

    private String systemTextSentToTheModel() {
        Message system = model.prompts().getLast().getInstructions().getFirst();
        assertThat(system.getMessageType()).isEqualTo(MessageType.SYSTEM);
        return system.getText();
    }

    @Test
    void theSystemMessageIsBuiltFromTheSameTextTheCacheKeyWasDerivedFrom() {
        doReturn(List.of(entry("Giờ làm việc", "Từ 8 giờ đến 17 giờ."))).when(store).approved();
        FlippingPromptBuilder builder = new FlippingPromptBuilder();
        GuestReplyCache cache = new GuestReplyCache(properties, planRepository, builder, clock);
        model.answerAlways("Từ 8 giờ đến 17 giờ ạ.", 900, 20);

        service(builder, cache).ask(guest());

        String first = builder.returned.getFirst();
        assertThat(first).contains("Từ 8 giờ đến 17 giờ.").doesNotContain("Hotline");
        assertThat(systemTextSentToTheModel()).as("mô hình đọc đúng bản chữ đã dùng để tính khoá, không phải bản đổi sau đó")
                .isEqualTo(first);
        assertThat(builder.returned).as("chữ system chỉ dựng một lần cho cả khoá lẫn prompt của lượt").hasSize(1);
    }

    @Test
    void aReplyIsNeverFiledUnderTheKeyOfAnotherVersionOfTheKnowledge() {
        doReturn(List.of(entry("Giờ làm việc", "Từ 8 giờ đến 17 giờ."))).when(store).approved();
        FlippingPromptBuilder builder = new FlippingPromptBuilder();
        GuestReplyCache cache = new GuestReplyCache(properties, planRepository, builder, clock);
        model.answerAlways("Từ 8 giờ đến 17 giờ ạ.", 900, 20);
        AssistantService service = service(builder, cache);

        service.ask(guest());
        assertThat(cache.size()).isEqualTo(1);
        assertThat(model.prompts().getFirst().getInstructions().getFirst().getText())
                .as("câu trả lời đang được cất là của mô hình đã đọc bản 1").doesNotContain("Hotline");

        // Kiến thức đã là bản 2 (có thêm Hotline): lượt này hỏi lại thì phải đi hỏi mô hình, vì chưa có câu trả lời nào cho bản 2
        service.ask(guest());
        assertThat(model.calls()).isEqualTo(2);
        assertThat(systemTextSentToTheModel()).contains("Hotline");
        assertThat(cache.size()).isEqualTo(2);

        // Quay về bản 1: câu trả lời cất cho bản 1 là câu của mô hình đã đọc bản 1
        doReturn(List.of(entry("Giờ làm việc", "Từ 8 giờ đến 17 giờ."))).when(store).approved();
        knowledge.invalidate();
        service.ask(guest());
        assertThat(model.calls()).as("trúng đệm của bản 1").isEqualTo(2);
    }
}
