package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link KnowledgeStore} bằng JDBC trên {@code assistant_knowledge} (V63), không có entity vì lý do như
 * {@link JdbcLearningStore}. Mọi thao tác chạy trong {@link TransactionTemplate} (dùng lại kết nối của EntityManager mà
 * request đang giữ); khác {@link JdbcLearningStore}, lỗi không bị nuốt: người duyệt cần biết lần ghi không thành.
 */
@Component
public class JdbcKnowledgeStore implements KnowledgeStore {

    private static final String COLUMNS = "id, status, audience, title, body, eval_question, eval_expect, source_count,"
            + " created_by, created_at, decided_by, decided_at, updated_at";
    private static final RowMapper<Entry> ENTRY = (rs, row) -> new Entry(rs.getLong("id"),
            KnowledgeStatus.valueOf(rs.getString("status")), AssistantChannel.valueOf(rs.getString("audience")),
            rs.getString("title"), rs.getString("body"), rs.getString("eval_question"), rs.getString("eval_expect"),
            rs.getInt("source_count"), rs.getObject("created_by", Long.class), instant(rs.getObject("created_at", OffsetDateTime.class)),
            rs.getObject("decided_by", Long.class), instant(rs.getObject("decided_at", OffsetDateTime.class)),
            instant(rs.getObject("updated_at", OffsetDateTime.class)));

    private final JdbcTemplate jdbc;
    private final LearningStore learning;
    private final TransactionTemplate writes;
    private final TransactionTemplate reads;

    @Autowired
    public JdbcKnowledgeStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, LearningStore learning) {
        this.jdbc = jdbc;
        this.learning = learning;
        this.writes = new TransactionTemplate(transactionManager);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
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
        return reads.execute(tx -> jdbc.query("select " + COLUMNS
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
    public Entry create(AssistantChannel audience, String title, String body, String evalQuestion, String evalExpect,
                        Long createdBy, Instant now) {
        return Objects.requireNonNull(writes.execute(tx -> {
            KeyHolder key = new GeneratedKeyHolder();
            OffsetDateTime when = utc(now);
            jdbc.update(connection -> {
                PreparedStatement insert = connection.prepareStatement("insert into assistant_knowledge (status, audience,"
                        + " title, body, eval_question, eval_expect, source_count, created_by, created_at, updated_at)"
                        + " values ('DRAFT', ?, ?, ?, ?, ?, 0, ?, ?, ?)", new String[] {"id"});
                insert.setString(1, audience.name());
                insert.setString(2, title);
                insert.setString(3, body);
                insert.setString(4, evalQuestion);
                insert.setString(5, evalExpect);
                if (createdBy == null) {
                    insert.setNull(6, Types.BIGINT);
                } else {
                    insert.setLong(6, createdBy);
                }
                insert.setObject(7, when);
                insert.setObject(8, when);
                return insert;
            }, key);
            return findIn(Objects.requireNonNull(key.getKey()).longValue());
        }));
    }

    @Override
    public Optional<Entry> edit(long id, AssistantChannel audience, String title, String body, String evalQuestion,
                                String evalExpect, Instant now) {
        return Optional.ofNullable(writes.execute(tx -> {
            int updated = jdbc.update("update assistant_knowledge set status = 'DRAFT', audience = ?, title = ?, body = ?,"
                            + " eval_question = ?, eval_expect = ?, decided_by = null, decided_at = null, updated_at = ?"
                            + " where id = ?", audience.name(), title, body, evalQuestion, evalExpect, utc(now), id);
            return updated == 0 ? null : findIn(id);
        }));
    }

    @Override
    public Decision decide(long id, KnowledgeStatus from, KnowledgeStatus to, long decidedBy,
                           int maxApprovedPerAudience, Instant now) {
        return Objects.requireNonNull(writes.execute(tx -> {
            Entry current = findIn(id);
            if (current == null) {
                return new Decision(Result.NOT_FOUND, null);
            }
            if (current.status() != from) {
                return new Decision(Result.WRONG_STATE, null);
            }
            if (to == KnowledgeStatus.APPROVED && jdbc.queryForObject(
                    "select count(*) from assistant_knowledge where status = 'APPROVED' and audience = ?", Integer.class,
                    current.audience().name()) >= maxApprovedPerAudience) {
                return new Decision(Result.FULL, null);
            }
            // Điều kiện status ở cả câu UPDATE: hai người cùng bấm trên cùng một mục thì chỉ một người thắng
            int updated = jdbc.update("update assistant_knowledge set status = ?, decided_by = ?, decided_at = ?,"
                    + " updated_at = ? where id = ? and status = ?", to.name(), decidedBy, utc(now), utc(now), id, from.name());
            return updated == 0 ? new Decision(Result.WRONG_STATE, null) : new Decision(Result.DONE, findIn(id));
        }));
    }

    private static OffsetDateTime utc(Instant at) {
        return OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }
}
