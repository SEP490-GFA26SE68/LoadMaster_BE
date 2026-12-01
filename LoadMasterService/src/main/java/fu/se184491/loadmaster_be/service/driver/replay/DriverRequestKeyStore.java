package fu.se184491.loadmaster_be.service.driver.replay;

import fu.se184491.loadmaster_be.helpers.TablePresence;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Khoá và câu trả lời của các lệnh tài xế gửi lại (bảng V65), chỉ bằng JDBC: chưa chạy migration thì {@link #available()} là
 * {@code false} và lệnh chạy như cũ.
 *
 * <p>Ai chèn được dòng thì được chạy lệnh ({@link Claim.Mine}). Dòng chưa có câu trả lời quá {@link #ABANDONED_AFTER} là của một
 * máy đã chết giữa chừng: lần gửi sau nhận lại bằng cách đổi {@code created_at}, nên lượt cũ sống lại cũng không ghi đè được.
 */
@Component
public class DriverRequestKeyStore {

    /** Kết quả xin một khoá. */
    public sealed interface Claim {

        /** Khoá thuộc về lượt này: chạy lệnh rồi {@link #complete} hoặc {@link #release}. */
        record Mine(Instant claimedAt) implements Claim {
        }

        /** Lệnh đã xong: trả đúng câu trả lời đã lưu. */
        record Done(int status, String body) implements Claim {
        }

        /** Lượt khác đang chạy đúng lệnh này. */
        record Busy() implements Claim {
        }

        /** Khoá đã dùng cho một lệnh khác. */
        record Reused() implements Claim {
        }
    }

    static final Duration ABANDONED_AFTER = Duration.ofSeconds(60);
    static final Duration KEEP = Duration.ofDays(7);
    static final int MAX_BODY_CHARS = 64 * 1024;

    private record Row(String path, Instant createdAt, Integer status, String body) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final TablePresence presence;

    @Autowired
    public DriverRequestKeyStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this(jdbc, transactionManager, Clock.systemUTC());
    }

    DriverRequestKeyStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.presence = new TablePresence(jdbc, transactionManager, clock, "gửi lại lệnh của tài xế",
                List.of("driver_request_keys"));
    }

    public boolean available() {
        return presence.available();
    }

    public Claim claim(String subject, String key, String path) {
        Instant now = now();
        try {
            jdbc.update("insert into driver_request_keys (subject, request_key, path, created_at) values (?, ?, ?, ?)",
                    subject, key, path, Timestamp.from(now));
            return new Claim.Mine(now);
        } catch (DuplicateKeyException taken) {
            return existing(subject, key, path, now);
        }
    }

    private Claim existing(String subject, String key, String path, Instant now) {
        List<Row> rows = jdbc.query("""
                        select path, created_at, response_status, response_body
                        from driver_request_keys where subject = ? and request_key = ?
                        """,
                (rs, i) -> new Row(rs.getString("path"), rs.getTimestamp("created_at").toInstant(),
                        (Integer) rs.getObject("response_status"), rs.getString("response_body")), subject, key);
        if (rows.isEmpty()) {
            return new Claim.Busy(); // vừa được trả lại hoặc dọn: lần gửi sau xin lại
        }
        Row row = rows.getFirst();
        if (!row.path().equals(path)) {
            return new Claim.Reused();
        }
        if (row.status() != null) {
            return new Claim.Done(row.status(), row.body());
        }
        if (row.createdAt().isAfter(now.minus(ABANDONED_AFTER))) {
            return new Claim.Busy();
        }
        int taken = jdbc.update("""
                        update driver_request_keys set created_at = ?
                        where subject = ? and request_key = ? and created_at = ? and response_status is null
                        """, Timestamp.from(now), subject, key, Timestamp.from(row.createdAt()));
        return taken == 1 ? new Claim.Mine(now) : new Claim.Busy();
    }

    /** Lưu câu trả lời; dài quá thì trả lại khoá (lệnh đọc lại được, không phải câu trả lời nào cũng đáng giữ). */
    public void complete(String subject, String key, Claim.Mine claim, int status, String body) {
        if (body.length() > MAX_BODY_CHARS) {
            release(subject, key, claim);
            return;
        }
        jdbc.update("""
                        update driver_request_keys set response_status = ?, response_body = ?
                        where subject = ? and request_key = ? and created_at = ? and response_status is null
                        """, status, body, subject, key, Timestamp.from(claim.claimedAt()));
    }

    /** Lệnh không thành: bỏ khoá để lần gửi sau chạy lại. */
    public void release(String subject, String key, Claim.Mine claim) {
        jdbc.update("""
                        delete from driver_request_keys
                        where subject = ? and request_key = ? and created_at = ? and response_status is null
                        """, subject, key, Timestamp.from(claim.claimedAt()));
    }

    /** Dọn khoá quá {@link #KEEP}; trả số dòng đã dọn. */
    public int purge() {
        if (!available()) {
            return 0;
        }
        return jdbc.update("delete from driver_request_keys where created_at < ?", Timestamp.from(now().minus(KEEP)));
    }

    /** Mili giây: cột giờ của mọi DB giữ được, nên so bằng được. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
