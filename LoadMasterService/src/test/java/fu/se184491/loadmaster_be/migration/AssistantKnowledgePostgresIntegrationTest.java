package fu.se184491.loadmaster_be.migration;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.service.assistant.learning.JdbcKnowledgeStore;
import fu.se184491.loadmaster_be.service.assistant.learning.JdbcLearningStore;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Decision;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Limits;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Result;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Kho kiến thức trên PostgreSQL thật (khoá, kiểu thời gian, khoá sinh tự động, hạn giờ truy vấn): soạn, duyệt theo phiên bản,
 * sửa kéo mục về nháp, ngừng dùng. Các test khác của kho chạy trên H2; bỏ qua khi máy không có Docker, như
 * {@link AssistantLearningMigrationIntegrationTest}.
 */
class AssistantKnowledgePostgresIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00.123456Z");
    private static final Limits LIMITS = new Limits(40, 6_000);
    private static final long REVIEWER = 31L;

    @Test
    void theKnowledgeStoreWorksOnPostgres() {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for the PostgreSQL knowledge store integration test");

        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            DriverManagerDataSource dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                    postgres.getPassword());
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("CREATE TABLE users (id BIGSERIAL PRIMARY KEY)");
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V53__assistant_tables.sql"),
                    new ClassPathResource("db/migration/V63__assistant_learning.sql")).execute(dataSource);
            // Code đọc ghi giờ VN không múi giờ (V71): schema test phải ở kiểu sau V71 như DB thật
            fu.se184491.loadmaster_be.support.TimestampMigration.apply(jdbc);
            DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
            KnowledgeStore store = new JdbcKnowledgeStore(jdbc, transactions,
                    new JdbcLearningStore(jdbc, transactions));
            assertThat(store.available()).isTrue();

            Entry draft = store.create(AssistantChannel.APP, "Nhập kho", "Quét mã QR.", "Nhập kho?", null, 3, REVIEWER, T0);
            assertThat(store.find(draft.id()).orElseThrow()).isEqualTo(draft);
            assertThat(draft.sourceCount()).isEqualTo(3);
            // Cột thời gian giữ tới giây, giờ VN (V71): giờ ghi đã cắt phần lẻ giây
            assertThat(draft.createdAt()).isEqualTo(T0.truncatedTo(ChronoUnit.SECONDS));

            assertThat(store.approve(draft.id(), draft.updatedAt().minusSeconds(1), REVIEWER, LIMITS, T0.plusSeconds(5)).result())
                    .as("phiên bản cũ thì thua").isEqualTo(Result.WRONG_STATE);
            Decision approved = store.approve(draft.id(), draft.updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(5));
            assertThat(approved.result()).isEqualTo(Result.DONE);
            assertThat(store.approved()).extracting(Entry::id).containsExactly(draft.id());

            Entry second = store.create(AssistantChannel.APP, "Xuất kho", "Chọn chuyến.", null, null, REVIEWER, T0);
            assertThat(store.approve(second.id(), second.updatedAt(), REVIEWER, new Limits(1, 6_000), T0.plusSeconds(6)).result())
                    .as("đủ mục").isEqualTo(Result.FULL);
            Entry waiting = store.create(AssistantChannel.PUBLIC, "Chờ", "CẦN NGƯỜI VIẾT: giá.", null, null, REVIEWER, T0);
            assertThat(store.approve(waiting.id(), waiting.updatedAt(), REVIEWER, LIMITS, T0.plusSeconds(6)).result())
                    .isEqualTo(Result.PLACEHOLDER);

            assertThat(store.titlesInUse()).contains(new KnowledgeStore.Title(AssistantChannel.APP, "Nhập kho"),
                    new KnowledgeStore.Title(AssistantChannel.PUBLIC, "Chờ"));
            jdbc.update("update assistant_knowledge set status = 'RETIRED' where id = ?", draft.id());
            assertThat(store.titlesInUse()).doesNotContain(new KnowledgeStore.Title(AssistantChannel.APP, "Nhập kho"));
            assertThat(store.approved()).isEmpty();
            assertThat(store.list(KnowledgeStatus.DRAFT, 10)).extracting(Entry::id)
                    .containsExactlyInAnyOrder(second.id(), waiting.id());
        }
    }
}
