package fu.se184491.loadmaster_be.helpers;

import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/** Tính năng đứng trên bảng chạy migration bằng tay: thiếu bảng thì tự tắt, có bảng thì nhớ mãi. */
class TablePresenceTest {

    private static final Instant T0 = Instant.parse("2026-12-01T03:00:00Z");

    private JdbcTemplate jdbc;
    private PlatformTransactionManager transactions;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        DataSource database = new DriverManagerDataSource("jdbc:h2:mem:table-presence-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(database);
        transactions = new DataSourceTransactionManager(database);
        clock = new MutableClock(T0);
    }

    private TablePresence presence(String... tables) {
        return new TablePresence(jdbc, transactions, clock, "thử", List.of(tables));
    }

    @Test
    void availableWhenEveryTableExists() {
        jdbc.execute("create table one (id int)");
        jdbc.execute("create table two (id int)");
        assertThat(presence("one", "two").available()).isTrue();
    }

    @Test
    void oneMissingTableMeansUnavailable() {
        jdbc.execute("create table one (id int)");
        assertThat(presence("one", "two").available()).isFalse();
    }

    @Test
    void missingTableIsCheckedAgainOnlyAfterTenMinutes() {
        TablePresence presence = presence("one");
        assertThat(presence.available()).isFalse();
        jdbc.execute("create table one (id int)");

        clock.set(T0.plus(Duration.ofMinutes(9)));
        assertThat(presence.available()).isFalse();
        clock.set(T0.plus(Duration.ofMinutes(10)));
        assertThat(presence.available()).isTrue();
    }

    @Test
    void onceSeenTheTablesAreNeverProbedAgain() {
        jdbc.execute("create table one (id int)");
        TablePresence presence = presence("one");
        assertThat(presence.available()).isTrue();
        jdbc.execute("drop table one");
        clock.set(T0.plus(Duration.ofDays(1)));
        assertThat(presence.available()).isTrue();
    }

    @Test
    void unreachableDatabaseIsRetriedSoonerThanAMissingTable() {
        PlatformTransactionManager down = Mockito.mock(PlatformTransactionManager.class);
        Mockito.when(down.getTransaction(any())).thenThrow(new CannotCreateTransactionException("hết kết nối"));
        TablePresence presence = new TablePresence(jdbc, down, clock, "thử", List.of("one"));
        assertThat(presence.available()).isFalse();
        assertThat(presence.available()).isFalse();
        Mockito.verify(down, Mockito.times(1)).getTransaction(any());

        clock.set(T0.plus(Duration.ofSeconds(30)));
        assertThat(presence.available()).isFalse();
        Mockito.verify(down, Mockito.times(2)).getTransaction(any());
    }
}
