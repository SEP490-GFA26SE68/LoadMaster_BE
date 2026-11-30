package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Decision;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Limits;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Result;
import fu.se184491.loadmaster_be.service.assistant.support.AssistantSchema;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tầng lưu của kho kiến thức: lần ghi chen vào giữa "đọc" và "UPDATE" (một kết nối khác ghi thẳng vào hàng, mô phỏng người
 * duyệt thứ hai hay máy chủ thứ hai) phải làm lần ghi này thua, và mọi lần đọc / ghi đều có hạn giờ truy vấn.
 */
class JdbcKnowledgeStoreTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");
    private static final Limits LIMITS = new Limits(40, 6_000);
    private static final long REVIEWER = 31L;

    /** {@link JdbcTemplate} chạy một việc ngay trước câu UPDATE của kho kiến thức đầu tiên (lúc lần đọc đã xong). */
    private static final class HookedJdbcTemplate extends JdbcTemplate {
        private Runnable beforeUpdate;

        HookedJdbcTemplate(DataSource dataSource) {
            super(dataSource);
        }

        void beforeNextUpdate(Runnable hook) {
            this.beforeUpdate = hook;
        }

        @Override
        public int update(String sql, Object... args) throws DataAccessException {
            if (beforeUpdate != null && sql.startsWith("update assistant_knowledge")) {
                Runnable hook = beforeUpdate;
                beforeUpdate = null;
                hook.run();
            }
            return super.update(sql, args);
        }
    }

    private DataSource dataSource;
    /** Kết nối riêng, tự cam kết: là "người khác" ghi vào bảng. */
    private JdbcTemplate other;
    private HookedJdbcTemplate hooked;
    private MutableClock clock;
    private JdbcKnowledgeStore store;

    @BeforeEach
    void setUp() {
        dataSource = AssistantSchema.newDatabase(true);
        other = new JdbcTemplate(dataSource);
        hooked = new HookedJdbcTemplate(dataSource);
        clock = new MutableClock(T0);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        store = new JdbcKnowledgeStore(hooked, transactions, new JdbcLearningStore(hooked, transactions, clock));
    }

    private Entry draft(AssistantChannel audience, String title, String body) {
        return store.create(audience, title, body, null, null, REVIEWER, T0);
    }

    private String status(long id) {
        return other.queryForObject("select status from assistant_knowledge where id = ?", String.class, id);
    }

    private String body(long id) {
        return other.queryForObject("select body from assistant_knowledge where id = ?", String.class, id);
    }

    private void bumpVersionAndBody(long id, Instant newVersion, String newBody) {
        other.update("update assistant_knowledge set body = ?, updated_at = ? where id = ?", newBody,
                OffsetDateTime.ofInstant(newVersion, java.time.ZoneOffset.UTC), id);
    }

    // ---- Lần ghi chen giữa đọc và UPDATE ----

    @Test
    void approveThatReadTheOldVersionLosesWhenSomeoneEditsBeforeItsUpdate() {
        Entry seen = draft(AssistantChannel.PUBLIC, "Giá gói Pro", "Bản cũ 3.500.000 đ");
        hooked.beforeNextUpdate(() -> bumpVersionAndBody(seen.id(), seen.updatedAt().plusSeconds(5), "Bản người khác vừa sửa"));

        Decision decision = store.approve(seen.id(), seen.updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(60));

        assertThat(decision.result()).isEqualTo(Result.WRONG_STATE);
        assertThat(status(seen.id())).as("không duyệt nhầm bản người khác vừa sửa").isEqualTo("DRAFT");
        assertThat(body(seen.id())).isEqualTo("Bản người khác vừa sửa");
    }

    @Test
    void approveLosesWhenTheAudienceChangedUnderItEvenIfTheVersionDidNot() {
        Entry seen = draft(AssistantChannel.APP, "Mục của ứng dụng", "Nội dung");
        // Đổi đối tượng mà không đổi phiên bản (ghi thẳng vào bảng): điều kiện audience ở câu UPDATE vẫn chặn
        hooked.beforeNextUpdate(() -> other.update("update assistant_knowledge set audience = 'PUBLIC' where id = ?", seen.id()));

        Decision decision = store.approve(seen.id(), seen.updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(60));

        assertThat(decision.result()).isEqualTo(Result.WRONG_STATE);
        assertThat(status(seen.id())).isEqualTo("DRAFT");
    }

    @Test
    void editThatReadTheOldVersionLosesWhenSomeoneElseEditsFirst() {
        Entry seen = draft(AssistantChannel.PUBLIC, "Một", "Gốc");
        hooked.beforeNextUpdate(() -> bumpVersionAndBody(seen.id(), seen.updatedAt().plusSeconds(5), "Người thứ nhất"));

        Decision decision = store.edit(seen.id(), seen.updatedAt(), AssistantChannel.PUBLIC, "Một", "Người thứ hai", null, null,
                T0.plusSeconds(60));

        assertThat(decision.result()).isEqualTo(Result.WRONG_STATE);
        assertThat(body(seen.id())).as("bản của người thứ nhất không bị ghi đè").isEqualTo("Người thứ nhất");
    }

    @Test
    void rejectLosesWhenTheRowWasApprovedMeanwhile() {
        Entry seen = draft(AssistantChannel.PUBLIC, "Một", "Gốc");
        hooked.beforeNextUpdate(() -> other.update("update assistant_knowledge set status = 'APPROVED' where id = ?", seen.id()));

        Decision decision = store.decide(seen.id(), KnowledgeStatus.DRAFT, KnowledgeStatus.REJECTED, REVIEWER,
                T0.plusSeconds(60));

        assertThat(decision.result()).isEqualTo(Result.WRONG_STATE);
        assertThat(status(seen.id())).as("mục đã được duyệt không bị từ chối đè lên").isEqualTo("APPROVED");
    }

    @Test
    void decisionLosesWhenTheVersionMovedEvenIfTheStatusDidNot() {
        Entry seen = draft(AssistantChannel.PUBLIC, "Một", "Gốc");
        hooked.beforeNextUpdate(() -> bumpVersionAndBody(seen.id(), seen.updatedAt().plusSeconds(5), "Đã sửa"));

        Decision decision = store.decide(seen.id(), KnowledgeStatus.DRAFT, KnowledgeStatus.REJECTED, REVIEWER,
                T0.plusSeconds(60));

        assertThat(decision.result()).isEqualTo(Result.WRONG_STATE);
        assertThat(status(seen.id())).isEqualTo("DRAFT");
    }

    @Test
    void aRowDeletedBetweenTheReadAndTheUpdateIsNotFoundNotAConflict() {
        Entry seen = draft(AssistantChannel.PUBLIC, "Một", "Gốc");
        hooked.beforeNextUpdate(() -> other.update("delete from assistant_knowledge where id = ?", seen.id()));

        assertThat(store.approve(seen.id(), seen.updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(60)).result())
                .isEqualTo(Result.NOT_FOUND);
    }

    // ---- Kết quả khác của approve ----

    @Test
    void approveReportsWhichLimitBlockedItAndTheBodyThatStillAsksForAHuman() {
        Entry first = draft(AssistantChannel.PUBLIC, "Một", "Nội dung một");
        assertThat(store.approve(first.id(), first.updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(1)).result())
                .isEqualTo(Result.DONE);

        Entry second = draft(AssistantChannel.PUBLIC, "Hai", "Nội dung hai");
        assertThat(store.approve(second.id(), second.updatedAt(), REVIEWER, new Limits(1, 6_000), T0.plusSeconds(2)).result())
                .as("đủ số mục").isEqualTo(Result.FULL);
        assertThat(store.approve(second.id(), second.updatedAt(), REVIEWER, new Limits(40, 20), T0.plusSeconds(2)).result())
                .as("quá số ký tự của khối").isEqualTo(Result.FULL);
        assertThat(status(second.id())).isEqualTo("DRAFT");

        Entry placeholder = draft(AssistantChannel.APP, "Chờ viết", "CẦN NGƯỜI VIẾT: số điện thoại hỗ trợ");
        assertThat(store.approve(placeholder.id(), placeholder.updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(3)).result())
                .isEqualTo(Result.PLACEHOLDER);
        assertThat(status(placeholder.id())).isEqualTo("DRAFT");
    }

    @Test
    void everyWriteMovesTheVersionStrictlyForwardEvenWhenTheClockStandsStillOrGoesBack() {
        Entry created = draft(AssistantChannel.PUBLIC, "Một", "Gốc");
        Decision edited = store.edit(created.id(), created.updatedAt(), AssistantChannel.PUBLIC, "Một", "Sửa", null, null,
                T0.minusSeconds(3_600));
        assertThat(edited.result()).isEqualTo(Result.DONE);
        assertThat(edited.entry().updatedAt()).isAfter(created.updatedAt());

        Decision approved = store.approve(created.id(), edited.entry().updatedAt(), REVIEWER, LIMITS, T0.minusSeconds(3_600));
        assertThat(approved.entry().updatedAt()).isAfter(edited.entry().updatedAt());
    }

    // ---- Hạn giờ truy vấn ----

    /** Gói {@link DataSource} để ghi lại mọi {@code setQueryTimeout} mà kho đặt lên câu lệnh. */
    private static final class TimeoutRecorder {
        final List<Integer> seen = Collections.synchronizedList(new ArrayList<>());

        DataSource around(DataSource real) {
            return (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class},
                    (proxy, method, args) -> {
                        Object result = call(real, method, args);
                        return method.getName().equals("getConnection") ? wrap(Connection.class, result) : result;
                    });
        }

        private <T> T wrap(Class<T> type, Object target) {
            return type.cast(Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {type},
                    (InvocationHandler) (proxy, method, args) -> {
                        // Câu có tham số là PreparedStatement, câu trần (không tham số) là Statement: cả hai đều phải có hạn
                        if (type != Connection.class && method.getName().equals("setQueryTimeout")) {
                            seen.add((Integer) args[0]);
                        }
                        Object result = call(target, method, args);
                        if (type == Connection.class && result instanceof PreparedStatement) {
                            return wrap(PreparedStatement.class, result);
                        }
                        if (type == Connection.class && result instanceof Statement) {
                            return wrap(Statement.class, result);
                        }
                        return result;
                    }));
        }

        private static Object call(Object target, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    @Test
    void everyReadAndWriteSetsAQueryTimeoutAndThePromptReadIsTheShortest() {
        TimeoutRecorder recorder = new TimeoutRecorder();
        DataSource recorded = recorder.around(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(recorded);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(recorded);
        JdbcKnowledgeStore timed = new JdbcKnowledgeStore(jdbc, transactions, new JdbcLearningStore(jdbc, transactions, clock));

        Entry created = timed.create(AssistantChannel.PUBLIC, "Một", "Gốc", null, null, REVIEWER, T0);
        assertTimeouts(recorder, "create", JdbcKnowledgeStore.TIMEOUT_SECONDS);

        timed.list(null, 50);
        assertTimeouts(recorder, "list", JdbcKnowledgeStore.TIMEOUT_SECONDS);

        timed.find(created.id());
        assertTimeouts(recorder, "find", JdbcKnowledgeStore.TIMEOUT_SECONDS);

        Decision edited = timed.edit(created.id(), created.updatedAt(), AssistantChannel.PUBLIC, "Một", "Sửa", null, null,
                T0.plusSeconds(1));
        assertTimeouts(recorder, "edit", JdbcKnowledgeStore.TIMEOUT_SECONDS);

        Decision approved = timed.approve(created.id(), edited.entry().updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(2));
        assertThat(approved.result()).isEqualTo(Result.DONE);
        assertTimeouts(recorder, "approve", JdbcKnowledgeStore.TIMEOUT_SECONDS);

        timed.decide(created.id(), KnowledgeStatus.APPROVED, KnowledgeStatus.RETIRED, REVIEWER, T0.plusSeconds(3));
        assertTimeouts(recorder, "decide", JdbcKnowledgeStore.TIMEOUT_SECONDS);

        timed.approved();
        assertTimeouts(recorder, "approved (đường trả lời lượt hỏi)", JdbcKnowledgeStore.PROMPT_READ_TIMEOUT_SECONDS);
        assertThat(JdbcKnowledgeStore.PROMPT_READ_TIMEOUT_SECONDS).isLessThanOrEqualTo(2)
                .isLessThan(JdbcKnowledgeStore.TIMEOUT_SECONDS);
    }

    private static void assertTimeouts(TimeoutRecorder recorder, String what, int max) {
        List<Integer> seen = new ArrayList<>(recorder.seen);
        recorder.seen.clear();
        assertThat(seen).as("hạn giờ truy vấn của " + what).isNotEmpty().allSatisfy(seconds -> assertThat(seconds)
                .isBetween(1, max));
    }

    // ---- Nháp do Lumo soạn ----

    @Test
    void theNumberOfSourceQuestionsIsStoredAndAHandWrittenDraftHasNone() {
        Entry byLumo = store.create(AssistantChannel.APP, "Nhập kho", "Quét mã.", "Hỏi?", "Có mã.", 4, REVIEWER, T0);
        Entry byHand = draft(AssistantChannel.PUBLIC, "Hotline", "Trang Liên hệ.");

        assertThat(store.find(byLumo.id()).orElseThrow()).isEqualTo(byLumo);
        assertThat(byLumo.sourceCount()).isEqualTo(4);
        assertThat(byLumo.evalQuestion()).isEqualTo("Hỏi?");
        assertThat(byLumo.evalExpect()).isEqualTo("Có mã.");
        assertThat(byLumo.createdAt()).isEqualTo(T0);
        assertThat(byHand.sourceCount()).isZero();
    }

    @Test
    void titlesInUseAreEveryTitleExceptRetiredOnesOfBothAudiences() {
        draft(AssistantChannel.PUBLIC, "Nháp", "x.");
        Entry approved = draft(AssistantChannel.APP, "Đã duyệt", "x.");
        store.approve(approved.id(), approved.updatedAt(), REVIEWER, LIMITS, T0);
        Entry rejected = draft(AssistantChannel.PUBLIC, "Bị từ chối", "x.");
        other.update("update assistant_knowledge set status = 'REJECTED' where id = ?", rejected.id());
        Entry retired = draft(AssistantChannel.APP, "Đã ngừng", "x.");
        other.update("update assistant_knowledge set status = 'RETIRED' where id = ?", retired.id());

        assertThat(store.titlesInUse()).containsExactlyInAnyOrder(
                new KnowledgeStore.Title(AssistantChannel.PUBLIC, "Nháp"),
                new KnowledgeStore.Title(AssistantChannel.APP, "Đã duyệt"),
                new KnowledgeStore.Title(AssistantChannel.PUBLIC, "Bị từ chối"));
    }
}
