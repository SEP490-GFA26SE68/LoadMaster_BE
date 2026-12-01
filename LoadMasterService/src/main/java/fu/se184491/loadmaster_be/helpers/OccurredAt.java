package fu.se184491.loadmaster_be.helpers;

import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/**
 * Giờ một việc của tài xế thật sự xảy ra. App làm việc lúc mất mạng rồi gửi lại sau, kèm header {@link #HEADER} là mốc giờ
 * trên điện thoại; không có header (làm việc lúc có mạng, app cũ, web) thì là giờ máy chủ.
 *
 * <p>Không tin hoàn toàn đồng hồ điện thoại: không bao giờ ghi giờ ở tương lai, không nhận mốc cũ hơn {@link #MAX_AGE}, và
 * không sớm hơn bước phải xảy ra trước nó ({@code notBefore}) — lệch trong {@link #CLOCK_SKEW} thì kéo về đúng bước đó, lệch
 * nhiều hơn thì dùng giờ máy chủ. Nhật ký luôn ghi giờ máy chủ nhận được, nên việc gửi muộn vẫn thấy được.
 */
public final class OccurredAt {

    public static final String HEADER = "X-Occurred-At";
    static final Duration MAX_AGE = Duration.ofHours(72);
    static final Duration CLOCK_SKEW = Duration.ofMinutes(15);

    private OccurredAt() {
    }

    /** Như {@link #instant}, theo múi giờ của máy chủ (các cột giờ của chuyến là {@code LocalDateTime}). */
    public static LocalDateTime local(LocalDateTime notBefore) {
        return LocalDateTime.ofInstant(instant(notBefore), ZoneId.systemDefault());
    }

    public static Instant instant(LocalDateTime notBefore) {
        return resolve(header(), Instant.now(),
                notBefore == null ? null : notBefore.atZone(ZoneId.systemDefault()).toInstant());
    }

    static Instant resolve(String header, Instant now, Instant notBefore) {
        Instant at = parse(header);
        if (at == null || at.isAfter(now) || at.isBefore(now.minus(MAX_AGE))) {
            return now;
        }
        if (notBefore == null || !at.isBefore(notBefore)) {
            return at;
        }
        boolean nearlyRight = !at.isBefore(notBefore.minus(CLOCK_SKEW)) && !notBefore.isAfter(now);
        return nearlyRight ? notBefore : now;
    }

    private static Instant parse(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(header.strip());
        } catch (DateTimeParseException unreadable) {
            return null;
        }
    }

    private static String header() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? attributes.getRequest().getHeader(HEADER)
                : null;
    }
}
