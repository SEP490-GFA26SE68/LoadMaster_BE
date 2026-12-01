-- Mã nhận thông báo đẩy của từng máy (Expo Push), app di động đăng ký sau khi đăng nhập.
-- Backend chỉ đọc ghi bảng này bằng JDBC và coi như không có thông báo đẩy khi chưa có bảng.
CREATE TABLE IF NOT EXISTS push_tokens (
    token      VARCHAR(160)             NOT NULL PRIMARY KEY,   -- một máy chỉ thuộc về người đăng nhập sau cùng
    user_id    BIGINT                   NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    platform   VARCHAR(10)              NOT NULL,
    locale     VARCHAR(5)               NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_push_tokens_user ON push_tokens (user_id);

-- ==== Chỉ PostgreSQL (test H2 bỏ phần dưới) ====
-- Không đọc được qua API REST tự sinh của Supabase: chỉ backend (chủ bảng) đọc ghi. Cùng cách với V48, V64, V65.
ALTER TABLE push_tokens ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE push_tokens FROM PUBLIC;
DO $$
DECLARE
    r text;
BEGIN
    FOREACH r IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
            EXECUTE format('REVOKE ALL ON TABLE push_tokens FROM %I', r);
        END IF;
    END LOOP;
END
$$;
