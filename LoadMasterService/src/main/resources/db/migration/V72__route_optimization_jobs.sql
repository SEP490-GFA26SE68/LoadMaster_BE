-- Tối ưu tuyến bất đồng bộ: job PostgreSQL là nguồn sự thật; outbox đẩy Kafka (hoặc worker nội bộ khi chưa bật broker).
-- Một job đang mở (PENDING/RUNNING/RETRY) mỗi chuyến. Fail Goong không ghi phương án A/B/C; chạy lại cả job.
-- Kiểu thời gian: timestamp(0) giờ Việt Nam, cùng V71.

CREATE TABLE IF NOT EXISTS route_optimization_jobs (
    id                   BIGSERIAL     PRIMARY KEY,
    job_uuid             VARCHAR(36)   NOT NULL UNIQUE,
    trip_id              BIGINT        NOT NULL REFERENCES trips (id) ON DELETE CASCADE,
    company_id           BIGINT        NOT NULL,
    requested_by_user_id BIGINT        NULL,
    status               VARCHAR(16)   NOT NULL,
    stop_fingerprint     VARCHAR(64)   NOT NULL,
    attempt_count        INT           NOT NULL DEFAULT 0,
    next_attempt_at      TIMESTAMP(0)  NULL,
    failure_code         VARCHAR(64)   NULL,
    run_id               VARCHAR(36)   NULL,
    created_at           TIMESTAMP(0)  NOT NULL DEFAULT date_trunc('second', clock_timestamp() AT TIME ZONE 'Asia/Ho_Chi_Minh'),
    updated_at           TIMESTAMP(0)  NOT NULL DEFAULT date_trunc('second', clock_timestamp() AT TIME ZONE 'Asia/Ho_Chi_Minh'),
    started_at           TIMESTAMP(0)  NULL,
    finished_at          TIMESTAMP(0)  NULL,
    CONSTRAINT chk_route_optimization_jobs_status
        CHECK (status IN ('PENDING', 'RUNNING', 'RETRY', 'COMPLETED', 'FAILED', 'CANCELLED'))
);

CREATE INDEX IF NOT EXISTS idx_route_optimization_jobs_trip_id
    ON route_optimization_jobs (trip_id);

CREATE INDEX IF NOT EXISTS idx_route_optimization_jobs_retry
    ON route_optimization_jobs (next_attempt_at)
    WHERE status = 'RETRY';

CREATE UNIQUE INDEX IF NOT EXISTS uq_route_optimization_jobs_open_trip
    ON route_optimization_jobs (trip_id)
    WHERE status IN ('PENDING', 'RUNNING', 'RETRY');

CREATE TABLE IF NOT EXISTS route_optimize_outbox (
    id               BIGSERIAL     PRIMARY KEY,
    job_uuid         VARCHAR(36)   NOT NULL,
    trip_id          BIGINT        NOT NULL,
    company_id       BIGINT        NOT NULL,
    payload          TEXT          NOT NULL,
    created_at       TIMESTAMP(0)  NOT NULL DEFAULT date_trunc('second', clock_timestamp() AT TIME ZONE 'Asia/Ho_Chi_Minh'),
    published_at     TIMESTAMP(0)  NULL,
    publish_attempts INT           NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_route_optimize_outbox_unpublished
    ON route_optimize_outbox (id)
    WHERE published_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_route_optimize_outbox_job_uuid
    ON route_optimize_outbox (job_uuid);
