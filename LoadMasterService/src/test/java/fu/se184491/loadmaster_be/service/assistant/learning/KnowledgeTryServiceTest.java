package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantBudget;
import fu.se184491.loadmaster_be.service.assistant.gate.AssistantRateLimiter;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Limits;
import fu.se184491.loadmaster_be.service.assistant.loop.AssistantLoop;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import fu.se184491.loadmaster_be.service.assistant.support.AssistantSchema;
import fu.se184491.loadmaster_be.service.assistant.support.FakeChatModel;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.service.assistant.support.RecordingModelCallScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** "Hỏi thử" một mục kiến thức: đúng prompt của kênh cộng mục đó, không công cụ, không lưu gì, tính vào hạn mức. */
class KnowledgeTryServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");
    private static final long REVIEWER = 31L;
    private static final Limits LIMITS = new Limits(40, 6_000);
    private static final String[] TABLES = {"assistant_conversations", "assistant_messages", "assistant_feedback",
            "assistant_turn_failures", "assistant_cards"};

    private final AssistantProperties properties = new AssistantProperties();
    private final FakeChatModel model = new FakeChatModel();
    private final RecordingModelCallScope scope = new RecordingModelCallScope();
    private final List<String> limiterKeys = new ArrayList<>();
    private final List<Long> recorded = new ArrayList<>();
    private boolean budgetGone;

    private JdbcTemplate jdbc;
    private JdbcKnowledgeStore store;
    private ApprovedKnowledge approvedKnowledge;
    private AssistantPromptBuilder promptBuilder;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        properties.setEnabled(true);
        useDatabase(AssistantSchema.newDatabase(true));
    }

    private void useDatabase(DataSource dataSource) {
        jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        clock = new MutableClock(T0);
        store = new JdbcKnowledgeStore(jdbc, transactions, new JdbcLearningStore(jdbc, transactions, clock));
        approvedKnowledge = new ApprovedKnowledge(store, clock);
        promptBuilder = new AssistantPromptBuilder(approvedKnowledge);
    }

    private KnowledgeTryService service() {
        return service(scope.guard(model));
    }

    private KnowledgeTryService service(ChatModel chatModel) {
        Map<String, Object> beans = chatModel == null ? Map.of() : Map.of("assistantChatModel", chatModel);
        ObjectProvider<ChatModel> provider = new StaticListableBeanFactory(beans).getBeanProvider(ChatModel.class);
        AssistantRateLimiter limiter = (key, limit) -> limiterKeys.add(key + "/" + limit);
        AssistantBudget budget = new AssistantBudget() {
            @Override
            public void ensureAvailable() {
                if (budgetGone) {
                    throw new AppException(ErrorCode.ASSISTANT_BUDGET_EXCEEDED);
                }
            }

            @Override
            public void record(long tokens) {
                recorded.add(tokens);
            }

            @Override
            public long remaining() {
                return 1;
            }
        };
        return new KnowledgeTryService(provider, properties, limiter, budget, store, approvedKnowledge, promptBuilder,
                new AssistantLoop(properties, scope), clock);
    }

    private Entry draft(AssistantChannel audience, String title, String body) {
        return store.create(audience, title, body, null, null, REVIEWER, T0);
    }

    private Entry approved(AssistantChannel audience, String title, String body) {
        Entry entry = draft(audience, title, body);
        assertThat(store.approve(entry.id(), entry.updatedAt(), REVIEWER, LIMITS, T0).result())
                .isEqualTo(KnowledgeStore.Result.DONE);
        return store.find(entry.id()).orElseThrow();
    }

    private void assertCode(ErrorCode code, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    private String system() {
        return model.prompts().getLast().getInstructions().stream().filter(SystemMessage.class::isInstance)
                .findFirst().orElseThrow().getText();
    }

    private String user() {
        return model.prompts().getLast().getInstructions().stream().filter(UserMessage.class::isInstance)
                .findFirst().orElseThrow().getText();
    }

    @Test
    void thePromptIsTheNormalOneOfTheChannelPlusTheDraftAsIfItWereApproved() {
        approved(AssistantChannel.PUBLIC, "Hotline", "Gọi số trên trang Liên hệ.");
        approved(AssistantChannel.APP, "Nhập kho", "Quét mã QR.");
        Entry publicDraft = draft(AssistantChannel.PUBLIC, "Giờ làm việc", "8 giờ đến 17 giờ.");
        Entry appDraft = draft(AssistantChannel.APP, "Xuất kho", "Chọn chuyến trước.");
        model.reply("Từ 8 giờ.", 100, 10).reply("Chọn chuyến.", 100, 10);

        assertThat(service().tryOut(publicDraft.id(), "  Mấy giờ mở cửa?  ", REVIEWER).reply()).isEqualTo("Từ 8 giờ.");
        assertThat(system()).startsWith(new AssistantPromptBuilder().systemText(AssistantChannel.PUBLIC))
                .contains("- Hotline: Gọi số trên trang Liên hệ.", "- Giờ làm việc: 8 giờ đến 17 giờ.")
                .doesNotContain("Nhập kho").doesNotContain("Xuất kho");
        assertThat(user()).startsWith("<NGỮ CẢNH LƯỢT NÀY>").endsWith("\n\nMấy giờ mở cửa?");

        assertThat(service().tryOut(appDraft.id(), "Xuất kho thế nào?", REVIEWER).reply()).isEqualTo("Chọn chuyến.");
        assertThat(system()).startsWith(new AssistantPromptBuilder().systemText(AssistantChannel.APP))
                .contains("- Hotline:", "- Nhập kho:", "- Xuất kho: Chọn chuyến trước.").doesNotContain("Giờ làm việc");
        // Hỏi thử không đổi khối thật
        assertThat(approvedKnowledge.block(AssistantChannel.APP)).doesNotContain("Xuất kho");
    }

    @Test
    void theModelGetsNoToolsAndIsCalledInsideTheModelCallScope() {
        Entry entry = draft(AssistantChannel.APP, "Mục", "Nội dung.");
        model.reply("Được.", 1, 1);

        service().tryOut(entry.id(), "Hỏi?", REVIEWER);

        assertThat(model.calls()).isEqualTo(1);
        assertThat(scope.entered()).isEqualTo(1);
        assertThat(scope.callsOutside()).isZero();
        assertThat(model.prompts().getLast().getOptions()).as("không công cụ thì giữ nguyên tuỳ chọn của mô hình").isNull();
    }

    @Test
    void nothingIsStoredNotEvenWhenTheModelFails() {
        Entry entry = draft(AssistantChannel.PUBLIC, "Mục", "Nội dung.");
        model.reply("Được.", 1, 1).fail(new IllegalStateException("hỏng"));

        service().tryOut(entry.id(), "Hỏi?", REVIEWER);
        assertCode(ErrorCode.ASSISTANT_UNAVAILABLE, () -> service().tryOut(entry.id(), "Hỏi?", REVIEWER));

        for (String table : TABLES) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).as(table).isZero();
        }
        Entry after = store.find(entry.id()).orElseThrow();
        assertThat(after.updatedAt()).isEqualTo(entry.updatedAt());
        assertThat(after.status()).isEqualTo(entry.status());
    }

    @Test
    void tokensCountAgainstTheDailyBudgetAndTheReviewerSpendsOneTurn() {
        Entry entry = draft(AssistantChannel.PUBLIC, "Mục", "Nội dung.");
        model.reply("Được.", 100, 20);

        service().tryOut(entry.id(), "Hỏi?", REVIEWER);

        assertThat(recorded).containsExactly(120L);
        assertThat(limiterKeys).containsExactly("user:31/" + properties.getUserPerHour());

        budgetGone = true;
        assertCode(ErrorCode.ASSISTANT_BUDGET_EXCEEDED, () -> service().tryOut(entry.id(), "Hỏi?", REVIEWER));
        assertThat(model.calls()).isEqualTo(1);
    }

    @Test
    void onlyDraftAndApprovedEntriesCanBeTried() {
        Entry draft = draft(AssistantChannel.PUBLIC, "Nháp", "Nội dung.");
        Entry approved = approved(AssistantChannel.PUBLIC, "Đã duyệt", "Nội dung.");
        model.answerAlways("Được.", 1, 1);

        service().tryOut(draft.id(), "Hỏi?", REVIEWER);
        service().tryOut(approved.id(), "Hỏi?", REVIEWER);
        assertThat(model.calls()).isEqualTo(2);

        for (String status : new String[] {"REJECTED", "RETIRED"}) {
            jdbc.update("update assistant_knowledge set status = ? where id = ?", status, draft.id());
            assertCode(ErrorCode.ASSISTANT_KNOWLEDGE_STATE, () -> service().tryOut(draft.id(), "Hỏi?", REVIEWER));
        }
        assertCode(ErrorCode.RESOURCE_NOT_FOUND, () -> service().tryOut(999_999L, "Hỏi?", REVIEWER));
        assertThat(model.calls()).isEqualTo(2);
        assertThat(limiterKeys).as("lỗi trước cửa không mất lượt").hasSize(2);
    }

    @Test
    void theQuestionMustHaveOneToFiveHundredCharacters() {
        Entry entry = draft(AssistantChannel.PUBLIC, "Mục", "Nội dung.");
        for (String question : new String[] {null, "", "  \n ", "x".repeat(501)}) {
            assertCode(ErrorCode.INVALID_INPUT, () -> service().tryOut(entry.id(), question, REVIEWER));
        }
        assertThat(model.calls()).isZero();

        model.answerAlways("Được.", 1, 1);
        service().tryOut(entry.id(), "  " + "x".repeat(500) + "  ", REVIEWER);
        // Đếm theo ký tự, không theo đơn vị UTF-16
        service().tryOut(entry.id(), "😀".repeat(500), REVIEWER);
        assertThat(model.calls()).isEqualTo(2);
    }

    @Test
    void theGatesComeInOrderTablesThenQuestionThenAssistantThenEntry() {
        Entry entry = draft(AssistantChannel.PUBLIC, "Mục", "Nội dung.");
        properties.setEnabled(false);
        assertCode(ErrorCode.INVALID_INPUT, () -> service().tryOut(entry.id(), " ", REVIEWER));
        assertCode(ErrorCode.ASSISTANT_UNAVAILABLE, () -> service().tryOut(999_999L, "Hỏi?", REVIEWER));
        properties.setEnabled(true);
        assertCode(ErrorCode.ASSISTANT_UNAVAILABLE, () -> service(null).tryOut(entry.id(), "Hỏi?", REVIEWER));

        useDatabase(AssistantSchema.newDatabase(false));
        assertCode(ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE, () -> service().tryOut(1, null, REVIEWER));
    }

    @Test
    void anEmptyAnswerIsUnavailable() {
        Entry entry = draft(AssistantChannel.PUBLIC, "Mục", "Nội dung.");
        model.answerAlways("   ", 10, 1);

        assertCode(ErrorCode.ASSISTANT_UNAVAILABLE, () -> service().tryOut(entry.id(), "Hỏi?", REVIEWER));
        assertThat(recorded).as("token đã gọi vẫn tính").isNotEmpty();
    }
}
