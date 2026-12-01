package fu.se184491.loadmaster_be.service.driver.replay;

import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore.Claim;
import fu.se184491.loadmaster_be.support.H2Migrations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Khoá của từng lệnh ghi của tài xế, trên đúng file V65. */
class DriverRequestKeyStoreTest {

    private static final String DRIVER = "kc-user-1";
    private static final String KEY = "0b7c9d3e-5a51-4e4b-8f0d-1c2b3a4d5e6f";
    private static final String PATH = "POST /api/driver/stops/30/complete";

    private JdbcTemplate jdbc;
    private MutableClock clock;
    private DriverRequestKeyStore store;

    @BeforeEach
    void setUp() {
        DataSource database = H2Migrations.database("request-keys");
        H2Migrations.run(database, "V65__driver_request_keys.sql");
        jdbc = new JdbcTemplate(database);
        clock = new MutableClock(Instant.parse("2026-12-01T03:00:00Z"));
        store = new DriverRequestKeyStore(jdbc, new DataSourceTransactionManager(database), clock);
    }

    private Claim.Mine claim() {
        return (Claim.Mine) store.claim(DRIVER, KEY, PATH);
    }

    @Test
    void firstRequestOwnsTheKeyAndARepeatWaits() {
        assertThat(store.claim(DRIVER, KEY, PATH)).isInstanceOf(Claim.Mine.class);
        assertThat(store.claim(DRIVER, KEY, PATH)).isInstanceOf(Claim.Busy.class);
    }

    @Test
    void aFinishedRequestIsAnsweredFromTheRecord() {
        store.complete(DRIVER, KEY, claim(), 200, "{\"message\":\"Đã hoàn tất\"}");

        assertThat(store.claim(DRIVER, KEY, PATH)).isEqualTo(new Claim.Done(200, "{\"message\":\"Đã hoàn tất\"}"));
    }

    @Test
    void aFailedRequestCanBeTriedAgain() {
        store.release(DRIVER, KEY, claim());

        assertThat(store.claim(DRIVER, KEY, PATH)).isInstanceOf(Claim.Mine.class);
    }

    @Test
    void theSameKeyForAnotherCommandIsRefused() {
        claim();
        assertThat(store.claim(DRIVER, KEY, "POST /api/driver/stops/31/complete")).isInstanceOf(Claim.Reused.class);
    }

    @Test
    void keysBelongToOneUser() {
        claim();
        assertThat(store.claim("kc-user-2", KEY, PATH)).isInstanceOf(Claim.Mine.class);
    }

    @Test
    void anAbandonedRequestIsTakenOverAndTheOldOneCannotTouchIt() {
        Claim.Mine abandoned = claim();
        clock.set(clock.instant().plusSeconds(61));

        Claim.Mine taken = claim();
        store.release(DRIVER, KEY, abandoned);
        store.complete(DRIVER, KEY, abandoned, 500, "cũ");
        assertThat(store.claim(DRIVER, KEY, PATH)).isInstanceOf(Claim.Busy.class);

        store.complete(DRIVER, KEY, taken, 200, "mới");
        assertThat(store.claim(DRIVER, KEY, PATH)).isEqualTo(new Claim.Done(200, "mới"));
    }

    @Test
    void anAnswerTooLongToKeepFreesTheKey() {
        store.complete(DRIVER, KEY, claim(), 200, "x".repeat(DriverRequestKeyStore.MAX_BODY_CHARS + 1));
        assertThat(store.claim(DRIVER, KEY, PATH)).isInstanceOf(Claim.Mine.class);
    }

    @Test
    void oldKeysArePurged() {
        claim();
        clock.set(clock.instant().plus(Duration.ofDays(7)).plusSeconds(1));
        store.claim(DRIVER, "another-key-1", PATH);

        assertThat(store.purge()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from driver_request_keys", Integer.class)).isEqualTo(1);
    }

    @Test
    void withoutTheMigrationTheStoreSaysItIsUnavailable() {
        DataSource empty = H2Migrations.database("no-request-keys");
        DriverRequestKeyStore missing =
                new DriverRequestKeyStore(new JdbcTemplate(empty), new DataSourceTransactionManager(empty), clock);
        assertThat(missing.available()).isFalse();
        assertThat(missing.purge()).isZero();
        assertThat(store.available()).isTrue();
    }
}
