package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.helpers.VietnamTime;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Rating;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Reason;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Signals;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.TurnFailure;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.WeakKind;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.WeakQuestion;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;

/**
 * Kho tín hiệu học trên H2 {@code MODE=PostgreSQL}, bảng dựng bằng chính {@code V53} và {@code V63}; chưa chạy V63 thì
 * thiếu bảng như DB chung chưa được cập nhật.
 */
class JdbcLearningStoreTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");

    private DataSource databaseOf;
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactionManager;
    private MutableClock clock;
    private JdbcLearningStore store;
    private ListAppender<ILoggingEvent> logs;
    private Logger storeLogger;

    @BeforeEach
    void setUp() throws IOException {
        databaseOf = new DriverManagerDataSource("jdbc:h2:mem:learning-store-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(databaseOf);
        transactionManager = new DataSourceTransactionManager(databaseOf);
        clock = new MutableClock(T0);
        store = new JdbcLearningStore(jdbc, transactionManager, clock);
        runV53(databaseOf);
        logs = new ListAppender<>();
        logs.start();
        storeLogger = (Logger) LoggerFactory.getLogger(JdbcLearningStore.class);
        storeLogger.addAppender(logs);
        // Log của kho chỉ vào đây, không chảy ra console của lần chạy test (stack của lỗi cố ý gây cũng vậy)
        storeLogger.setAdditive(false);
    }

    @AfterEach
    void detachLogs() {
        storeLogger.setAdditive(true);
        storeLogger.setLevel(null);
        storeLogger.detachAppender(logs);
    }

    private void applyV63() {
        run(databaseOf, "db/migration/V63__assistant_learning.sql");
    }

    private static void run(DataSource dataSource, String script) {
        new ResourceDatabasePopulator(new ClassPathResource(script)).execute(dataSource);
    }

    /** V53 viết cho PostgreSQL: H2 không nhận {@code TIMESTAMPTZ} và {@code JSONB}, nên đổi sang kiểu tương đương của H2. */
    private static void runV53(DataSource dataSource) throws IOException {
        String script = new String(new ClassPathResource("db/migration/V53__assistant_tables.sql").getInputStream()
                .readAllBytes(), StandardCharsets.UTF_8)
                .replace("TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE").replace("JSONB", "JSON");
        new ResourceDatabasePopulator(new ByteArrayResource(script.getBytes(StandardCharsets.UTF_8))).execute(dataSource);
    }

    private long conversation(AssistantChannel channel) {
        jdbc.update("insert into assistant_conversations (public_id, channel, created_at, updated_at)"
                + " values (?, ?, ?, ?)", "c_" + UUID.randomUUID().toString().substring(0, 12), channel.name(),
                VietnamTime.local(Instant.parse("2026-11-30T02:00:00Z")), VietnamTime.local(Instant.parse("2026-11-30T02:00:00Z")));
        return jdbc.queryForObject("select max(id) from assistant_conversations", Long.class);
    }

    private long message(long conversationId, String role, String content) {
        jdbc.update("insert into assistant_messages (conversation_id, role, content, created_at) values (?, ?, ?, ?)",
                conversationId, role, content, VietnamTime.local(Instant.parse("2026-11-30T02:00:00Z")));
        return jdbc.queryForObject("select max(id) from assistant_messages", Long.class);
    }

    private Map<String, Object> only(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private static TurnFailure failure(String question, String errorCode, Instant at) {
        return new TurnFailure(null, 8L, 1L, AssistantChannel.APP, question, errorCode, 1234, 5600, at);
    }

    // ---- Thiếu bảng ----

    @Test
    void withoutTheTablesTheStoreIsUnavailableAndEveryCallIsANoOp() {
        assertThat(store.available()).isFalse();

        assertThatCode(() -> {
            store.failure(failure("Hỏi gì đó", "ASSISTANT_UNAVAILABLE", T0));
            store.card("k_AAAAAAAAAAAAAAAAAAAAAA", 1, "ASSIGN_REQUIREMENTS", "TRIP-1", 2, T0);
            store.cardDecided("k_AAAAAAAAAAAAAAAAAAAAAA", "DONE", 2, List.of(), T0);
            store.feedback(1, Rating.UP, null, null, T0);
        }).doesNotThrowAnyException();
        assertThat(store.feedback(1, Rating.UP, null, null, T0)).as("không có bảng thì không ghi").isFalse();
        assertThat(store.signals(T0.minusSeconds(60))).isEqualTo(Signals.NONE);
        assertThat(store.weakQuestions(T0.minusSeconds(60), 10)).isEmpty();
        // Thiếu bảng chỉ có đúng một dòng WARN (lúc phát hiện), không phải một dòng cho mỗi lần ghi
        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).hasSize(1);
    }

    @Test
    void missingTablesAreRecheckedAtMostEveryTenMinutesAndRememberedOnceTheyExist() {
        assertThat(store.available()).isFalse();
        applyV63();

        clock.set(T0.plus(Duration.ofMinutes(9)));
        assertThat(store.available()).as("chưa tới lúc kiểm lại").isFalse();

        clock.set(T0.plus(Duration.ofMinutes(10)));
        assertThat(store.available()).isTrue();

        // Có rồi thì nhớ mãi, không kiểm lại
        jdbc.execute("drop table assistant_cards");
        clock.set(T0.plus(Duration.ofDays(3)));
        assertThat(store.available()).isTrue();
    }

    @Test
    void oneWarnWhenTheTablesAreMissingNotOnePerCall() {
        for (int minute = 0; minute <= 40; minute += 10) {
            clock.set(T0.plus(Duration.ofMinutes(minute)));
            assertThat(store.available()).isFalse();
            assertThat(store.available()).isFalse();
        }

        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).hasSize(1);
        assertThat(logs.list.getFirst().getFormattedMessage()).contains("V63");
    }

    @Test
    void aThreadThatFindsAProbeRunningReturnsTheLastKnownAnswerAtOnceInsteadOfQueueingBehindIt() throws Exception {
        applyV63();
        CountDownLatch probing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JdbcTemplate slow = Mockito.spy(jdbc);
        Mockito.doAnswer(call -> {
            probing.countDown();
            release.await();
            return call.callRealMethod();
        }).when(slow).queryForList(contains("assistant_feedback"));
        JdbcLearningStore slowStore = new JdbcLearningStore(slow, transactionManager, clock);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> prober = threads.submit(slowStore::available);
            assertThat(probing.await(5, TimeUnit.SECONDS)).as("lần kiểm đã bắt đầu và đang kẹt").isTrue();

            Future<Boolean> bystander = threads.submit(slowStore::available);
            assertThat(bystander.get(2, TimeUnit.SECONDS)).as("không xếp hàng chờ lần kiểm; chưa biết thì là false")
                    .isFalse();

            release.countDown();
            assertThat(prober.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(slowStore.available()).isTrue();
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    void aProbeThatFailsBecauseThePoolCannotLendAConnectionIsRecheckedAfterThirtySecondsNotTenMinutes() {
        applyV63();
        RecordingTransactions flaky = new RecordingTransactions(transactionManager);
        flaky.failNext(new CannotCreateTransactionException("hết kết nối trong pool"));
        JdbcLearningStore flakyStore = new JdbcLearningStore(jdbc, flaky, clock);

        assertThat(flakyStore.available()).isFalse();
        clock.set(T0.plusSeconds(29));
        assertThat(flakyStore.available()).as("chưa tới lúc kiểm lại (nếu kiểm sớm thì đã thấy bảng)").isFalse();
        clock.set(T0.plusSeconds(30));
        assertThat(flakyStore.available()).as("DB không với tới không bị nhớ là thiếu bảng").isTrue();

        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN).hasSize(1)
                .first().satisfies(event -> assertThat(event.getFormattedMessage()).contains("30 giây"));
    }

    @Test
    void aProbeThatTimesOutIsRecheckedAfterThirtySecondsToo() {
        applyV63();
        JdbcTemplate timingOut = Mockito.spy(jdbc);
        Mockito.doThrow(new QueryTimeoutException("hết giờ chờ DB")).doCallRealMethod().when(timingOut)
                .queryForList(any(String.class));
        JdbcLearningStore timingOutStore = new JdbcLearningStore(timingOut, transactionManager, clock);

        assertThat(timingOutStore.available()).isFalse();
        clock.set(T0.plusSeconds(31));

        assertThat(timingOutStore.available()).isTrue();
    }

    @Test
    void missingTablesStayRememberedAsMissingForTheFullTenMinutes() {
        assertThat(store.available()).isFalse();
        applyV63();

        clock.set(T0.plusSeconds(31));
        assertThat(store.available()).as("thiếu bảng không kiểm lại sau 30 giây").isFalse();
    }

    // ---- Lượt hỏng ----

    @Test
    void aFailureIsOneRowAndTheQuestionIsCutAtOneThousandCharacters() {
        applyV63();
        // 1.500 ký tự gồm ký tự ngoài mặt phẳng cơ bản (hai đơn vị UTF-16): cắt theo ký tự, không theo đơn vị
        String question = "ộ😀".repeat(750);

        store.failure(new TurnFailure(42L, 8L, 1L, AssistantChannel.APP, question, "ASSISTANT_UNAVAILABLE", 1234,
                5600, T0));

        Map<String, Object> row = only("select * from assistant_turn_failures");
        assertThat(row).containsEntry("conversation_id", 42L).containsEntry("user_id", 8L)
                .containsEntry("company_id", 1L).containsEntry("channel", "APP")
                .containsEntry("error_code", "ASSISTANT_UNAVAILABLE").containsEntry("duration_ms", 1234)
                .containsEntry("tokens", 5600);
        String stored = (String) row.get("question");
        assertThat(stored.codePointCount(0, stored.length())).isEqualTo(1000);
        assertThat(stored).isEqualTo("ộ😀".repeat(500));
        assertThat(VietnamTime.instant(jdbc.queryForObject("select created_at from assistant_turn_failures", LocalDateTime.class))).isEqualTo(T0);
    }

    @Test
    void aGuestFailureHasNoUserCompanyOrConversation() {
        applyV63();

        store.failure(new TurnFailure(null, null, null, AssistantChannel.PUBLIC, "Gói Pro?", "UNEXPECTED", 10, 0, T0));

        Map<String, Object> row = only("select * from assistant_turn_failures");
        assertThat(row.get("conversation_id")).isNull();
        assertThat(row.get("user_id")).isNull();
        assertThat(row.get("company_id")).isNull();
        assertThat(row).containsEntry("channel", "PUBLIC").containsEntry("error_code", "UNEXPECTED");
    }

    @Test
    void hugeDurationsAndTokensAreClampedToTheColumnSize() {
        applyV63();

        store.failure(new TurnFailure(null, null, null, AssistantChannel.PUBLIC, "x", "UNEXPECTED",
                Long.MAX_VALUE, Long.MAX_VALUE, T0));

        assertThat(only("select * from assistant_turn_failures")).containsEntry("duration_ms", Integer.MAX_VALUE)
                .containsEntry("tokens", Integer.MAX_VALUE);
    }

    // ---- Đánh giá ----

    @Test
    void feedbackReportsWhetherTheRatingWasReallyStored() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Câu trả lời");

        assertThat(store.feedback(reply, Rating.UP, null, null, T0)).as("ghi lần đầu").isTrue();
        assertThat(store.feedback(reply, Rating.DOWN, Reason.WRONG, null, T0)).as("ghi đè").isTrue();
        assertThat(store.feedback(999, Rating.DOWN, Reason.OTHER, "x", T0)).as("khoá ngoại không cho ghi").isFalse();
        assertThat(jdbc.queryForObject("select count(*) from assistant_feedback", Integer.class)).isEqualTo(1);
    }

    @Test
    void feedbackIsReportedNotStoredWhenTheDatabaseCannotStartTheWrite() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Câu trả lời");
        RecordingTransactions broken = new RecordingTransactions(transactionManager);
        JdbcLearningStore brokenStore = new JdbcLearningStore(jdbc, broken, clock);
        assertThat(brokenStore.available()).isTrue();

        broken.failNext(new CannotCreateTransactionException("hết kết nối"));
        assertThat(brokenStore.feedback(reply, Rating.UP, null, null, T0)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from assistant_feedback", Integer.class)).isZero();
    }

    @Test
    void everyWriteRunsInAShortTransactionAndTheProbeInANewOne() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Câu trả lời");
        RecordingTransactions recording = new RecordingTransactions(transactionManager);
        JdbcLearningStore timed = new JdbcLearningStore(jdbc, recording, clock);

        timed.failure(failure("Hỏi gì đó", "UNEXPECTED", T0));
        timed.card("k_AAAAAAAAAAAAAAAAAAAAAA", reply, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, T0);
        timed.cardDecided("k_AAAAAAAAAAAAAAAAAAAAAA", "DONE", 1, List.of(), T0);
        assertThat(timed.feedback(reply, Rating.UP, null, null, T0)).isTrue();

        List<TransactionDefinition> definitions = recording.definitions;
        assertThat(definitions).hasSize(5);
        assertThat(definitions.getFirst().getPropagationBehavior())
                .as("lần kiểm bảng").isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(definitions.subList(1, 5)).allSatisfy(definition -> {
            assertThat(definition.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
            assertThat(definition.getTimeout()).as("giới hạn thời gian của một lần ghi").isEqualTo(3);
        });
        // Giới hạn thời gian không làm hỏng việc ghi trên H2
        assertThat(jdbc.queryForObject("select count(*) from assistant_turn_failures", Integer.class)).isEqualTo(1);
        assertThat(only("select * from assistant_cards")).containsEntry("status", "DONE");
        assertThat(only("select * from assistant_feedback")).containsEntry("rating", "UP");
    }

    /** Lần kiểm bảng chạy ở request đang giữ một kết nối: nó cũng không được treo quá ba giây (như một lần ghi). */
    @Test
    void theProbeInTheNewTransactionHasAThreeSecondLimitToo() {
        RecordingTransactions recording = new RecordingTransactions(transactionManager);
        JdbcLearningStore timed = new JdbcLearningStore(jdbc, recording, clock);

        assertThat(timed.available()).as("chưa có bảng").isFalse();

        assertThat(recording.definitions).singleElement().satisfies(definition -> {
            assertThat(definition.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            assertThat(definition.getTimeout()).isEqualTo(3);
        });
    }

    /**
     * WARN chỉ có tên lớp lỗi. Lần kiểm bảng hỏng có stack ở DEBUG (câu kiểm không mang chữ nào của người dùng); lần ghi hỏng
     * chỉ có chuỗi tên lớp lỗi ở DEBUG, không stack, không chữ trong lỗi.
     */
    @Test
    void aFailedProbeLogsItsStackAtDebugAndAFailedWriteOnlyTheChainOfExceptionClasses() {
        storeLogger.setLevel(Level.DEBUG);
        // Chưa có bảng: lần kiểm hỏng
        assertThat(store.available()).isFalse();
        applyV63();
        clock.set(T0.plus(JdbcLearningStore.RECHECK));
        // Tin 999 không có: khoá ngoại không cho ghi
        assertThat(store.feedback(999, Rating.DOWN, Reason.OTHER, "Ghi chú riêng tư", T0)).isFalse();

        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN)
                .allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
        List<ILoggingEvent> debugs = logs.list.stream().filter(event -> event.getLevel() == Level.DEBUG).toList();
        assertThat(debugs).hasSize(2);
        assertThat(debugs.get(0).getThrowableProxy()).isNotNull();
        assertThat(debugs.get(0).getThrowableProxy().getClassName()).contains("BadSqlGrammarException");
        assertThat(debugs.get(1).getThrowableProxy()).as("lần ghi hỏng không kèm stack").isNull();
        assertThat(debugs.get(1).getFormattedMessage()).contains("DataIntegrityViolationException >")
                .doesNotContain("riêng tư").doesNotContain("999");
    }

    /**
     * PostgreSQL ghi cả hàng vào thông điệp lỗi ({@code Failing row contains (…)}), nên thông điệp của một lần ghi hỏng không
     * được lọt vào log ở bất kỳ mức nào, kể cả DEBUG, và cả khi nó nằm sâu trong chuỗi nguyên nhân.
     */
    @Test
    void theMessageOfAFailedWriteNeverReachesTheLogNotEvenAtDebug() {
        applyV63();
        storeLogger.setLevel(Level.DEBUG);
        RecordingTransactions recording = new RecordingTransactions(transactionManager);
        JdbcLearningStore timed = new JdbcLearningStore(jdbc, recording, clock);
        assertThat(timed.available()).isTrue();
        String marker = "Failing row contains (CÂU-HỎI-RIÊNG-TƯ)";

        recording.failNext(new CannotCreateTransactionException("bọc ngoài",
                new IllegalStateException("giữa", new RuntimeException(marker))));
        timed.failure(failure("Hỏi gì đó", "UNEXPECTED", T0));
        recording.failNext(new CannotCreateTransactionException(marker));
        assertThat(timed.feedback(1, Rating.DOWN, Reason.OTHER, marker, T0)).isFalse();

        assertThat(logs.list).as("mỗi lần ghi hỏng có một WARN và một DEBUG").hasSize(4);
        assertThat(logs.list).allSatisfy(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain("CÂU-HỎI-RIÊNG-TƯ").doesNotContain("Failing row");
            assertThat(event.getThrowableProxy()).as("không stack: stack mang theo cả thông điệp").isNull();
        });
        List<String> debugs = logs.list.stream().filter(event -> event.getLevel() == Level.DEBUG)
                .map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(debugs).hasSize(2);
        assertThat(debugs.get(0)).contains("CannotCreateTransactionException > IllegalStateException > RuntimeException");
        assertThat(debugs.get(1)).contains("CannotCreateTransactionException");
    }

    @Test
    void feedbackIsStoredAndRewritingItUpdatesTheSameRow() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Câu trả lời");

        store.feedback(reply, Rating.DOWN, Reason.WRONG, "Sai số kiện", T0);
        store.feedback(reply, Rating.DOWN, Reason.MISSING, null, T0.plusSeconds(30));

        Map<String, Object> row = only("select * from assistant_feedback");
        assertThat(row).containsEntry("message_id", reply).containsEntry("rating", "DOWN")
                .containsEntry("reason", "MISSING");
        assertThat(row.get("note")).as("đổi ý thì ghi đè cả ghi chú").isNull();
        assertThat(VietnamTime.instant(jdbc.queryForObject("select created_at from assistant_feedback", LocalDateTime.class)))
                .isEqualTo(T0);
        assertThat(VietnamTime.instant(jdbc.queryForObject("select updated_at from assistant_feedback", LocalDateTime.class)))
                .isEqualTo(T0.plusSeconds(30));
    }

    @Test
    void anUpRatingDropsTheReasonButKeepsTheNote() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Câu trả lời");

        store.feedback(reply, Rating.DOWN, Reason.UNCLEAR, null, T0);
        store.feedback(reply, Rating.UP, Reason.WRONG, "Cảm ơn", T0.plusSeconds(5));

        assertThat(only("select * from assistant_feedback")).containsEntry("rating", "UP")
                .containsEntry("note", "Cảm ơn").satisfies(row -> assertThat(row.get("reason")).isNull());
    }

    @Test
    void theNoteIsCutAtThreeHundredCharactersAndABlankNoteIsNotStored() {
        applyV63();
        long first = message(conversation(AssistantChannel.APP), "ASSISTANT", "Một");
        long second = message(conversation(AssistantChannel.APP), "ASSISTANT", "Hai");

        store.feedback(first, Rating.DOWN, Reason.OTHER, "ộ".repeat(400), T0);
        store.feedback(second, Rating.DOWN, Reason.OTHER, "   ", T0);

        assertThat(jdbc.queryForObject("select note from assistant_feedback where message_id = ?", String.class, first))
                .isEqualTo("ộ".repeat(300));
        assertThat(jdbc.queryForObject("select note from assistant_feedback where message_id = ?", String.class, second))
                .isNull();
    }

    @Test
    void aConcurrentFirstRatingIsToleratedByRetryingAsAnUpdate() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Câu trả lời");
        // Một luồng khác vừa ghi dòng đánh giá đầu tiên giữa lúc "cập nhật" của lượt này thấy 0 dòng và lúc nó chèn
        jdbc.update("insert into assistant_feedback (message_id, rating, reason, note, created_at, updated_at)"
                        + " values (?, 'UP', null, null, ?, ?)", reply, VietnamTime.local(Instant.parse("2026-11-30T03:00:00Z")),
                VietnamTime.local(Instant.parse("2026-11-30T03:00:00Z")));
        JdbcTemplate racing = Mockito.spy(jdbc);
        Mockito.doReturn(0).doCallRealMethod().when(racing)
                .update(contains("update assistant_feedback"), any(), any(), any(), any(), any());
        JdbcLearningStore racingStore = new JdbcLearningStore(racing, transactionManager, clock);

        assertThat(racingStore.feedback(reply, Rating.DOWN, Reason.WRONG, "Sai", T0.plusSeconds(1)))
                .as("thắng ở lần thử lại thì vẫn là đã ghi").isTrue();

        assertThat(only("select * from assistant_feedback")).containsEntry("rating", "DOWN")
                .containsEntry("reason", "WRONG").containsEntry("note", "Sai");
        // Đường đi đúng như dự định: chèn đụng dòng vừa có (một lần), rồi cập nhật lại (hai lần cập nhật tất cả)
        Mockito.verify(racing, Mockito.times(1)).update(contains("insert into assistant_feedback"), any(), any(), any(),
                any(), any(), any());
        Mockito.verify(racing, Mockito.times(2)).update(contains("update assistant_feedback"), any(), any(), any(),
                any(), any());
    }

    // ---- Thẻ ----

    @Test
    void aCardIsStoredOpenAndTheFirstOutcomeWins() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Mình đã soạn thẻ");

        store.card("k_AAAAAAAAAAAAAAAAAAAAAA", reply, "ASSIGN_REQUIREMENTS", "TRIP-1A2B3C4D5E6F", 2, T0);

        Map<String, Object> opened = only("select * from assistant_cards");
        assertThat(opened).containsEntry("card_id", "k_AAAAAAAAAAAAAAAAAAAAAA").containsEntry("message_id", reply)
                .containsEntry("type", "ASSIGN_REQUIREMENTS").containsEntry("trip_code", "TRIP-1A2B3C4D5E6F")
                .containsEntry("item_count", 2).containsEntry("status", "OPEN");
        assertThat(opened.get("ok_count")).isNull();
        assertThat(opened.get("fail_codes")).isNull();
        assertThat(opened.get("decided_at")).isNull();

        store.cardDecided("k_AAAAAAAAAAAAAAAAAAAAAA", "PARTIAL", 1, List.of("TRIP_NOT_EDITABLE"), T0.plusSeconds(20));
        store.cardDecided("k_AAAAAAAAAAAAAAAAAAAAAA", "DONE", 2, List.of(), T0.plusSeconds(90));

        Map<String, Object> decided = only("select * from assistant_cards");
        assertThat(decided).containsEntry("status", "PARTIAL").containsEntry("ok_count", 1)
                .containsEntry("fail_codes", "[\"TRIP_NOT_EDITABLE\"]");
        assertThat(VietnamTime.instant(jdbc.queryForObject("select decided_at from assistant_cards", LocalDateTime.class)))
                .isEqualTo(T0.plusSeconds(20));
    }

    @Test
    void anOutcomeWithoutFailuresLeavesFailCodesEmptyAndAnUnknownCardChangesNothing() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Thẻ");
        store.card("k_AAAAAAAAAAAAAAAAAAAAAA", reply, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, T0);

        store.cardDecided("k_BBBBBBBBBBBBBBBBBBBBBB", "DONE", 1, List.of(), T0);
        assertThat(only("select * from assistant_cards")).containsEntry("status", "OPEN");

        store.cardDecided("k_AAAAAAAAAAAAAAAAAAAAAA", "DONE", 1, List.of(), T0);
        Map<String, Object> row = only("select * from assistant_cards");
        assertThat(row).containsEntry("status", "DONE").containsEntry("ok_count", 1);
        assertThat(row.get("fail_codes")).isNull();
    }

    // ---- Ghi hỏng thì nuốt ----

    @Test
    void aWriteThatFailsIsSwallowedAndLogsOnlyTheExceptionClass() {
        applyV63();

        // Tin 999 không có: khoá ngoại không cho ghi
        assertThatCode(() -> {
            store.feedback(999, Rating.DOWN, Reason.OTHER, "Ghi chú riêng tư của người dùng", T0);
            store.card("k_AAAAAAAAAAAAAAAAAAAAAA", 999, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, T0);
        }).doesNotThrowAnyException();

        assertThat(jdbc.queryForObject("select count(*) from assistant_feedback", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from assistant_cards", Integer.class)).isZero();
        List<ILoggingEvent> warns = logs.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
        assertThat(warns).hasSize(2);
        assertThat(warns).extracting(ILoggingEvent::getFormattedMessage)
                .allSatisfy(message -> assertThat(message).contains("Exception").doesNotContain("riêng tư")
                        .doesNotContain("k_AAAA").doesNotContain("assistant_feedback"));
        assertThat(warns).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
    }

    // ---- Truy vấn cho màn tín hiệu ----

    @Test
    void signalsCountOnlyWhatHappenedSinceTheMark() {
        applyV63();
        long conversation = conversation(AssistantChannel.APP);
        long first = message(conversation, "ASSISTANT", "Một");
        long second = message(conversation, "ASSISTANT", "Hai");
        long third = message(conversation, "ASSISTANT", "Ba");
        store.feedback(first, Rating.UP, null, null, T0.minusSeconds(100));
        store.feedback(second, Rating.UP, null, null, T0.plusSeconds(1));
        store.feedback(third, Rating.DOWN, Reason.WRONG, null, T0.plusSeconds(2));
        store.failure(failure("Cũ", "ASSISTANT_UNAVAILABLE", T0.minusSeconds(100)));
        store.failure(failure("Mới", "ASSISTANT_UNAVAILABLE", T0.plusSeconds(3)));
        for (String[] card : new String[][] {{"k_A", "DONE"}, {"k_B", "PARTIAL"}, {"k_C", "FAILED"},
                {"k_D", "DISMISSED"}, {"k_E", "OPEN"}}) {
            store.card(card[0], first, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, T0);
            if (!"OPEN".equals(card[1])) {
                store.cardDecided(card[0], card[1], 0, List.of(), T0.plusSeconds(4));
            }
        }
        store.card("k_OLD", first, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, T0.minusSeconds(200));
        store.cardDecided("k_OLD", "DONE", 1, List.of(), T0.minusSeconds(100));

        assertThat(store.signals(T0)).isEqualTo(new Signals(1, 1, 1, 3, 1));
    }

    @Test
    void weakQuestionsListNegativeRatingsAndFailuresNewestFirstWithTheQuestionBeforeTheReply() {
        applyV63();
        long conversation = conversation(AssistantChannel.PUBLIC);
        message(conversation, "USER", "Câu hỏi đầu");
        message(conversation, "ASSISTANT", "Trả lời đầu");
        message(conversation, "USER", "Gói Pro giá bao nhiêu?");
        long reply = message(conversation, "ASSISTANT", "Mình không biết.");
        store.feedback(reply, Rating.DOWN, Reason.MISSING, "Thiếu giá", T0.plusSeconds(10));
        store.failure(new TurnFailure(null, null, null, AssistantChannel.APP, "Mô hình hỏng giữa chừng",
                "ASSISTANT_UNAVAILABLE", 5, 0, T0.plusSeconds(20)));
        store.failure(failure("Quá cũ", "UNEXPECTED", T0.minusSeconds(500)));

        List<WeakQuestion> weak = store.weakQuestions(T0, 10);

        assertThat(weak).containsExactly(
                new WeakQuestion(WeakKind.FAILURE, "Mô hình hỏng giữa chừng", null, "ASSISTANT_UNAVAILABLE",
                        T0.plusSeconds(20), AssistantChannel.APP),
                new WeakQuestion(WeakKind.DOWN, "Gói Pro giá bao nhiêu?", "Mình không biết.", "MISSING",
                        T0.plusSeconds(10), AssistantChannel.PUBLIC));
        assertThat(store.weakQuestions(T0, 1)).hasSize(1).first().extracting(WeakQuestion::kind)
                .isEqualTo(WeakKind.FAILURE);
    }

    @Test
    void anUpRatingIsNotAWeakQuestion() {
        applyV63();
        long reply = message(conversation(AssistantChannel.APP), "ASSISTANT", "Tốt");
        store.feedback(reply, Rating.UP, null, null, T0.plusSeconds(1));

        assertThat(store.weakQuestions(T0, 10)).isEmpty();
    }

    /** Tin có giờ và cờ mời chuyển nhân viên do test đặt ({@link #message} luôn đặt 02:00Z, không mời). */
    private long messageAt(long conversationId, String role, String content, Instant at, boolean handoffOffered) {
        jdbc.update("insert into assistant_messages (conversation_id, role, content, handoff_offered, created_at)"
                + " values (?, ?, ?, ?, ?)", conversationId, role, content, handoffOffered,
                VietnamTime.local(at));
        return jdbc.queryForObject("select max(id) from assistant_messages", Long.class);
    }

    @Test
    void activityCountsAssistantMessagesOfBothChannelsPlusFailuresAndHandoffOffersSinceTheMark() {
        applyV63();
        long app = conversation(AssistantChannel.APP);
        long pub = conversation(AssistantChannel.PUBLIC);
        messageAt(app, "USER", "Hỏi", T0.plusSeconds(1), false);
        messageAt(app, "ASSISTANT", "Đáp", T0.plusSeconds(2), false);
        messageAt(pub, "ASSISTANT", "Mời chuyển", T0.plusSeconds(3), true);
        messageAt(pub, "ASSISTANT", "Quá cũ", T0.minusSeconds(1), true);
        store.failure(failure("Hỏng", "UNEXPECTED", T0.plusSeconds(4)));
        store.failure(failure("Hỏng cũ", "UNEXPECTED", T0.minusSeconds(1)));

        assertThat(store.activity(T0)).isEqualTo(new LearningStore.Activity(3, 1));
        assertThat(store.activity(T0.plusSeconds(3))).isEqualTo(new LearningStore.Activity(2, 1));
        assertThat(store.activity(T0.plusSeconds(10))).isEqualTo(new LearningStore.Activity(0, 0));
    }

    @Test
    void handoffQuestionsListOfferingMessagesNewestFirstWithTheQuestionBeforeThemAndSkipThoseRatedDown() {
        applyV63();
        long app = conversation(AssistantChannel.APP);
        long pub = conversation(AssistantChannel.PUBLIC);
        messageAt(pub, "USER", "Hủy hợp đồng thế nào?", T0.plusSeconds(1), false);
        messageAt(pub, "ASSISTANT", "Bạn muốn gặp nhân viên không?", T0.plusSeconds(2), true);
        messageAt(app, "USER", "Hoàn tiền giúp tôi", T0.plusSeconds(10), false);
        long rated = messageAt(app, "ASSISTANT", "Mình chuyển nhân viên nhé?", T0.plusSeconds(11), true);
        messageAt(app, "USER", "Cảm ơn", T0.plusSeconds(20), false);
        messageAt(app, "ASSISTANT", "Chuyển nhân viên cho bạn nhé", T0.plusSeconds(21), true);
        messageAt(app, "ASSISTANT", "Không mời", T0.plusSeconds(30), false);
        messageAt(pub, "ASSISTANT", "Quá cũ", T0.minusSeconds(5), true);
        store.feedback(rated, Rating.DOWN, Reason.OTHER, null, T0.plusSeconds(12));

        assertThat(store.handoffQuestions(T0, 10)).containsExactly(
                new WeakQuestion(WeakKind.HANDOFF, "Cảm ơn", "Chuyển nhân viên cho bạn nhé", null, T0.plusSeconds(21),
                        AssistantChannel.APP),
                new WeakQuestion(WeakKind.HANDOFF, "Hủy hợp đồng thế nào?", "Bạn muốn gặp nhân viên không?", null,
                        T0.plusSeconds(2), AssistantChannel.PUBLIC));
        assertThat(store.handoffQuestions(T0, 1)).hasSize(1);

        // Đổi ý thành UP: không còn là câu DOWN nên tin này quay lại danh sách mời chuyển nhân viên
        store.feedback(rated, Rating.UP, null, null, T0.plusSeconds(40));
        assertThat(store.handoffQuestions(T0, 10)).hasSize(3);
    }

    @Test
    void withoutTheTablesActivityAndHandoffQuestionsAreEmpty() {
        assertThat(store.activity(T0)).isEqualTo(LearningStore.Activity.NONE);
        assertThat(store.handoffQuestions(T0, 10)).isEmpty();
    }

    /** Bọc bộ quản lý giao dịch thật: ghi lại cách mở từng giao dịch, và có thể làm lần mở kế tiếp hỏng một lần. */
    private static final class RecordingTransactions implements PlatformTransactionManager {
        final List<TransactionDefinition> definitions = new ArrayList<>();
        private final PlatformTransactionManager inner;
        private RuntimeException failNext;

        RecordingTransactions(PlatformTransactionManager inner) {
            this.inner = inner;
        }

        void failNext(RuntimeException error) {
            this.failNext = error;
        }

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            definitions.add(definition);
            if (failNext != null) {
                RuntimeException error = failNext;
                failNext = null;
                throw error;
            }
            return inner.getTransaction(definition);
        }

        @Override
        public void commit(TransactionStatus status) {
            inner.commit(status);
        }

        @Override
        public void rollback(TransactionStatus status) {
            inner.rollback(status);
        }
    }
}
