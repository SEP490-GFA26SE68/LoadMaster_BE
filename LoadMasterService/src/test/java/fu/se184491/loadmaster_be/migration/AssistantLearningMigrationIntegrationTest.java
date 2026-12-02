package fu.se184491.loadmaster_be.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * V63: bốn bảng học của trợ lý dựng được trên PostgreSQL thật sau V53, khoá ngoại tới tin nhắn trợ lý chạy đúng, và chạy
 * lại nguyên V53 + V63 không lỗi, không mất dữ liệu. Các test khác chạy chính file này trên H2; chỉ test này kiểm trên
 * PostgreSQL (bỏ qua khi máy không có Docker, như {@link AssistantTablesMigrationIntegrationTest}).
 */
class AssistantLearningMigrationIntegrationTest {

    private static final String V53 = "db/migration/V53__assistant_tables.sql";
    private static final String V63 = "db/migration/V63__assistant_learning.sql";
    private static final String SCHEMA = "app";
    private static final String[] TABLES = {"assistant_feedback", "assistant_turn_failures", "assistant_cards",
            "assistant_knowledge"};

    @Test
    void migrationCreatesTheFourLearningTablesAfterV53AndCanBeRunAgain() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for the PostgreSQL migration integration test");

        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            try (Connection connection = connection(postgres)) {
                // Schema đã có bảng khác (như DB đang chạy) để Flyway baseline ở V52 rồi chạy V53 và V63
                execute(connection, "CREATE SCHEMA " + SCHEMA);
                execute(connection, "CREATE TABLE " + SCHEMA + ".users (id BIGSERIAL PRIMARY KEY)");
            }

            migrate(postgres);

            try (Connection connection = connection(postgres)) {
                execute(connection, "SET search_path TO " + SCHEMA);
                for (String table : TABLES) {
                    assertEquals("1", scalar(connection, "SELECT count(*) FROM information_schema.tables"
                            + " WHERE table_schema = '" + SCHEMA + "' AND table_name = '" + table + "'"), table);
                }
                assertEquals("timestamp with time zone", type(connection, "assistant_feedback", "created_at"));
                assertEquals("timestamp with time zone", type(connection, "assistant_turn_failures", "created_at"));
                assertEquals("timestamp with time zone", type(connection, "assistant_cards", "decided_at"));
                assertEquals("text", type(connection, "assistant_cards", "fail_codes"));
                assertEquals("text", type(connection, "assistant_turn_failures", "question"));

                // Khoá ngoại tới tin nhắn trợ lý (V53): có tin thật thì ghi được, tin không có thì bị chặn
                execute(connection, "INSERT INTO assistant_conversations (public_id, channel, created_at, updated_at)"
                        + " VALUES ('conv-1', 'APP', now(), now())");
                String messageId = scalar(connection, "INSERT INTO assistant_messages (conversation_id, role, content,"
                        + " created_at) SELECT id, 'ASSISTANT', 'Xin chào', now() FROM assistant_conversations"
                        + " WHERE public_id = 'conv-1' RETURNING id::text");

                execute(connection, "INSERT INTO assistant_feedback (message_id, rating, reason, note, created_at,"
                        + " updated_at) VALUES (" + messageId + ", 'DOWN', 'WRONG', 'Sai số kiện', now(), now())");
                assertThrows(SQLException.class, () -> execute(connection, "INSERT INTO assistant_feedback"
                        + " (message_id, rating, created_at, updated_at) VALUES (" + messageId
                        + ", 'UP', now(), now())"), "mỗi tin chỉ có một đánh giá");
                assertThrows(SQLException.class, () -> execute(connection, "INSERT INTO assistant_feedback"
                        + " (message_id, rating, created_at, updated_at) VALUES (999999, 'UP', now(), now())"),
                        "tin không có thì khoá ngoại chặn");

                execute(connection, "INSERT INTO assistant_cards (card_id, message_id, type, trip_code, item_count,"
                        + " status, created_at) VALUES ('k_AAAAAAAAAAAAAAAAAAAAAA', " + messageId
                        + ", 'ASSIGN_REQUIREMENTS', 'TRIP-1', 2, 'OPEN', now())");
                assertThrows(SQLException.class, () -> execute(connection, "INSERT INTO assistant_cards (card_id,"
                        + " message_id, type, item_count, status, created_at) VALUES ('k_AAAAAAAAAAAAAAAAAAAAAA', "
                        + messageId + ", 'ASSIGN_REQUIREMENTS', 1, 'OPEN', now())"), "mã thẻ là duy nhất");
                assertThrows(SQLException.class, () -> execute(connection, "INSERT INTO assistant_cards (card_id,"
                        + " message_id, type, item_count, status, created_at) VALUES ('k_BBBBBBBBBBBBBBBBBBBBBB',"
                        + " 999999, 'ASSIGN_REQUIREMENTS', 1, 'OPEN', now())"), "tin không có thì khoá ngoại chặn");
                assertEquals("1", scalar(connection, "UPDATE assistant_cards SET status = 'DONE', ok_count = 2,"
                        + " fail_codes = '[\"TRIP_NOT_EDITABLE\"]', decided_at = now() WHERE card_id ="
                        + " 'k_AAAAAAAAAAAAAAAAAAAAAA' AND status = 'OPEN' RETURNING 1"));

                // Lượt hỏng của khách: không hội thoại, không người dùng
                execute(connection, "INSERT INTO assistant_turn_failures (channel, question, error_code, duration_ms,"
                        + " tokens, created_at) VALUES ('PUBLIC', 'Gói Pro giá bao nhiêu?', 'UNEXPECTED', 10, 0, now())");
                execute(connection, "INSERT INTO assistant_knowledge (status, audience, title, body, created_at,"
                        + " updated_at) VALUES ('DRAFT', 'PUBLIC', 'Tiêu đề', 'Nội dung', now(), now())");
                assertEquals("0", scalar(connection, "SELECT source_count FROM assistant_knowledge"));

                assertEquals("2", scalar(connection, "SELECT count(*) FROM pg_indexes WHERE schemaname = '" + SCHEMA
                        + "' AND indexname IN ('idx_assistant_turn_failures_created_at',"
                        + " 'idx_assistant_knowledge_status')"));
                // Không khoá ngoại tới users / companies, chỉ tới assistant_messages
                assertEquals("0", scalar(connection, "SELECT count(*) FROM information_schema.table_constraints tc"
                        + " JOIN information_schema.constraint_column_usage ccu ON ccu.constraint_name = tc.constraint_name"
                        + " WHERE tc.table_schema = '" + SCHEMA + "' AND tc.constraint_type = 'FOREIGN KEY'"
                        + " AND tc.table_name LIKE 'assistant_%' AND ccu.table_name IN ('users', 'companies')"));

                // Chạy lại nguyên V53 rồi V63: không lỗi, dữ liệu còn nguyên
                execute(connection, script(V53));
                execute(connection, script(V63));
                assertEquals("1", scalar(connection, "SELECT count(*) FROM assistant_feedback"));
                assertEquals("DONE", scalar(connection, "SELECT status FROM assistant_cards"));
                assertEquals("1", scalar(connection, "SELECT count(*) FROM assistant_turn_failures"));
                assertEquals("1", scalar(connection, "SELECT count(*) FROM assistant_knowledge"));
            }
        }
    }

    private static void migrate(PostgreSQLContainer postgres) throws IOException {
        // Chỉ dò thư mục chứa đúng V53 và V63: db/migration của develop có hai file V47 nên Flyway dò cả thư mục sẽ báo trùng
        Path dir = Files.createTempDirectory("assistant-learning-migration");
        Files.writeString(dir.resolve("V53__assistant_tables.sql"), script(V53));
        Files.writeString(dir.resolve("V63__assistant_learning.sql"), script(V63));
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("filesystem:" + dir.toAbsolutePath())
                .schemas(SCHEMA)
                .baselineOnMigrate(true)
                .baselineVersion(MigrationVersion.fromVersion("52"))
                .target(MigrationVersion.fromVersion("63"))
                .load()
                .migrate();
    }

    private static String script(String resource) throws IOException {
        try (InputStream in = AssistantLearningMigrationIntegrationTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertNotNull(in, resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String type(Connection connection, String table, String column) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT data_type FROM information_schema.columns"
                + " WHERE table_schema = ? AND table_name = ? AND column_name = ?")) {
            statement.setString(1, SCHEMA);
            statement.setString(2, table);
            statement.setString(3, column);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next(), () -> "Missing column " + table + "." + column);
                return result.getString(1);
            }
        }
    }

    private static Connection connection(PostgreSQLContainer postgres) throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static String scalar(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getString(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
