package fu.se184491.loadmaster_be.helpers;

import fu.se184491.loadmaster_be.service.assistant.learning.CauseChain;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Các bảng của một tính năng đã có chưa. DB dùng chung chạy migration bằng tay (Flyway tắt, {@code ddl-auto: validate}), nên
 * bản mới có thể lên trước migration: tính năng đứng trên bảng mới đọc ghi bằng JDBC (không entity) và hỏi lớp này trước —
 * thiếu bảng chỉ làm tính năng đó tự ẩn, app vẫn khởi động. Cùng cách làm với {@code JdbcLearningStore}.
 *
 * <p>Thấy đủ bảng thì nhớ mãi. Thiếu bảng thì kiểm lại sau {@link #RECHECK}; DB không với tới thì chưa biết bảng có hay
 * không nên kiểm lại sau {@link #RECHECK_UNREACHABLE}. Lần kiểm chạy {@code REQUIRES_NEW} để câu lệnh hỏng không làm hỏng
 * giao dịch của nơi gọi; lúc đang có một luồng kiểm thì luồng khác trả ngay {@code false}, không xếp hàng giữ kết nối.
 */
@Slf4j
public final class TablePresence {

    static final Duration RECHECK = Duration.ofMinutes(10);
    static final Duration RECHECK_UNREACHABLE = Duration.ofSeconds(30);
    private static final int PROBE_TIMEOUT_SECONDS = 3;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final String feature;
    private final List<String> tables;
    private final TransactionTemplate probes;
    private final AtomicBoolean probing = new AtomicBoolean();
    private volatile boolean present;
    private volatile Instant nextCheckAt = Instant.MIN;

    /** {@code tables} là tên bảng viết sẵn trong code, không bao giờ là dữ liệu từ ngoài (ghép thẳng vào câu kiểm). */
    public TablePresence(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, Clock clock, String feature,
                         List<String> tables) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.feature = feature;
        this.tables = List.copyOf(tables);
        this.probes = new TransactionTemplate(transactionManager);
        this.probes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.probes.setTimeout(PROBE_TIMEOUT_SECONDS);
    }

    public boolean available() {
        if (present) {
            return true;
        }
        if (clock.instant().isBefore(nextCheckAt) || !probing.compareAndSet(false, true)) {
            return present;
        }
        try {
            return present || (!clock.instant().isBefore(nextCheckAt) && recheck());
        } finally {
            probing.set(false);
        }
    }

    private boolean recheck() {
        try {
            probes.executeWithoutResult(status ->
                    tables.forEach(table -> jdbc.queryForList("select 1 from " + table + " where 1 = 0")));
            present = true;
            log.info("Đã có đủ bảng của tính năng {}: bật", feature);
            return true;
        } catch (RuntimeException failure) {
            boolean missing = CauseChain.contains(failure, BadSqlGrammarException.class);
            nextCheckAt = clock.instant().plus(missing ? RECHECK : RECHECK_UNREACHABLE);
            log.warn("Tính năng {} tạm ẩn: {} ({})", feature,
                    missing ? "chưa chạy migration của nó" : "chưa kiểm được bảng", CauseChain.classNames(failure));
            return false;
        }
    }
}
