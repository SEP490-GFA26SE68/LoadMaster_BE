package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.helpers.TablePresence;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Mã nhận thông báo đẩy của từng máy (bảng V66), chỉ bằng JDBC: chưa chạy migration thì {@link #available()} là {@code false}.
 * Một máy thuộc về người đăng nhập sau cùng; mỗi người giữ {@link #MAX_PER_USER} máy dùng gần nhất.
 */
@Component
public class PushTokenStore {

    static final int MAX_PER_USER = 10;

    public record Token(String value, Long userId, String locale) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final TablePresence presence;

    @Autowired
    public PushTokenStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this(jdbc, transactionManager, Clock.systemUTC());
    }

    PushTokenStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.presence = new TablePresence(jdbc, transactionManager, clock, "thông báo đẩy", List.of("push_tokens"));
    }

    public boolean available() {
        return presence.available();
    }

    public void save(Long userId, String token, String platform, String locale) {
        Timestamp now = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MILLIS));
        if (!update(userId, token, platform, locale, now)) {
            try {
                jdbc.update("insert into push_tokens (token, user_id, platform, locale, updated_at) values (?, ?, ?, ?, ?)",
                        token, userId, platform, locale, now);
            } catch (DuplicateKeyException savedMeanwhile) {
                update(userId, token, platform, locale, now);
            }
        }
        jdbc.update("""
                delete from push_tokens where user_id = ? and token not in (
                    select token from push_tokens where user_id = ? order by updated_at desc, token limit ?)
                """, userId, userId, MAX_PER_USER);
    }

    private boolean update(Long userId, String token, String platform, String locale, Timestamp now) {
        return jdbc.update("update push_tokens set user_id = ?, platform = ?, locale = ?, updated_at = ? where token = ?",
                userId, platform, locale, now, token) > 0;
    }

    /** Bỏ máy của chính người đó; mã của người khác thì không động tới. */
    public void remove(Long userId, String token) {
        jdbc.update("delete from push_tokens where token = ? and user_id = ?", token, userId);
    }

    /** Máy đã gỡ app: Expo báo mã không còn nhận được. */
    public void forget(Collection<String> tokens) {
        for (String token : tokens) {
            jdbc.update("delete from push_tokens where token = ?", token);
        }
    }

    public List<Token> tokensOf(Collection<Long> userIds) {
        if (userIds.isEmpty() || !available()) {
            return List.of();
        }
        String marks = String.join(", ", Collections.nCopies(userIds.size(), "?"));
        return jdbc.query("select token, user_id, locale from push_tokens where user_id in (" + marks + ")",
                (rs, i) -> new Token(rs.getString("token"), rs.getLong("user_id"), rs.getString("locale")),
                userIds.toArray());
    }
}
