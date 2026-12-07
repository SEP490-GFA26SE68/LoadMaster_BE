package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link LearningStore} bằng JDBC trên các bảng của V63. Không có entity: DB dùng chung chạy {@code ddl-auto: validate} và
 * Flyway tắt, nên thiếu bảng mà có entity là không khởi động được; dùng JDBC thì thiếu bảng chỉ làm tính năng học tự tắt.
 *
 * <p>Mọi thao tác chạy trong {@link TransactionTemplate} (cùng giao dịch của JPA): khi request đang giữ một EntityManager
 * mở sẵn (OSIV) thì giao dịch dùng lại đúng kết nối của nó, nên chỗ ghi không đòi thêm kết nối thứ hai từ pool trong lúc
 * kết nối thứ nhất còn bị giữ. Câu lệnh JDBC trần ngoài giao dịch thì có đòi. Riêng lần kiểm bảng chạy {@code REQUIRES_NEW}
 * để một câu lệnh hỏng (bảng không có) không làm hỏng giao dịch của nơi gọi, và có hạn {@value #PROBE_TIMEOUT_SECONDS} giây
 * như một lần ghi. Nó chạy khi request còn giữ kết nối thứ nhất nên cần thêm một kết nối nữa; hạn đó không bao trùm việc chờ
 * kết nối này (xem dưới).
 *
 * <p>Hạn của lần ghi và lần kiểm là hạn của giao dịch, kéo theo hạn của từng câu lệnh JDBC chạy trong nó: chúng chỉ tính
 * thời gian CHẠY giao dịch và câu lệnh. Chờ lấy một kết nối từ pool nằm ngoài hạn đó, do Hikari chặn bằng
 * {@code connectionTimeout} của nó; pool cạn thì lần ghi hay lần kiểm có thể chờ chừng ấy trước khi hỏng.
 *
 * <p>Ghi dùng {@code PROPAGATION_REQUIRED} với hạn {@value #WRITE_TIMEOUT_SECONDS} giây (thời gian chạy), nên chỉ được gọi
 * NGOÀI giao dịch (xem {@link LearningStore}): gọi giữa một giao dịch đang mở thì nhập vào nó, và một lần ghi lỗi sẽ đánh
 * dấu cả giao dịch ngoài là chỉ còn huỷ được.
 *
 * <p>Ghi không bao giờ ném lỗi ra ngoài (kể cả hết kết nối hay hỏng lúc commit): một dòng WARN với tên loại lỗi, không
 * kèm chữ nào của người dùng, và một dòng DEBUG chỉ có chuỗi tên lớp của lỗi và các nguyên nhân của nó
 * ({@link CauseChain#classNames}), không thông điệp và không stack: thông điệp lỗi của DB có thể mang cả hàng dữ liệu đang
 * ghi (PostgreSQL: {@code Failing row contains (…)}). Stack chỉ có ở lần kiểm bảng hỏng, vì câu kiểm không mang chữ nào của
 * người dùng. {@link #feedback} báo kết quả bằng giá trị trả về để API không trả thành công khi chưa ghi.
 */
@Slf4j
@Component
public class JdbcLearningStore implements LearningStore {

    /** Bảng thiếu thật (chưa chạy V63) thì kiểm lại không quá thường xuyên chừng này. */
    static final Duration RECHECK = Duration.ofMinutes(10);
    /** Lần kiểm hỏng vì DB không với tới / pool hết kết nối chưa nói gì về bảng, nên kiểm lại sớm hơn nhiều. */
    static final Duration RECHECK_UNREACHABLE = Duration.ofSeconds(30);
    /**
     * Hạn của một lần ghi (giây): thời gian chạy giao dịch và câu lệnh, không tính lúc chờ lấy kết nối từ pool (Hikari
     * {@code connectionTimeout} chặn việc đó).
     */
    static final int WRITE_TIMEOUT_SECONDS = 3;
    /** Hạn của một lần kiểm bảng (giây), tính như {@link #WRITE_TIMEOUT_SECONDS}: chỉ thời gian chạy, không tính lúc chờ kết nối. */
    static final int PROBE_TIMEOUT_SECONDS = 3;
    static final int QUESTION_MAX_CHARS = 1000;
    static final int NOTE_MAX_CHARS = 300;
    private static final int CODE_MAX_CHARS = 64;
    /** Bốn bảng của V63; chạy V63 là có đủ cả bốn, nên thiếu một bảng nào cũng là chưa dùng được. */
    private static final List<String> TABLES = List.of("assistant_feedback", "assistant_turn_failures",
            "assistant_cards", "assistant_knowledge");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String WEAK_DOWN_SQL = """
            select f.reason, f.updated_at as happened_at, c.channel, m.content as reply,
                   (select u.content from assistant_messages u
                     where u.conversation_id = m.conversation_id and u.role = 'USER' and u.id < m.id
                     order by u.id desc limit 1) as question
              from assistant_feedback f
              join assistant_messages m on m.id = f.message_id
              join assistant_conversations c on c.id = m.conversation_id
             where f.rating = 'DOWN' and f.updated_at >= ?
             order by f.updated_at desc, f.id desc
             limit ?""";
    private static final String WEAK_FAILURE_SQL = """
            select error_code as reason, created_at as happened_at, channel, question
              from assistant_turn_failures
             where created_at >= ?
             order by created_at desc, id desc
             limit ?""";

    /** Tin trợ lý mời chuyển nhân viên; tin đã bị chấm DOWN thì đã nằm ở {@link #WEAK_DOWN_SQL}, không liệt kê hai lần. */
    private static final String HANDOFF_SQL = """
            select m.created_at as happened_at, c.channel, m.content as reply,
                   (select u.content from assistant_messages u
                     where u.conversation_id = m.conversation_id and u.role = 'USER' and u.id < m.id
                     order by u.id desc limit 1) as question
              from assistant_messages m
              join assistant_conversations c on c.id = m.conversation_id
             where m.role = 'ASSISTANT' and m.handoff_offered = true and m.created_at >= ?
               and not exists (select 1 from assistant_feedback f where f.message_id = m.id and f.rating = 'DOWN')
             order by m.created_at desc, m.id desc
             limit ?""";

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final TransactionTemplate writes;
    private final TransactionTemplate reads;
    private final TransactionTemplate probes;
    /** Có một luồng đang kiểm bảng: luồng khác không chờ mà trả ngay câu trả lời đã biết. */
    private final AtomicBoolean probing = new AtomicBoolean();
    /** {@code true} thì nhớ mãi. */
    private volatile boolean present;
    private volatile Instant nextCheckAt = Instant.MIN;
    /** Đã ghi WARN về từng loại hỏng chưa; chỉ luồng đang kiểm ({@link #probing}) mới đổi. */
    private volatile boolean warnedMissing;
    private volatile boolean warnedUnreachable;

    @Autowired
    public JdbcLearningStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this(jdbc, transactionManager, Clock.systemUTC());
    }

    JdbcLearningStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setTimeout(WRITE_TIMEOUT_SECONDS);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.probes = new TransactionTemplate(transactionManager);
        this.probes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.probes.setTimeout(PROBE_TIMEOUT_SECONDS);
    }

    // ---- Có bảng chưa ----

    @Override
    public boolean available() {
        if (present) {
            return true;
        }
        if (clock.instant().isBefore(nextCheckAt)) {
            return false;
        }
        // Một luồng kiểm, các luồng khác không xếp hàng chờ (mỗi luồng request đang giữ một kết nối, xếp hàng ở đây là
        // giữ kết nối mà chờ): gặp lúc đang kiểm thì trả câu trả lời đã biết gần nhất, tức false vì chưa có bảng
        if (!probing.compareAndSet(false, true)) {
            return false;
        }
        try {
            // Luồng kiểm trước có thể vừa xong ngay trước khi luồng này giành được quyền kiểm
            if (present) {
                return true;
            }
            if (clock.instant().isBefore(nextCheckAt)) {
                return false;
            }
            return recheck();
        } finally {
            probing.set(false);
        }
    }

    /** Chạy một lần kiểm và nhớ kết quả; chỉ gọi khi đang giữ {@link #probing}. */
    private boolean recheck() {
        RuntimeException failure = probe();
        if (failure == null) {
            present = true;
            if (warnedMissing || warnedUnreachable) {
                log.info("Các bảng học của trợ lý (V63) đã có: bật tính năng học");
            }
            return true;
        }
        // Bảng thiếu thật thì chờ lâu; còn DB không với tới hay hết giờ chờ kết nối thì chưa biết bảng có hay không, và
        // nhớ nhầm là thiếu sẽ tắt tính năng học 10 phút chỉ vì một lúc DB nghẽn
        boolean missing = CauseChain.contains(failure, BadSqlGrammarException.class);
        nextCheckAt = clock.instant().plus(missing ? RECHECK : RECHECK_UNREACHABLE);
        if (missing && !warnedMissing) {
            warnedMissing = true;
            log.warn("Chưa dùng được các bảng học của trợ lý (chưa chạy V63): tính năng học tạm tắt, kiểm lại sau {} phút."
                    + " Lỗi: {}", RECHECK.toMinutes(), failure.getClass().getSimpleName());
        } else if (!missing && !warnedUnreachable) {
            warnedUnreachable = true;
            log.warn("Chưa kiểm được các bảng học của trợ lý (DB không với tới hoặc hết kết nối): tính năng học tạm tắt,"
                    + " kiểm lại sau {} giây. Lỗi: {}", RECHECK_UNREACHABLE.toSeconds(), failure.getClass().getSimpleName());
        }
        // Mỗi lần kiểm hỏng, không chỉ lần đầu như WARN: người dò lỗi cần stack của lần đang xét
        log.debug("Chi tiết lần kiểm các bảng học của trợ lý không thành", failure);
        return false;
    }

    /** {@code null} khi đủ bảng; không thì lỗi của lần kiểm. */
    private RuntimeException probe() {
        try {
            probes.executeWithoutResult(status -> TABLES.forEach(
                    table -> jdbc.queryForList("select 1 from " + table + " where 1 = 0")));
            return null;
        } catch (RuntimeException e) {
            return e;
        }
    }

    // ---- Ghi ----

    @Override
    public void failure(TurnFailure failure) {
        attempt(() -> jdbc.update("insert into assistant_turn_failures (conversation_id, user_id, company_id, channel,"
                        + " question, error_code, duration_ms, tokens, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                failure.conversationId(), failure.userId(), failure.companyId(), failure.channel().name(),
                cut(failure.question(), QUESTION_MAX_CHARS), cut(failure.errorCode(), CODE_MAX_CHARS),
                clampToInt(failure.durationMs()), clampToInt(failure.tokens()), local(failure.at())));
    }

    @Override
    public void card(String cardId, long messageId, String type, String tripCode, int itemCount, Instant at) {
        attempt(() -> jdbc.update("insert into assistant_cards (card_id, message_id, type, trip_code, item_count, status,"
                        + " created_at) values (?, ?, ?, ?, ?, 'OPEN', ?)",
                cardId, messageId, cut(type, 40), cut(tripCode, 60), itemCount, local(at)));
    }

    @Override
    public void cardDecided(String cardId, String status, int okCount, List<String> failCodes, Instant at) {
        attempt(() -> jdbc.update("update assistant_cards set status = ?, ok_count = ?, fail_codes = ?, decided_at = ?"
                        + " where card_id = ? and status = 'OPEN'",
                status, okCount, failCodes == null || failCodes.isEmpty() ? null : JSON.writeValueAsString(failCodes),
                local(at), cardId));
    }

    @Override
    public boolean feedback(long messageId, Rating rating, Reason reason, String note, Instant at) {
        if (!available()) {
            return false;
        }
        try {
            String keptReason = rating == Rating.DOWN && reason != null ? reason.name() : null;
            String keptNote = note == null || note.isBlank() ? null : cut(note.strip(), NOTE_MAX_CHARS);
            LocalDateTime when = local(at);
            try {
                writes.executeWithoutResult(status -> upsertFeedback(messageId, rating.name(), keptReason, keptNote, when));
            } catch (DuplicateKeyException firstRatingRaced) {
                // Một yêu cầu khác vừa chèn dòng đầu tiên của tin này: giao dịch vừa rồi đã huỷ, giờ dòng đã có nên là cập nhật
                writes.executeWithoutResult(status -> upsertFeedback(messageId, rating.name(), keptReason, keptNote, when));
            }
            return true;
        } catch (RuntimeException e) {
            writeFailed(e);
            return false;
        }
    }

    /** Cập nhật dòng của tin, chưa có thì chèn (SQL thuần, chạy được cả trên PostgreSQL lẫn H2). */
    private void upsertFeedback(long messageId, String rating, String reason, String note, LocalDateTime when) {
        int updated = jdbc.update("update assistant_feedback set rating = ?, reason = ?, note = ?, updated_at = ?"
                + " where message_id = ?", rating, reason, note, when, messageId);
        if (updated == 0) {
            jdbc.update("insert into assistant_feedback (message_id, rating, reason, note, created_at, updated_at)"
                    + " values (?, ?, ?, ?, ?, ?)", messageId, rating, reason, note, when, when);
        }
    }

    /** Ghi cố gắng: chưa có bảng thì thôi; lỗi gì cũng chỉ thành một dòng WARN. */
    private void attempt(Runnable write) {
        if (!available()) {
            return;
        }
        try {
            writes.executeWithoutResult(status -> write.run());
        } catch (RuntimeException e) {
            writeFailed(e);
        }
    }

    private static void writeFailed(RuntimeException e) {
        log.warn("Không ghi được tín hiệu học của trợ lý, lượt hỏi vẫn chạy: {}", e.getClass().getSimpleName());
        // Không đưa chính lỗi vào log, kể cả ở DEBUG: thông điệp (và stack mang theo nó) có thể chứa chữ của người dùng,
        // PostgreSQL ghi cả hàng đang ghi vào đó ("Failing row contains (...)"). Chuỗi tên lớp đủ để dò loại lỗi.
        log.debug("Chuỗi lỗi ghi tín hiệu học của trợ lý: {}", CauseChain.classNames(e));
    }

    // ---- Đọc ----

    @Override
    public Signals signals(Instant since) {
        if (!available()) {
            return Signals.NONE;
        }
        LocalDateTime from = local(since);
        return reads.execute(status -> jdbc.queryForObject("""
                select (select count(*) from assistant_feedback where rating = 'UP' and updated_at >= ?),
                       (select count(*) from assistant_feedback where rating = 'DOWN' and updated_at >= ?),
                       (select count(*) from assistant_turn_failures where created_at >= ?),
                       (select count(*) from assistant_cards
                         where status in ('DONE', 'PARTIAL', 'FAILED') and decided_at >= ?),
                       (select count(*) from assistant_cards where status = 'DISMISSED' and decided_at >= ?)""",
                (rs, row) -> new Signals(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5)),
                from, from, from, from, from));
    }

    @Override
    public List<WeakQuestion> weakQuestions(Instant since, int limit) {
        if (limit <= 0 || !available()) {
            return List.of();
        }
        LocalDateTime from = local(since);
        List<WeakQuestion> found = reads.execute(status -> {
            List<WeakQuestion> all = new ArrayList<>(jdbc.query(WEAK_DOWN_SQL, weak(WeakKind.DOWN), from, limit));
            all.addAll(jdbc.query(WEAK_FAILURE_SQL, weak(WeakKind.FAILURE), from, limit));
            return all;
        });
        return found.stream().sorted(Comparator.comparing(WeakQuestion::at).reversed()).limit(limit).toList();
    }

    @Override
    public Activity activity(Instant since) {
        if (!available()) {
            return Activity.NONE;
        }
        LocalDateTime from = local(since);
        return reads.execute(status -> jdbc.queryForObject("""
                select (select count(*) from assistant_messages where role = 'ASSISTANT' and created_at >= ?),
                       (select count(*) from assistant_turn_failures where created_at >= ?),
                       (select count(*) from assistant_messages
                         where role = 'ASSISTANT' and handoff_offered = true and created_at >= ?)""",
                (rs, row) -> new Activity(rs.getInt(1) + rs.getInt(2), rs.getInt(3)), from, from, from));
    }

    @Override
    public List<WeakQuestion> handoffQuestions(Instant since, int limit) {
        if (limit <= 0 || !available()) {
            return List.of();
        }
        LocalDateTime from = local(since);
        return reads.execute(status -> jdbc.query(HANDOFF_SQL, (rs, row) -> new WeakQuestion(WeakKind.HANDOFF,
                rs.getString("question"), rs.getString("reply"), null,
                VietnamTime.instant(rs.getObject("happened_at", LocalDateTime.class)),
                AssistantChannel.valueOf(rs.getString("channel"))), from, limit));
    }

    private static RowMapper<WeakQuestion> weak(WeakKind kind) {
        return (rs, row) -> new WeakQuestion(kind, rs.getString("question"),
                kind == WeakKind.DOWN ? rs.getString("reply") : null, rs.getString("reason"),
                VietnamTime.instant(rs.getObject("happened_at", LocalDateTime.class)), AssistantChannel.valueOf(rs.getString("channel")));
    }

    // ---- Tiện ích ----

    /** Cột thời gian là giờ VN, không múi giờ (V71). */
    private static LocalDateTime local(Instant at) {
        return VietnamTime.local(at);
    }

    /** Cắt theo ký tự (code point), không theo đơn vị UTF-16: ký tự ngoài mặt phẳng cơ bản không bị chẻ đôi. */
    static String cut(String text, int maxChars) {
        if (text == null || text.codePointCount(0, text.length()) <= maxChars) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxChars));
    }

    private static int clampToInt(long value) {
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, value));
    }
}
