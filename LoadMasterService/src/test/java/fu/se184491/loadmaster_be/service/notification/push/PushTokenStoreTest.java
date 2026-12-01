package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.support.H2Migrations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Mã nhận thông báo đẩy của từng máy, trên đúng file V66. */
class PushTokenStoreTest {

    private static final String PHONE = "ExponentPushToken[aaaaaaaaaaaaaaaaaaaaaa]";
    private static final String TABLET = "ExponentPushToken[bbbbbbbbbbbbbbbbbbbbbb]";

    private JdbcTemplate jdbc;
    private MutableClock clock;
    private PushTokenStore store;

    @BeforeEach
    void setUp() {
        DataSource database = H2Migrations.database("push-tokens");
        jdbc = new JdbcTemplate(database);
        jdbc.execute("create table users (id bigint primary key)");
        jdbc.update("insert into users (id) values (1), (2)");
        H2Migrations.run(database, "V66__push_tokens.sql");
        clock = new MutableClock(Instant.parse("2026-12-01T03:00:00Z"));
        store = new PushTokenStore(jdbc, new DataSourceTransactionManager(database), clock);
    }

    @Test
    void everyPhoneOfAUserIsRemembered() {
        store.save(1L, PHONE, "ANDROID", "vi");
        store.save(1L, TABLET, "IOS", "en");

        assertThat(store.tokensOf(List.of(1L, 2L))).containsExactlyInAnyOrder(
                new PushTokenStore.Token(PHONE, 1L, "vi"), new PushTokenStore.Token(TABLET, 1L, "en"));
    }

    @Test
    void registeringAgainChangesTheLanguageNotTheNumberOfPhones() {
        store.save(1L, PHONE, "ANDROID", "vi");
        store.save(1L, PHONE, "ANDROID", "en");

        assertThat(store.tokensOf(List.of(1L))).containsExactly(new PushTokenStore.Token(PHONE, 1L, "en"));
    }

    @Test
    void aPhoneBelongsToTheLastPersonWhoSignedInOnIt() {
        store.save(1L, PHONE, "ANDROID", "vi");
        store.save(2L, PHONE, "ANDROID", "vi");

        assertThat(store.tokensOf(List.of(1L))).isEmpty();
        assertThat(store.tokensOf(List.of(2L))).extracting(PushTokenStore.Token::value).containsExactly(PHONE);
    }

    @Test
    void nobodyRemovesAnotherPersonsPhone() {
        store.save(1L, PHONE, "ANDROID", "vi");

        store.remove(2L, PHONE);
        assertThat(store.tokensOf(List.of(1L))).hasSize(1);

        store.remove(1L, PHONE);
        assertThat(store.tokensOf(List.of(1L))).isEmpty();
    }

    @Test
    void onlyTheTenNewestPhonesAreKept() {
        for (int i = 0; i < 12; i++) {
            clock.set(clock.instant().plusSeconds(1));
            store.save(1L, "ExponentPushToken[phone-number-" + i + "]", "ANDROID", "vi");
        }

        assertThat(store.tokensOf(List.of(1L))).hasSize(PushTokenStore.MAX_PER_USER)
                .extracting(PushTokenStore.Token::value)
                .doesNotContain("ExponentPushToken[phone-number-0]", "ExponentPushToken[phone-number-1]")
                .contains("ExponentPushToken[phone-number-11]");
    }

    @Test
    void uninstalledPhonesAreForgotten() {
        store.save(1L, PHONE, "ANDROID", "vi");
        store.save(2L, TABLET, "ANDROID", "vi");

        store.forget(List.of(PHONE));

        assertThat(store.tokensOf(List.of(1L, 2L))).extracting(PushTokenStore.Token::value).containsExactly(TABLET);
        store.forget(List.of());
        assertThat(store.tokensOf(List.of())).isEmpty();
    }

    @Test
    void deletingTheAccountForgetsItsPhones() {
        store.save(1L, PHONE, "ANDROID", "vi");

        jdbc.update("delete from users where id = 1");

        assertThat(jdbc.queryForObject("select count(*) from push_tokens", Integer.class)).isZero();
    }

    @Test
    void withoutTheTableTheFeatureIsOff() {
        DataSource empty = H2Migrations.database("push-tokens-missing");
        PushTokenStore off = new PushTokenStore(new JdbcTemplate(empty), new DataSourceTransactionManager(empty), clock);

        assertThat(store.available()).isTrue();
        assertThat(off.available()).isFalse();
    }
}
