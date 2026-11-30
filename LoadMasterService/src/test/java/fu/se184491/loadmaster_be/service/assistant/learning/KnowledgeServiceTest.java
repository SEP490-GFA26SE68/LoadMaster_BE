package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.dto.request.assistant.KnowledgeRequest;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeItemResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.LearningSignalsResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Rating;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.Reason;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.TurnFailure;
import fu.se184491.loadmaster_be.service.assistant.support.AssistantSchema;
import fu.se184491.loadmaster_be.service.assistant.support.LogCapture;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Kho kiến thức và màn tín hiệu trên H2 {@code MODE=PostgreSQL}, bảng dựng bằng chính {@code V53} và {@code V63}: chữ được
 * làm sạch, vòng đời DRAFT → APPROVED → RETIRED, giới hạn 40 mục đã duyệt, khối prompt đổi ngay khi duyệt, và các số đếm
 * cùng danh sách câu yếu (đã che thông tin riêng).
 */
class KnowledgeServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");
    private static final long SUPPORTER = 31L;

    private DataSource dataSource;
    private JdbcTemplate jdbc;
    private MutableClock clock;
    private JdbcLearningStore learning;
    private ApprovedKnowledge approvedKnowledge;
    private KnowledgeService service;

    @BeforeEach
    void setUp() {
        dataSource = AssistantSchema.newDatabase(true);
        jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        clock = new MutableClock(T0);
        learning = new JdbcLearningStore(jdbc, transactions, clock);
        JdbcKnowledgeStore store = new JdbcKnowledgeStore(jdbc, transactions, learning);
        approvedKnowledge = new ApprovedKnowledge(store, clock);
        service = new KnowledgeService(learning, store, approvedKnowledge, clock);
    }

    private static KnowledgeRequest request(String audience, String title, String body) {
        return new KnowledgeRequest(audience, title, body, null, null);
    }

    private KnowledgeItemResponse draft(String title) {
        return service.create(request("PUBLIC", title, "Nội dung của " + title), SUPPORTER);
    }

    private KnowledgeItemResponse approvedItem(String audience, String title) {
        KnowledgeItemResponse created = service.create(request(audience, title, "Nội dung của " + title), SUPPORTER);
        return service.approve(created.id(), SUPPORTER);
    }

    private static void assertCode(Runnable call, ErrorCode expected) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    // ---- Soạn và sửa ----

    @Test
    void createMakesACleanedDraftNamingTheAuthor() {
        KnowledgeItemResponse item = service.create(new KnowledgeRequest("APP", "  ## Giờ\n làm việc ",
                "Từ 8 giờ\n- đến 17 giờ <b>hằng ngày</b>", " Mấy giờ mở cửa? ", "\n"), SUPPORTER);

        assertThat(item.id()).isPositive();
        assertThat(item.status()).isEqualTo("DRAFT");
        assertThat(item.audience()).isEqualTo("APP");
        assertThat(item.title()).isEqualTo("Giờ làm việc");
        assertThat(item.body()).isEqualTo("Từ 8 giờ - đến 17 giờ bhằng ngày/b");
        assertThat(item.evalQuestion()).isEqualTo("Mấy giờ mở cửa?");
        assertThat(item.evalExpect()).isNull();
        assertThat(item.sourceCount()).isZero();
        assertThat(item.createdAt()).isEqualTo(T0);
        assertThat(item.updatedAt()).isEqualTo(T0);
        assertThat(item.decidedAt()).isNull();
        assertThat(jdbc.queryForObject("select created_by from assistant_knowledge where id = ?", Long.class, item.id()))
                .isEqualTo(SUPPORTER);
    }

    @Test
    void invalidTextOrAudienceIsRejectedAndStoresNothing() {
        assertCode(() -> service.create(request("PUBLIC", "x".repeat(121), "ok"), SUPPORTER), ErrorCode.INVALID_INPUT);
        assertCode(() -> service.create(request("PUBLIC", "ok", "y".repeat(601)), SUPPORTER), ErrorCode.INVALID_INPUT);
        assertCode(() -> service.create(request("PUBLIC", " # ", "ok"), SUPPORTER), ErrorCode.INVALID_INPUT);
        assertCode(() -> service.create(request("PUBLIC", "ok", "\n\t"), SUPPORTER), ErrorCode.INVALID_INPUT);
        assertCode(() -> service.create(new KnowledgeRequest("PUBLIC", "ok", "ok", "q".repeat(501), null), SUPPORTER),
                ErrorCode.INVALID_INPUT);
        assertCode(() -> service.create(new KnowledgeRequest("PUBLIC", "ok", "ok", null, "e".repeat(501)), SUPPORTER),
                ErrorCode.INVALID_INPUT);
        assertCode(() -> service.create(request("EVERYONE", "ok", "ok"), SUPPORTER), ErrorCode.INVALID_INPUT);
        assertCode(() -> service.create(request(null, "ok", "ok"), SUPPORTER), ErrorCode.INVALID_INPUT);

        assertThat(jdbc.queryForObject("select count(*) from assistant_knowledge", Integer.class)).isZero();
    }

    @Test
    void limitsAreInclusive() {
        KnowledgeItemResponse item = service.create(new KnowledgeRequest("PUBLIC", "t".repeat(120), "b".repeat(600),
                "q".repeat(500), "e".repeat(500)), SUPPORTER);

        assertThat(item.title()).hasSize(120);
        assertThat(item.body()).hasSize(600);
        assertThat(item.evalQuestion()).hasSize(500);
        assertThat(item.evalExpect()).hasSize(500);
    }

    @Test
    void updatingAnyStatusSendsTheItemBackToDraftAndClearsTheDecision() {
        KnowledgeItemResponse approved = approvedItem("PUBLIC", "Đã duyệt");
        clock.set(T0.plusSeconds(30));

        KnowledgeItemResponse edited = service.update(approved.id(), request("APP", "Sửa lại", "Nội dung mới"));

        assertThat(edited.status()).isEqualTo("DRAFT");
        assertThat(edited.audience()).isEqualTo("APP");
        assertThat(edited.title()).isEqualTo("Sửa lại");
        assertThat(edited.decidedAt()).isNull();
        assertThat(edited.updatedAt()).isEqualTo(T0.plusSeconds(30));
        assertThat(edited.createdAt()).isEqualTo(T0);

        KnowledgeItemResponse rejected = service.reject(draft("Bị từ chối").id(), SUPPORTER);
        assertThat(service.update(rejected.id(), request("PUBLIC", "Bị từ chối", "Viết lại")).status())
                .isEqualTo("DRAFT");
        KnowledgeItemResponse retired = service.retire(approvedItem("PUBLIC", "Sắp gỡ").id(), SUPPORTER);
        assertThat(service.update(retired.id(), request("PUBLIC", "Sắp gỡ", "Viết lại")).status())
                .isEqualTo("DRAFT");
    }

    @Test
    void updatingValidatesLikeCreatingAndAMissingItemIsNotFound() {
        long id = draft("Có").id();

        assertCode(() -> service.update(id, request("PUBLIC", "", "ok")), ErrorCode.INVALID_INPUT);
        assertCode(() -> service.update(999_999L, request("PUBLIC", "ok", "ok")), ErrorCode.RESOURCE_NOT_FOUND);
        assertThat(jdbc.queryForObject("select title from assistant_knowledge where id = ?", String.class, id))
                .isEqualTo("Có");
    }

    // ---- Duyệt ----

    @Test
    void approveRecordsWhoAndWhen() {
        long id = draft("Một").id();
        clock.set(T0.plusSeconds(90));

        KnowledgeItemResponse approved = service.approve(id, SUPPORTER);

        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.decidedAt()).isEqualTo(T0.plusSeconds(90));
        assertThat(approved.updatedAt()).isEqualTo(T0.plusSeconds(90));
        assertThat(jdbc.queryForObject("select decided_by from assistant_knowledge where id = ?", Long.class, id))
                .isEqualTo(SUPPORTER);
    }

    @Test
    void approveRejectAndRetireOnlyFromTheirOwnStatus() {
        long draftId = draft("Nháp").id();
        long approvedId = approvedItem("PUBLIC", "Đã duyệt").id();
        long rejectedId = service.reject(draft("Từ chối").id(), SUPPORTER).id();
        long retiredId = service.retire(approvedItem("PUBLIC", "Đã gỡ").id(), SUPPORTER).id();

        for (long notDraft : new long[] {approvedId, rejectedId, retiredId}) {
            assertCode(() -> service.approve(notDraft, SUPPORTER), ErrorCode.ASSISTANT_KNOWLEDGE_STATE);
            assertCode(() -> service.reject(notDraft, SUPPORTER), ErrorCode.ASSISTANT_KNOWLEDGE_STATE);
        }
        for (long notApproved : new long[] {draftId, rejectedId, retiredId}) {
            assertCode(() -> service.retire(notApproved, SUPPORTER), ErrorCode.ASSISTANT_KNOWLEDGE_STATE);
        }
        assertThat(service.retire(approvedId, SUPPORTER).status()).isEqualTo("RETIRED");
        assertThat(service.reject(draftId, SUPPORTER).status()).isEqualTo("REJECTED");
    }

    @Test
    void anItemThatDoesNotExistIsNotFoundForEveryTransition() {
        assertCode(() -> service.approve(404L, SUPPORTER), ErrorCode.RESOURCE_NOT_FOUND);
        assertCode(() -> service.reject(404L, SUPPORTER), ErrorCode.RESOURCE_NOT_FOUND);
        assertCode(() -> service.retire(404L, SUPPORTER), ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void aBodyThatStillAsksForAHumanToWriteItCannotBeApproved() {
        long placeholder = service.create(request("PUBLIC", "Giá gói Pro", "# CẦN NGƯỜI VIẾT: giá tháng và số kiện"),
                SUPPORTER).id();

        assertCode(() -> service.approve(placeholder, SUPPORTER), ErrorCode.INVALID_INPUT);
        assertThat(jdbc.queryForObject("select status from assistant_knowledge where id = ?", String.class, placeholder))
                .isEqualTo("DRAFT");

        // Người duyệt viết nốt rồi mới duyệt được
        service.update(placeholder, request("PUBLIC", "Giá gói Pro", "Gói Pro 3.500.000 đ một tháng."));
        assertThat(service.approve(placeholder, SUPPORTER).status()).isEqualTo("APPROVED");
    }

    @Test
    void theFortyFirstApprovedItemOfAnAudienceIsRefusedButTheOtherAudienceIsNotAffected() {
        for (int i = 1; i <= 40; i++) {
            approvedItem("PUBLIC", "Công khai " + i);
        }
        long forty1 = draft("Công khai 41").id();

        assertCode(() -> service.approve(forty1, SUPPORTER), ErrorCode.ASSISTANT_KNOWLEDGE_FULL);
        assertThat(jdbc.queryForObject("select status from assistant_knowledge where id = ?", String.class, forty1))
                .isEqualTo("DRAFT");
        assertThat(approvedItem("APP", "Ứng dụng 1").status()).isEqualTo("APPROVED");

        // Gỡ một mục thì duyệt được mục tiếp theo
        service.retire(jdbc.queryForObject("select min(id) from assistant_knowledge where audience = 'PUBLIC'", Long.class),
                SUPPORTER);
        assertThat(service.approve(forty1, SUPPORTER).status()).isEqualTo("APPROVED");
    }

    @Test
    void concurrentApprovalsNeverGoPastTheLimitOnOneServer() throws Exception {
        for (int i = 1; i <= 35; i++) {
            approvedItem("PUBLIC", "Đã duyệt " + i);
        }
        List<Long> drafts = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            drafts.add(draft("Chờ duyệt " + i).id());
        }
        ExecutorService threads = Executors.newFixedThreadPool(10);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (long id : drafts) {
                results.add(threads.submit(() -> {
                    go.await();
                    try {
                        service.approve(id, SUPPORTER);
                        return true;
                    } catch (AppException full) {
                        assertThat(full.getErrorCode()).isEqualTo(ErrorCode.ASSISTANT_KNOWLEDGE_FULL);
                        return false;
                    }
                }));
            }
            go.countDown();
            long succeeded = 0;
            for (Future<Boolean> result : results) {
                succeeded += result.get(20, TimeUnit.SECONDS) ? 1 : 0;
            }
            assertThat(succeeded).isEqualTo(5);
        } finally {
            threads.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from assistant_knowledge where status = 'APPROVED'", Integer.class))
                .isEqualTo(40);
    }

    // ---- Danh sách ----

    @Test
    void listFiltersByStatusNewestUpdateFirstAndCapsAtTwoHundred() {
        long first = draft("Một").id();
        clock.set(T0.plusSeconds(10));
        long second = draft("Hai").id();
        clock.set(T0.plusSeconds(20));
        long third = approvedItem("PUBLIC", "Ba").id();
        clock.set(T0.plusSeconds(30));
        service.reject(first, SUPPORTER);

        assertThat(service.list(null)).extracting(KnowledgeItemResponse::id).containsExactly(first, third, second);
        assertThat(service.list(KnowledgeStatus.DRAFT)).extracting(KnowledgeItemResponse::id).containsExactly(second);
        assertThat(service.list(KnowledgeStatus.APPROVED)).extracting(KnowledgeItemResponse::id).containsExactly(third);
        assertThat(service.list(KnowledgeStatus.RETIRED)).isEmpty();

        for (int i = 0; i < 210; i++) {
            jdbc.update("insert into assistant_knowledge (status, audience, title, body, created_at, updated_at)"
                    + " values ('DRAFT', 'APP', ?, 'nội dung', ?, ?)", "Mục " + i, OffsetDateTime.parse("2026-11-01T00:00:00Z"),
                    OffsetDateTime.parse("2026-11-01T00:00:00Z"));
        }
        assertThat(service.list(null)).hasSize(200);
    }

    // ---- Khối prompt đổi ngay ----

    @Test
    void approvingRetiringAndEditingChangeThePromptBlockWithoutWaitingForTheCache() {
        assertThat(approvedKnowledge.block(AssistantChannel.PUBLIC)).isEmpty();

        KnowledgeItemResponse item = approvedItem("PUBLIC", "Hotline");
        assertThat(approvedKnowledge.block(AssistantChannel.PUBLIC)).contains("- Hotline: Nội dung của Hotline");

        service.update(item.id(), request("PUBLIC", "Hotline", "Sửa"));
        assertThat(approvedKnowledge.block(AssistantChannel.PUBLIC)).as("sửa đưa mục về nháp").isEmpty();

        service.approve(item.id(), SUPPORTER);
        assertThat(approvedKnowledge.block(AssistantChannel.PUBLIC)).contains("- Hotline: Sửa");

        service.retire(item.id(), SUPPORTER);
        assertThat(approvedKnowledge.block(AssistantChannel.PUBLIC)).isEmpty();
    }

    @Test
    void aRejectedDraftNeverReachesThePrompt() {
        service.reject(draft("Từ chối").id(), SUPPORTER);
        draft("Mới nháp");

        assertThat(approvedKnowledge.block(AssistantChannel.APP)).isEmpty();
    }

    // ---- Thiếu bảng ----

    @Test
    void withoutTheTablesEveryOperationAnswersLearningUnavailable() {
        DataSource bare = AssistantSchema.newDatabase(false);
        JdbcTemplate bareJdbc = new JdbcTemplate(bare);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(bare);
        JdbcLearningStore bareLearning = new JdbcLearningStore(bareJdbc, transactions, clock);
        JdbcKnowledgeStore bareStore = new JdbcKnowledgeStore(bareJdbc, transactions, bareLearning);
        ApprovedKnowledge bareApproved = new ApprovedKnowledge(bareStore, clock);
        KnowledgeService bareService = new KnowledgeService(bareLearning, bareStore, bareApproved, clock);

        try (LogCapture logs = new LogCapture(JdbcLearningStore.class)) {
            assertCode(() -> bareService.signals(14), ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
            assertCode(() -> bareService.list(null), ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
            assertCode(() -> bareService.create(request("PUBLIC", "a", "b"), SUPPORTER),
                    ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
            assertCode(() -> bareService.update(1, request("PUBLIC", "a", "b")), ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
            assertCode(() -> bareService.approve(1, SUPPORTER), ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
            assertCode(() -> bareService.reject(1, SUPPORTER), ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
            assertCode(() -> bareService.retire(1, SUPPORTER), ErrorCode.ASSISTANT_LEARNING_UNAVAILABLE);
            // Còn prompt thì như cũ: không có khối, không lỗi
            assertThat(bareApproved.block(AssistantChannel.APP)).isEmpty();
            assertThat(logs.warnings()).as("thiếu bảng chỉ một dòng WARN, không mỗi lần gọi một dòng").hasSize(1);
        }
    }

    // ---- Tín hiệu ----

    private long conversation(AssistantChannel channel) {
        jdbc.update("insert into assistant_conversations (public_id, user_id, company_id, channel, created_at, updated_at)"
                        + " values (?, 8, 1, ?, ?, ?)", "c_" + UUID.randomUUID().toString().substring(0, 12), channel.name(),
                OffsetDateTime.parse("2026-11-01T00:00:00Z"), OffsetDateTime.parse("2026-11-01T00:00:00Z"));
        return jdbc.queryForObject("select max(id) from assistant_conversations", Long.class);
    }

    private long message(long conversationId, String role, String content, Instant at, boolean handoff) {
        jdbc.update("insert into assistant_messages (conversation_id, role, content, handoff_offered, created_at)"
                + " values (?, ?, ?, ?, ?)", conversationId, role, content, handoff,
                OffsetDateTime.ofInstant(at, java.time.ZoneOffset.UTC));
        return jdbc.queryForObject("select max(id) from assistant_messages", Long.class);
    }

    private Instant ago(Duration age) {
        return T0.minus(age);
    }

    @Test
    void signalsCountTurnsFeedbackFailuresHandoffsAndCardsInsideTheWindowOnly() {
        long app = conversation(AssistantChannel.APP);
        long pub = conversation(AssistantChannel.PUBLIC);
        // Trong 14 ngày: 3 tin trợ lý (hai kênh), 1 lượt hỏng; ngoài cửa sổ: 1 tin trợ lý và 1 lượt hỏng
        message(app, "USER", "Câu hỏi 1", ago(Duration.ofDays(2)), false);
        long up = message(app, "ASSISTANT", "Trả lời tốt", ago(Duration.ofDays(2)), false);
        message(pub, "USER", "Câu hỏi 2", ago(Duration.ofDays(3)), false);
        long down = message(pub, "ASSISTANT", "Trả lời dở", ago(Duration.ofDays(3)), false);
        message(app, "ASSISTANT", "Mời chuyển nhân viên", ago(Duration.ofHours(20)), true);
        message(app, "ASSISTANT", "Quá cũ", ago(Duration.ofDays(20)), true);
        learning.feedback(up, Rating.UP, null, null, ago(Duration.ofDays(2)));
        learning.feedback(down, Rating.DOWN, Reason.WRONG, null, ago(Duration.ofDays(3)));
        learning.failure(new TurnFailure(null, 8L, 1L, AssistantChannel.APP, "Lượt hỏng", "ASSISTANT_UNAVAILABLE", 10, 0,
                ago(Duration.ofHours(20))));
        learning.failure(new TurnFailure(null, 8L, 1L, AssistantChannel.APP, "Hỏng quá cũ", "UNEXPECTED", 10, 0,
                ago(Duration.ofDays(29))));
        learning.card("k_A", up, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, ago(Duration.ofDays(2)));
        learning.cardDecided("k_A", "DONE", 1, List.of(), ago(Duration.ofDays(2)));
        learning.card("k_B", up, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, ago(Duration.ofDays(2)));
        learning.cardDecided("k_B", "DISMISSED", 0, List.of(), ago(Duration.ofDays(2)));
        learning.card("k_C", up, "ASSIGN_REQUIREMENTS", "TRIP-1", 1, ago(Duration.ofDays(2)));

        LearningSignalsResponse signals = service.signals(14);

        assertThat(signals.days()).isEqualTo(14);
        assertThat(signals.turns()).as("3 tin trợ lý + 1 lượt hỏng").isEqualTo(4);
        assertThat(signals.up()).isEqualTo(1);
        assertThat(signals.down()).isEqualTo(1);
        assertThat(signals.failures()).isEqualTo(1);
        assertThat(signals.handoffs()).isEqualTo(1);
        assertThat(signals.cardsConfirmed()).isEqualTo(1);
        assertThat(signals.cardsDismissed()).isEqualTo(1);

        assertThat(service.signals(1).turns()).as("cửa sổ 1 ngày: tin mời chuyển nhân viên và lượt hỏng của 20 giờ trước")
                .isEqualTo(2);
        assertThat(service.signals(30).turns()).as("30 ngày thêm tin cũ và lượt hỏng cũ").isEqualTo(6);
    }

    @Test
    void weakQuestionsMixDownFailureAndHandoffNewestFirstWithoutAnyIdentity() {
        long app = conversation(AssistantChannel.APP);
        long pub = conversation(AssistantChannel.PUBLIC);
        message(pub, "USER", "Gói Pro giá bao nhiêu?", ago(Duration.ofDays(5)), false);
        long down = message(pub, "ASSISTANT", "Mình không biết.", ago(Duration.ofDays(5)), false);
        message(app, "USER", "Tôi muốn gặp người thật", ago(Duration.ofDays(2)), false);
        message(app, "ASSISTANT", "Bạn muốn mình chuyển nhân viên không?", ago(Duration.ofDays(2)), true);
        learning.feedback(down, Rating.DOWN, Reason.MISSING, "ghi chú không hiện", ago(Duration.ofDays(4)));
        learning.failure(new TurnFailure(null, 8L, 1L, AssistantChannel.APP, "Mô hình hỏng giữa chừng",
                "ASSISTANT_UNAVAILABLE", 10, 0, ago(Duration.ofDays(1))));

        List<LearningSignalsResponse.Weak> weak = service.signals(14).weak();

        assertThat(weak).extracting(LearningSignalsResponse.Weak::kind).containsExactly("FAILURE", "HANDOFF", "DOWN");
        LearningSignalsResponse.Weak failure = weak.get(0);
        assertThat(failure.question()).isEqualTo("Mô hình hỏng giữa chừng");
        assertThat(failure.reply()).isNull();
        assertThat(failure.reason()).as("mã lỗi nội bộ không ra ngoài").isNull();
        assertThat(failure.channel()).isEqualTo("APP");
        assertThat(failure.at()).isEqualTo(ago(Duration.ofDays(1)));
        LearningSignalsResponse.Weak handoff = weak.get(1);
        assertThat(handoff.question()).isEqualTo("Tôi muốn gặp người thật");
        assertThat(handoff.reply()).isEqualTo("Bạn muốn mình chuyển nhân viên không?");
        assertThat(handoff.reason()).isNull();
        LearningSignalsResponse.Weak downRow = weak.get(2);
        assertThat(downRow.question()).isEqualTo("Gói Pro giá bao nhiêu?");
        assertThat(downRow.reply()).isEqualTo("Mình không biết.");
        assertThat(downRow.reason()).isEqualTo("MISSING");
        assertThat(downRow.channel()).isEqualTo("PUBLIC");
    }

    @Test
    void aMessageThatIsBothRatedDownAndAHandoffIsListedOnceAsDown() {
        long app = conversation(AssistantChannel.APP);
        message(app, "USER", "Hủy chuyến giúp tôi", ago(Duration.ofDays(2)), false);
        long both = message(app, "ASSISTANT", "Mình chuyển nhân viên nhé?", ago(Duration.ofDays(2)), true);
        learning.feedback(both, Rating.DOWN, Reason.UNCLEAR, null, ago(Duration.ofDays(1)));

        List<LearningSignalsResponse.Weak> weak = service.signals(14).weak();

        assertThat(weak).hasSize(1);
        assertThat(weak.getFirst().kind()).isEqualTo("DOWN");
        assertThat(service.signals(14).handoffs()).as("vẫn đếm là một lần mời chuyển nhân viên").isEqualTo(1);

        // Đổi ý thành UP thì không còn là câu yếu kiểu DOWN, chỉ còn là lời mời chuyển nhân viên
        learning.feedback(both, Rating.UP, null, null, ago(Duration.ofHours(1)));
        assertThat(service.signals(14).weak()).extracting(LearningSignalsResponse.Weak::kind).containsExactly("HANDOFF");
    }

    @Test
    void emailsAndPhoneNumbersAreMaskedAndEveryTextIsCutAtFiveHundredCharacters() {
        long app = conversation(AssistantChannel.APP);
        message(app, "USER", "Liên hệ an.nguyen@longbinh.vn hoặc 0912 345 678 giúp tôi " + "x".repeat(600),
                ago(Duration.ofDays(2)), false);
        long down = message(app, "ASSISTANT", "Em gửi cho +84912345678 và b@c.vn rồi ạ. " + "y".repeat(600),
                ago(Duration.ofDays(2)), false);
        learning.feedback(down, Rating.DOWN, Reason.WRONG, null, ago(Duration.ofDays(1)));
        learning.failure(new TurnFailure(null, 8L, 1L, AssistantChannel.APP, "Số của tôi là 0987654321", "UNEXPECTED", 1, 0,
                ago(Duration.ofHours(2))));

        List<LearningSignalsResponse.Weak> weak = service.signals(14).weak();

        assertThat(weak.get(0).question()).isEqualTo("Số của tôi là <sdt>");
        LearningSignalsResponse.Weak downRow = weak.get(1);
        assertThat(downRow.question()).startsWith("Liên hệ <email> hoặc <sdt> giúp tôi ").hasSize(500);
        assertThat(downRow.reply()).startsWith("Em gửi cho <sdt> và <email> rồi ạ. ").hasSize(500);
    }

    @Test
    void atMostFiftyWeakQuestionsNewestFirst() {
        for (int i = 0; i < 60; i++) {
            learning.failure(new TurnFailure(null, null, null, AssistantChannel.PUBLIC, "Lượt hỏng " + i, "UNEXPECTED", 1,
                    0, ago(Duration.ofHours(60 - i))));
        }

        List<LearningSignalsResponse.Weak> weak = service.signals(14).weak();

        assertThat(weak).hasSize(50);
        assertThat(weak.getFirst().question()).isEqualTo("Lượt hỏng 59");
        assertThat(weak.getLast().question()).isEqualTo("Lượt hỏng 10");
    }

    @Test
    void daysOutsideOneToNinetyAreInvalid() {
        for (int days : new int[] {0, -1, 91, 1000}) {
            assertCode(() -> service.signals(days), ErrorCode.INVALID_INPUT);
        }
        assertThat(service.signals(1).days()).isEqualTo(1);
        assertThat(service.signals(90).days()).isEqualTo(90);
    }

    @Test
    void theSignalsResponseCarriesNoIdentityField() {
        List<String> names = new ArrayList<>();
        names.addAll(Arrays.stream(LearningSignalsResponse.class.getRecordComponents()).map(RecordComponent::getName).toList());
        names.addAll(Arrays.stream(LearningSignalsResponse.Weak.class.getRecordComponents()).map(RecordComponent::getName)
                .toList());

        assertThat(names).containsExactlyInAnyOrder("days", "turns", "up", "down", "failures", "handoffs", "cardsConfirmed",
                "cardsDismissed", "weak", "question", "reply", "kind", "reason", "at", "channel");
    }
}
