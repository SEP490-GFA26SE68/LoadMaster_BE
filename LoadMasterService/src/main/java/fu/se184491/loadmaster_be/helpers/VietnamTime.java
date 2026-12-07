package fu.se184491.loadmaster_be.helpers;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Đổi một thời điểm sang giờ Việt Nam để ghi vào cột {@code timestamp} (không múi giờ) và ngược lại (V71: mọi cột thời gian
 * là giờ VN). Dùng cho SQL viết tay qua JdbcTemplate, để kết quả không phụ thuộc múi giờ của phiên hay của JVM.
 */
public final class VietnamTime {

    public static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Biểu thức SQL của giờ hiện tại theo giờ VN, cắt phần lẻ giây — dùng thay {@code clock_timestamp()} khi ghi cột thời gian. */
    public static final String SQL_NOW = "date_trunc('second', clock_timestamp() AT TIME ZONE 'Asia/Ho_Chi_Minh')";

    private VietnamTime() {
    }

    public static LocalDateTime local(Instant at) {
        return at == null ? null : LocalDateTime.ofInstant(at, ZONE);
    }

    public static Instant instant(LocalDateTime at) {
        return at == null ? null : at.atZone(ZONE).toInstant();
    }
}
