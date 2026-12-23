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
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * V79 (bao bì của kiện) trên PostgreSQL thật: thêm cột cho phép trống và một ràng buộc giá trị, chạy lại không lỗi,
 * kiện đã có để trống; file xem trước chạy được cả trước lẫn sau khi có cột. Cần Docker.
 */
class PackagePackagingKindMigrationIntegrationTest {
    private static final String MIGRATION = "db/migration/V79__package_packaging_kind.sql";
    private static final String PREVIEW = "db/manual/2026-12-bao-bi-kien-preview.sql";

    @Test
    void theColumnIsOptionalAndOnlyTakesTheSixKinds() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is required");

        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
                execute(connection, """
                        CREATE TABLE packages (id BIGINT PRIMARY KEY, company_id BIGINT NOT NULL,
                            package_code VARCHAR(100));
                        INSERT INTO packages VALUES (1, 1, 'PK-1');
                        """);

                execute(connection, script(PREVIEW));
                execute(connection, script(MIGRATION));
                execute(connection, script(MIGRATION));  // chạy lại: không lỗi, không đổi gì
                execute(connection, script(PREVIEW));

                assertEquals(List.of("character varying(20) nullable"), query(connection, """
                        SELECT format_type(atttypid, atttypmod) || CASE WHEN attnotnull THEN ' not null' ELSE ' nullable' END
                        FROM pg_attribute
                        WHERE attrelid = 'packages'::regclass AND attname = 'packaging_kind' AND NOT attisdropped
                        """));
                assertEquals(List.of("1"), query(connection,
                        "SELECT count(*) FROM pg_constraint WHERE conname = 'chk_packages_packaging_kind'"));

                execute(connection, """
                        INSERT INTO packages (id, company_id, packaging_kind) VALUES (2, 1, 'CARTON_3PLY'),
                            (3, 1, 'CARTON_5PLY'), (4, 1, 'WOOD_CRATE'), (5, 1, 'PALLET'), (6, 1, 'FOAM_BOX'),
                            (7, 1, 'SOFT_BAG'), (8, 1, NULL)
                        """);
                assertEquals(List.of("1", "8"), query(connection,
                        "SELECT id FROM packages WHERE packaging_kind IS NULL ORDER BY id"));
                assertThrows(SQLException.class, () -> execute(connection,
                        "INSERT INTO packages (id, company_id, packaging_kind) VALUES (9, 1, 'BOX')"));
            }
        }
    }

    private static List<String> query(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            List<String> values = new ArrayList<>();
            while (result.next()) {
                values.add(result.getString(1));
            }
            return values;
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String script(String resource) throws IOException {
        try (InputStream input = PackagePackagingKindMigrationIntegrationTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertNotNull(input, resource);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
