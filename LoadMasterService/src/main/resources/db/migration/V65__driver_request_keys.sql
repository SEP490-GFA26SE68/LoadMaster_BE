-- Khoá của từng lệnh ghi tài xế gửi lại khi có mạng (header Idempotency-Key): gửi lại đúng lệnh đã xong thì nhận đúng câu trả
-- lời cũ, không chạy lần hai (mất câu trả lời giữa đường khi hoàn tất điểm cuối, báo sự cố bị ghi hai lần…).
-- Backend chỉ đọc ghi bảng này bằng JDBC và chạy như cũ khi chưa có bảng. Dòng quá 7 ngày được dọn mỗi ngày.
CREATE TABLE IF NOT EXISTS driver_request_keys (
    subject         VARCHAR(255)             NOT NULL,     -- "sub" trong token: khoá của ai chỉ người đó dùng
    request_key     VARCHAR(64)              NOT NULL,
    path            VARCHAR(255)             NOT NULL,     -- phương thức và đường dẫn của lệnh đầu tiên mang khoá này
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    response_status INT                      NULL,         -- NULL: lệnh đang chạy
    response_body   TEXT                     NULL,
    PRIMARY KEY (subject, request_key)
);
CREATE INDEX IF NOT EXISTS idx_driver_request_keys_created ON driver_request_keys (created_at);

-- ==== Chỉ PostgreSQL (test H2 bỏ phần dưới) ====
-- Không đọc được qua API REST tự sinh của Supabase: chỉ backend (chủ bảng) đọc ghi. Cùng cách với V48, V64.
ALTER TABLE driver_request_keys ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE driver_request_keys FROM PUBLIC;
DO $$
DECLARE
    r text;
BEGIN
    FOREACH r IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
            EXECUTE format('REVOKE ALL ON TABLE driver_request_keys FROM %I', r);
        END IF;
    END LOOP;
END
$$;
