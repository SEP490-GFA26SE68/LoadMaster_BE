package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link KnowledgeStore} bằng JDBC trên {@code assistant_knowledge} (V63), không có entity vì lý do như
 * {@link JdbcLearningStore}. Mọi thao tác chạy trong {@link TransactionTemplate} (dùng lại kết nối của EntityManager mà
 * request đang giữ) có hạn giờ; khác {@link JdbcLearningStore}, lỗi không bị nuốt: người duyệt cần biết lần ghi không thành.
 *
 * <p>Cột thời gian là giờ VN, không phần lẻ giây (V71): giờ ghi vào bảng luôn cắt về giây, và {@code updated_at} luôn tăng
 * thật sự sau mỗi lần ghi nên dùng được làm phiên bản của hàng: chuỗi trả cho người dùng đọc lại đúng từng chữ số, hai lần ghi
 * liền nhau trong cùng một giây vẫn cho hai phiên bản khác nhau.
 */
@Component
public class JdbcKnowledgeStore implements KnowledgeStore {

    /** Hạn của một lần đọc / ghi của người duyệt (giây), tính như {@link JdbcLearningStore#WRITE_TIMEOUT_SECONDS}. */
    static final int TIMEOUT_SECONDS = 3;
    /** Hạn của lần đọc nằm trên đường trả lời một lượt hỏi (giây): chậm hơn thế thì bỏ, lượt hỏi dùng khối cũ. */
    static final int PROMPT_READ_TIMEOUT_SECONDS = 2;

    private static final String COLUMNS = "id, status, audience, title, body, eval_question, eval_expect, source_count,"
            + " created_by, created_at, decided_by, decided_at, updated_at";
    private static final RowMapper<Entry> ENTRY = (rs, row) -> new Entry(rs.getLong("id"),
            KnowledgeStatus.valueOf(rs.getString("status")), AssistantChannel.valueOf(rs.getString("audience")),
            rs.getString("title"), rs.getString("body"), rs.getString("eval_question"), rs.getString("eval_expect"),
            rs.getInt("source_count"), rs.getObject("created_by", Long.class), instant(rs.getObject("created_at", LocalDateTime.class)),
            rs.getObject("decided_by", Long.class), instant(rs.getObject("decided_at", LocalDateTime.class)),
            instant(rs.getObject("updated_at", LocalDateTime.class)));

    private final JdbcTemplate jdbc;
    private final LearningStore learning;
    private final TransactionTemplate writes;
    private final TransactionTemplate reads;
    /** Riêng cho khối kiến thức trong prompt: hạn ngắn hơn, không dùng chung với màn của người duyệt. */
    private final TransactionTemplate promptReads;

    @Autowired
    public JdbcKnowledgeStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, LearningStore learning) {
        this.jdbc = jdbc;
        this.learning = learning;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setTimeout(TIMEOUT_SECONDS);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.reads.setTimeout(TIMEOUT_SECONDS);
        this.promptReads = new TransactionTemplate(transactionManager);
        this.promptReads.setReadOnly(true);
        this.promptReads.setTimeout(PROMPT_READ_TIMEOUT_SECONDS);
    }

    @Override
    public boolean available() {
        return learning.available();
    }

    @Override
    public List<Entry> list(KnowledgeStatus status, int limit) {
        return reads.execute(tx -> status == null
                ? jdbc.query("select " + COLUMNS + " from assistant_knowledge order by updated_at desc, id desc limit ?",
                ENTRY, limit)
                : jdbc.query("select " + COLUMNS + " from assistant_knowledge where status = ?"
                        + " order by updated_at desc, id desc limit ?", ENTRY, status.name(), limit));
    }

    @Override
    public List<Entry> approved() {
        return promptReads.execute(tx -> jdbc.query("select " + COLUMNS
                + " from assistant_knowledge where status = 'APPROVED' order by id", ENTRY));
    }

    @Override
    public Optional<Entry> find(long id) {
        return Optional.ofNullable(reads.execute(tx -> findIn(id)));
    }

    private Entry findIn(long id) {
        return jdbc.query("select " + COLUMNS + " from assistant_knowledge where id = ?", ENTRY, id).stream().findFirst()
                .orElse(null);
    }

    @Override
    public List<Title> titlesInUse() {
        return reads.execute(tx -> jdbc.query("select audience, title from assistant_knowledge where status <> 'RETIRED'",
                (rs, row) -> new Title(AssistantChannel.valueOf(rs.getString("audience")), rs.getString("title"))));
    }

    @Override
    public Entry create(AssistantChannel audience, String title, String body, String evalQuestion, String evalExpect,
                        int sourceCount, Long createdBy, Instant now) {
        return Objects.requireNonNull(writes.execute(tx -> {
            KeyHolder key = new GeneratedKeyHolder();
            LocalDateTime when = local(seconds(now));
            jdbc.update(connection -> {
                PreparedStatement insert = connection.prepareStatement("insert into assistant_knowledge (status, audience,"
                        + " title, body, eval_question, eval_expect, source_count, created_by, created_at, updated_at)"
                        + " values ('DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"id"});
                insert.setString(1, audience.name());
                insert.setString(2, title);
                insert.setString(3, body);
                insert.setString(4, evalQuestion);
                insert.setString(5, evalExpect);
                insert.setInt(6, sourceCount);
                if (createdBy == null) {
                    insert.setNull(7, Types.BIGINT);
                } else {
                    insert.setLong(7, createdBy);
                }
                insert.setObject(8, when);
                insert.setObject(9, when);
                return insert;
            }, key);
            return findIn(Objects.requireNonNull(key.getKey()).longValue());
        }));
    }

    @Override
    public Decision edit(long id, Instant version, AssistantChannel audience, String title, String body,
                         String evalQuestion, String evalExpect, Instant now) {
        return Objects.requireNonNull(writes.execute(tx -> {
            Entry current = findIn(id);
            if (current == null) {
                return new Decision(Result.NOT_FOUND, null);
            }
            if (!Objects.equals(current.updatedAt(), version)) {
                return new Decision(Result.WRONG_STATE, null);
            }
            // Điều kiện phiên bản ở chính câu UPDATE: một lần ghi chen vào sau lần đọc ở trên thì không có hàng nào đổi
            int updated = jdbc.update("update assistant_knowledge set status = 'DRAFT', audience = ?, title = ?, body = ?,"
                            + " eval_question = ?, eval_expect = ?, decided_by = null, decided_at = null, updated_at = ?"
                            + " where id = ? and updated_at = ?", audience.name(), title, body, evalQuestion, evalExpect,
                    local(nextVersion(current.updatedAt(), now)), id, local(current.updatedAt()));
            return updated == 0 ? lost(id) : new Decision(Result.DONE, findIn(id));
        }));
    }

    @Override
    public Decision approve(long id, Instant version, long decidedBy, Limits limits, Instant now) {
        return Objects.requireNonNull(writes.execute(tx -> {
            Entry current = findIn(id);
            if (current == null) {
                return new Decision(Result.NOT_FOUND, null);
            }
            if (current.status() != KnowledgeStatus.DRAFT || !Objects.equals(current.updatedAt(), version)) {
                return new Decision(Result.WRONG_STATE, null);
            }
            // Chữ và audience dùng ở đây là của đúng hàng vừa đọc, và câu UPDATE bên dưới đòi hàng đó chưa đổi
            if (KnowledgeText.isPlaceholder(current.body())) {
                return new Decision(Result.PLACEHOLDER, null);
            }
            if (exceedsLimits(current, limits)) {
                return new Decision(Result.FULL, null);
            }
            int updated = jdbc.update("update assistant_knowledge set status = 'APPROVED', decided_by = ?, decided_at = ?,"
                            + " updated_at = ? where id = ? and status = 'DRAFT' and updated_at = ? and audience = ?",
                    decidedBy, local(seconds(now)), local(nextVersion(current.updatedAt(), now)), id, local(current.updatedAt()),
                    current.audience().name());
            return updated == 0 ? lost(id) : new Decision(Result.DONE, findIn(id));
        }));
    }

    @Override
    public Decision decide(long id, KnowledgeStatus from, KnowledgeStatus to, long decidedBy, Instant now) {
        return Objects.requireNonNull(writes.execute(tx -> {
            Entry current = findIn(id);
            if (current == null) {
                return new Decision(Result.NOT_FOUND, null);
            }
            if (current.status() != from) {
                return new Decision(Result.WRONG_STATE, null);
            }
            // Điều kiện trạng thái và phiên bản ở cả câu UPDATE: hai người cùng bấm trên cùng một mục thì chỉ một người thắng
            int updated = jdbc.update("update assistant_knowledge set status = ?, decided_by = ?, decided_at = ?,"
                            + " updated_at = ? where id = ? and status = ? and updated_at = ?", to.name(), decidedBy,
                    local(seconds(now)), local(nextVersion(current.updatedAt(), now)), id, from.name(), local(current.updatedAt()));
            return updated == 0 ? lost(id) : new Decision(Result.DONE, findIn(id));
        }));
    }

    /**
     * Duyệt {@code candidate} thêm vào thì audience của nó có vượt giới hạn không: đã đủ {@code maxEntries} mục đã duyệt, hoặc
     * tổng các dòng đã dựng cộng dòng của nó quá {@code maxChars}. Dòng được dựng bằng chính hàm của khối prompt.
     */
    private boolean exceedsLimits(Entry candidate, Limits limits) {
        List<String> lines = jdbc.query("select title, body from assistant_knowledge where status = 'APPROVED'"
                        + " and audience = ?", (rs, row) -> ApprovedKnowledge.line(rs.getString(1), rs.getString(2)),
                candidate.audience().name());
        long chars = lines.stream().mapToLong(String::length).sum()
                + ApprovedKnowledge.line(candidate.title(), candidate.body()).length();
        return lines.size() >= limits.maxEntries() || chars > limits.maxChars();
    }

    /** {@code UPDATE} không đổi hàng nào: hàng đã mất (404) hoặc đã bị người khác đổi (409). */
    private Decision lost(long id) {
        return new Decision(findIn(id) == null ? Result.NOT_FOUND : Result.WRONG_STATE, null);
    }

    /** Phiên bản mới: giờ hiện tại (giây), nhưng luôn lớn hơn hẳn phiên bản cũ dù đồng hồ đứng yên hay lùi. */
    private static Instant nextVersion(Instant current, Instant now) {
        Instant candidate = seconds(now);
        return candidate.isAfter(current) ? candidate : current.plus(1, ChronoUnit.SECONDS);
    }

    /** Cột chỉ giữ tới giây (V71): cắt trước khi ghi để đọc lại ra đúng giá trị đã ghi. */
    private static Instant seconds(Instant at) {
        return at.truncatedTo(ChronoUnit.SECONDS);
    }

    private static LocalDateTime local(Instant at) {
        return VietnamTime.local(at);
    }

    private static Instant instant(LocalDateTime at) {
        return VietnamTime.instant(at);
    }
}
