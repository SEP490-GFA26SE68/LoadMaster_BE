package fu.se184491.loadmaster_be.migration;

import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * V71 (thời gian đồng nhất): mọi cột thời gian thành timestamp(0) giờ VN. Chuỗi "yyyy-MM-dd HH:mm:ss" giữ nguyên giá trị;
 * timestamptz đổi sang giờ VN; phần lẻ giây bị cắt; bốn cột máy giữ timestamptz; nhật ký PLAN_APPROVED của OptimizeService
 * (giờ VN bị lưu như UTC) về đúng giờ; mặc định theo giờ VN; ràng buộc thứ tự dựng lại bằng phép so thời gian; chạy lại được.
 * Phiên của test đặt UTC như DB của VPS, để chứng minh kết quả không phụ thuộc múi giờ phiên.
 */
class UnifiedTimestampMigrationIntegrationTest {

    private static final String MIGRATION = "db/migration/V71__thoi_gian_dong_nhat.sql";

    @Test
    void convertsEveryTimeColumnToVietnamSecondsAndCanRunTwice() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is required");

        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                    postgres.getPassword())) {
                execute(connection, "SET TIME ZONE 'UTC'");
                execute(connection, """
                        CREATE TABLE users (id BIGINT PRIMARY KEY,
                            created_at VARCHAR(19) NOT NULL CHECK (created_at ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}$'),
                            updated_at VARCHAR(19) NOT NULL,
                            CONSTRAINT chk_users_updated_after_created CHECK (updated_at::text >= created_at::text));
                        INSERT INTO users VALUES (1, '2026-12-04 22:03:47', '2026-12-04 22:08:04');
                        CREATE TABLE trips (id BIGINT PRIMARY KEY, created_at TIMESTAMPTZ);
                        INSERT INTO trips VALUES (24, '2026-12-07 03:56:39.866904+00');
                        CREATE TABLE audit_logs (id BIGINT PRIMARY KEY, action_type VARCHAR(50), new_values JSONB,
                            created_at TIMESTAMPTZ);
                        INSERT INTO audit_logs VALUES
                            (1, 'PLAN_APPROVED', '{"approved": true, "approved_by": 9}', '2026-12-05 21:56:21.5+00'),
                            (2, 'PLAN_APPROVED', '{"approved": true, "manuallyEdited": false}', '2026-12-05 07:56:21+00');
                        CREATE TABLE optimization_jobs (id BIGINT PRIMARY KEY, created_at TIMESTAMP(6),
                            dispatch_expires_at TIMESTAMPTZ, lease_expires_at TIMESTAMPTZ, execution_started_at TIMESTAMPTZ);
                        INSERT INTO optimization_jobs VALUES (37, '2026-12-07 12:18:40.868714', NULL,
                            '2026-12-07 05:20:00+00', '2026-12-07 05:18:41.123+00');
                        CREATE TABLE driver_request_keys (id BIGINT PRIMARY KEY, created_at TIMESTAMPTZ NOT NULL);
                        INSERT INTO driver_request_keys VALUES (1, '2026-12-06 14:13:51.965+00');
                        CREATE TABLE vehicle_warehouse_transfers (id BIGINT PRIMARY KEY,
                            requested_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(), departed_at TIMESTAMPTZ,
                            CHECK (departed_at IS NULL OR departed_at >= requested_at));
                        INSERT INTO vehicle_warehouse_transfers VALUES (1, '2026-12-07 01:00:00.4+00', '2026-12-07 01:00:00.9+00');
                        """);

                execute(connection, script(MIGRATION));
                execute(connection, script(MIGRATION));    // chạy lại: không lỗi, không đổi gì

                assertEquals("timestamp(0) without time zone", typeOf(connection, "users", "created_at"));
                assertEquals("2026-12-04 22:03:47", text(connection, "SELECT created_at FROM users WHERE id = 1"));
                assertEquals("2026-12-07 10:56:39", text(connection, "SELECT created_at FROM trips WHERE id = 24"));
                // Dòng do OptimizeService ghi lấy lại đúng giờ VN đã định ghi; dòng do Java ghi đổi như mọi thời điểm
                assertEquals("2026-12-05 21:56:21", text(connection, "SELECT created_at FROM audit_logs WHERE id = 1"));
                assertEquals("2026-12-05 14:56:21", text(connection, "SELECT created_at FROM audit_logs WHERE id = 2"));
                assertEquals("2026-12-07 12:18:40", text(connection, "SELECT created_at FROM optimization_jobs WHERE id = 37"));
                assertEquals("2026-12-07 08:00:00", text(connection, "SELECT requested_at FROM vehicle_warehouse_transfers"));

                // Bốn cột máy giữ nguyên timestamptz
                for (String column : new String[]{"dispatch_expires_at", "lease_expires_at", "execution_started_at"}) {
                    assertEquals("timestamp with time zone", typeOf(connection, "optimization_jobs", column));
                }
                assertEquals("timestamp with time zone", typeOf(connection, "driver_request_keys", "created_at"));

                // Mặc định ghi giờ VN, không theo múi giờ của phiên (UTC ở đây)
                execute(connection, "INSERT INTO vehicle_warehouse_transfers (id) VALUES (2)");
                String inserted = text(connection, "SELECT requested_at FROM vehicle_warehouse_transfers WHERE id = 2");
                String vnNow = text(connection, "SELECT date_trunc('second', now() AT TIME ZONE 'Asia/Ho_Chi_Minh')");
                assertEquals(vnNow.substring(0, 16), inserted.substring(0, 16));

                // Ràng buộc thứ tự là phép so thời gian
                assertTrue(constraintDef(connection, "chk_users_updated_after_created").contains("updated_at >= created_at"));
                assertThrows(SQLException.class, () -> execute(connection,
                        "INSERT INTO users VALUES (2, '2026-12-05 10:00:00', '2026-12-05 09:59:59')"));
            }
        }
    }

    private static String typeOf(Connection connection, String table, String column) throws SQLException {
        return text(connection, "SELECT format_type(atttypid, atttypmod) FROM pg_attribute WHERE attrelid = '" + table
                + "'::regclass AND attname = '" + column + "' AND NOT attisdropped");
    }

    private static String constraintDef(Connection connection, String name) throws SQLException {
        return text(connection, "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = '" + name + "'");
    }

    private static String text(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next(), sql);
            return result.getString(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String script(String resource) throws IOException {
        try (InputStream input = UnifiedTimestampMigrationIntegrationTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException(resource);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
