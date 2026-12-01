package fu.se184491.loadmaster_be.helpers;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/** Giờ việc thật sự xảy ra, do app gửi kèm khi phát lại việc đã làm lúc mất mạng. */
class OccurredAtTest {

    private static final Instant NOW = Instant.parse("2026-12-01T08:00:00Z");
    private static final Instant ARRIVED = Instant.parse("2026-12-01T06:00:00Z");

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static Instant resolve(String header, Instant notBefore) {
        return OccurredAt.resolve(header, NOW, notBefore);
    }

    @Test
    void takesTheTimeTheAppRecorded() {
        assertThat(resolve("2026-12-01T06:30:00Z", ARRIVED)).isEqualTo(Instant.parse("2026-12-01T06:30:00Z"));
        assertThat(resolve(" 2026-12-01T06:30:00Z ", null)).isEqualTo(Instant.parse("2026-12-01T06:30:00Z"));
    }

    @Test
    void withoutAReadableTimeItIsNow() {
        assertThat(resolve(null, ARRIVED)).isEqualTo(NOW);
        assertThat(resolve("", ARRIVED)).isEqualTo(NOW);
        assertThat(resolve("hôm qua", ARRIVED)).isEqualTo(NOW);
        assertThat(resolve("2026-12-01T06:30:00", ARRIVED)).isEqualTo(NOW);
    }

    @Test
    void aPhoneClockThatRunsAheadNeverWritesTheFuture() {
        assertThat(resolve("2026-12-01T08:00:01Z", ARRIVED)).isEqualTo(NOW);
    }

    @Test
    void workOlderThanThreeDaysIsNotBelieved() {
        assertThat(resolve(NOW.minus(Duration.ofHours(72)).toString(), null)).isEqualTo(NOW.minus(Duration.ofHours(72)));
        assertThat(resolve(NOW.minus(Duration.ofHours(72)).minusSeconds(1).toString(), null)).isEqualTo(NOW);
    }

    @Test
    void neverBeforeTheStepThatHadToComeFirst() {
        // Đồng hồ điện thoại lệch vài phút: kéo về mốc trước đó; lệch nhiều thì giờ của app không đáng tin
        assertThat(resolve(ARRIVED.minus(Duration.ofMinutes(15)).toString(), ARRIVED)).isEqualTo(ARRIVED);
        assertThat(resolve(ARRIVED.minus(Duration.ofMinutes(16)).toString(), ARRIVED)).isEqualTo(NOW);
        assertThat(resolve(ARRIVED.toString(), ARRIVED)).isEqualTo(ARRIVED);
    }

    @Test
    void anEarlierStepInTheFutureIsIgnored() {
        assertThat(resolve("2026-12-01T07:59:00Z", NOW.plusSeconds(60))).isEqualTo(NOW);
    }

    @Test
    void readsTheHeaderOfTheCurrentRequestInTheServerTimeZone() {
        Instant tenMinutesAgo = Instant.now().minus(Duration.ofMinutes(10));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Occurred-At", tenMinutesAgo.toString());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertThat(OccurredAt.instant(null)).isEqualTo(tenMinutesAgo);
        assertThat(OccurredAt.local(null)).isEqualTo(LocalDateTime.ofInstant(tenMinutesAgo, ZoneId.systemDefault()));
        LocalDateTime fiveMinutesAgo = LocalDateTime.now().minusMinutes(5);
        assertThat(OccurredAt.local(fiveMinutesAgo)).isEqualTo(fiveMinutesAgo);
    }

    @Test
    void outsideARequestItIsNow() {
        Instant before = Instant.now();
        assertThat(OccurredAt.instant(null)).isBetween(before, Instant.now());
    }
}
