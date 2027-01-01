package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Thời điểm tạo của phương án trên PostgreSQL thật: phương án của lần chạy lấy giờ của job; bản sao do duyệt (dùng chung
 * job với bản gốc) lấy giờ nhật ký duyệt đầu tiên của chính nó, không có thì để trống — không bao giờ lấy giờ của job.
 */
class LoadPlanCreatedAtPostgresTest {

    @Test
    void createdAtComesFromTheRunOrFromTheApprovalThatMadeTheCopy() {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is required");

        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            DriverManagerDataSource source = new DriverManagerDataSource(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            new JdbcTemplate(source).execute("""
                    CREATE TABLE users (id BIGINT PRIMARY KEY, full_name VARCHAR(150));
                    CREATE TABLE trips (id BIGINT PRIMARY KEY, company_id BIGINT);
                    CREATE TABLE optimization_jobs (id BIGINT PRIMARY KEY, job_uuid VARCHAR(64), trip_id BIGINT,
                        status VARCHAR(30), objective VARCHAR(30), algorithm_name VARCHAR(60), computation_ms BIGINT,
                        vehicle_id BIGINT, parent_plan_id BIGINT, created_at TIMESTAMP(0));
                    CREATE TABLE load_plans (id BIGINT PRIMARY KEY, job_id BIGINT, plan_name VARCHAR(100),
                        version INT, parent_plan_id BIGINT, packed_items_count INT,
                        volume_utilization NUMERIC(7, 4), weight_utilization NUMERIC(7, 4), is_approved BOOLEAN,
                        approved_by BIGINT, cog_x NUMERIC(10, 3), cog_y NUMERIC(10, 3), cog_z NUMERIC(10, 3),
                        front_axle_load NUMERIC(10, 2), rear_axle_load NUMERIC(10, 2), rehandling_count INT,
                        objective VARCHAR(30), candidate_label VARCHAR(1), algorithm_name VARCHAR(60),
                        manually_edited BOOLEAN, is_stale BOOLEAN, plan_score JSONB, candidate_profile VARCHAR(20),
                        duplicate_of VARCHAR(1));
                    CREATE TABLE audit_logs (id BIGSERIAL PRIMARY KEY, company_id BIGINT, action_type VARCHAR(50),
                        entity_name VARCHAR(50), entity_id VARCHAR(255), created_at TIMESTAMP(0));

                    INSERT INTO trips VALUES (10, 1);
                    INSERT INTO optimization_jobs (id, trip_id, parent_plan_id, created_at) VALUES
                        (100, 10, NULL, '2026-12-20 08:30:00'),
                        (101, 10, 1, '2026-12-20 09:00:00'),
                        (102, 10, NULL, NULL);
                    INSERT INTO load_plans (id, job_id, parent_plan_id, manually_edited) VALUES
                        (1, 100, NULL, NULL),   -- phương án của lần chạy
                        (2, 100, 1, TRUE),      -- bản chỉnh tay, duyệt hai lần
                        (3, 100, 1, NULL),      -- bản sao chỉ đổi ghim
                        (4, 100, 1, TRUE),      -- bản chỉnh tay không còn nhật ký
                        (5, 101, 1, NULL),      -- bản chạy lại: job riêng, cha trùng cha của job
                        (6, 102, NULL, NULL);   -- job cũ không ghi giờ
                    INSERT INTO audit_logs (company_id, action_type, entity_name, entity_id, created_at) VALUES
                        (1, 'PLAN_APPROVED', 'LOAD_PLAN', '1', '2026-12-20 08:45:00'),
                        (1, 'PLAN_APPROVED', 'LOAD_PLAN', '2', '2026-12-20 10:00:00'),
                        (1, 'PLAN_APPROVED', 'LOAD_PLAN', '2', '2026-12-21 10:00:00'),
                        (1, 'PLAN_APPROVED', 'LOAD_PLAN', '3', '2026-12-20 11:00:00'),
                        (1, 'PLAN_REJECTED', 'LOAD_PLAN', '4', '2026-12-20 12:00:00'),
                        (2, 'PLAN_APPROVED', 'LOAD_PLAN', '4', '2026-12-20 12:00:00');
                    """);

            Map<Long, Instant> createdAt = new HashMap<>();
            for (LoadPlanDetailResponse plan : new LoadPlanReadRepository(new NamedParameterJdbcTemplate(source))
                    .findPlansByTrip(10L)) {
                createdAt.put(plan.getId(), plan.getCreatedAt());
            }

            // Giờ lưu là giờ Việt Nam (UTC+7).
            assertThat(createdAt).hasSize(6)
                    .containsEntry(1L, Instant.parse("2026-12-20T01:30:00Z"))
                    .containsEntry(2L, Instant.parse("2026-12-20T03:00:00Z"))
                    .containsEntry(3L, Instant.parse("2026-12-20T04:00:00Z"))
                    .containsEntry(4L, null)
                    .containsEntry(5L, Instant.parse("2026-12-20T02:00:00Z"))
                    .containsEntry(6L, null);
        }
    }
}
