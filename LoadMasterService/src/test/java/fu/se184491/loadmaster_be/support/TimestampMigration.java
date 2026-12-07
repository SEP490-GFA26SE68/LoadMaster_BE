package fu.se184491.loadmaster_be.support;

import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Chạy V71 (mọi cột thời gian thành timestamp(0) giờ VN) trên schema test đã dựng từ các file SQL kiểu cũ, đúng thứ tự như trên
 * DB thật: bảng có trước, V71 đổi kiểu sau. Code hiện tại đọc ghi theo kiểu mới nên schema test cũng phải ở kiểu mới.
 */
public final class TimestampMigration {

    private static final String SCRIPT = "/db/migration/V71__thoi_gian_dong_nhat.sql";

    private TimestampMigration() {
    }

    public static void apply(JdbcTemplate sql) {
        try (InputStream input = TimestampMigration.class.getResourceAsStream(SCRIPT)) {
            if (input == null) {
                throw new IllegalStateException("Missing " + SCRIPT);
            }
            sql.execute(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
