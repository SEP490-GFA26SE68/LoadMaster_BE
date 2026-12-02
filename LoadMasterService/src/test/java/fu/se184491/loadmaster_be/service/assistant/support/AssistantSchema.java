package fu.se184491.loadmaster_be.service.assistant.support;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** H2 {@code MODE=PostgreSQL} dựng bằng chính {@code V53} và {@code V63}, cho test cần các bảng trợ lý mà không cần Spring. */
public final class AssistantSchema {

    private AssistantSchema() {
    }

    /** Một DB H2 mới (tên ngẫu nhiên) đã có bảng của V53; {@code withLearningTables}: có cả bốn bảng của V63. */
    public static DataSource newDatabase(boolean withLearningTables) {
        DataSource dataSource = new DriverManagerDataSource("jdbc:h2:mem:assistant-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        runV53(dataSource);
        if (withLearningTables) {
            runV63(dataSource);
        }
        return dataSource;
    }

    public static void runV63(DataSource dataSource) {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V63__assistant_learning.sql")).execute(dataSource);
    }

    /** V53 viết cho PostgreSQL: H2 không nhận {@code TIMESTAMPTZ} và {@code JSONB}, nên đổi sang kiểu tương đương của H2. */
    private static void runV53(DataSource dataSource) {
        try {
            String script = new String(new ClassPathResource("db/migration/V53__assistant_tables.sql").getInputStream()
                    .readAllBytes(), StandardCharsets.UTF_8)
                    .replace("TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE").replace("JSONB", "JSON");
            new ResourceDatabasePopulator(new ByteArrayResource(script.getBytes(StandardCharsets.UTF_8))).execute(dataSource);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
