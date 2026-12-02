-- Bằng chứng giao hàng của một điểm giao: ảnh và chữ ký người nhận do tài xế chụp trên app. Không bắt buộc để hoàn tất điểm.
-- Backend chỉ đọc ghi hai bảng này bằng JDBC (không có entity) và tự ẩn tính năng khi chưa có bảng, nên chạy file này
-- trước hay sau khi triển khai bản mới đều không làm hỏng endpoint nào của tài xế.
-- Kiểu thời gian viết TIMESTAMP WITH TIME ZONE (cùng kiểu với TIMESTAMPTZ): test chạy chính file này trên H2.

-- Mỗi điểm giao tối đa một bản; gửi lại thì thay cả bản. Xoá điểm giao thì bằng chứng của nó mất theo (ảnh và chữ ký là dữ
-- liệu cá nhân của người nhận, không để lại mồ côi).
CREATE TABLE IF NOT EXISTS delivery_proofs (
    id             BIGSERIAL                PRIMARY KEY,
    company_id     BIGINT                   NOT NULL,
    trip_id        BIGINT                   NOT NULL,
    stop_id        BIGINT                   NOT NULL UNIQUE REFERENCES delivery_stops (id) ON DELETE CASCADE,
    recipient_name VARCHAR(120)             NULL,
    captured_by    BIGINT                   NOT NULL,
    captured_name  VARCHAR(255)             NULL,          -- tên tài xế chụp lúc gửi
    captured_at    TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_delivery_proofs_trip ON delivery_proofs (trip_id);

CREATE TABLE IF NOT EXISTS delivery_proof_files (
    id           BIGSERIAL   PRIMARY KEY,
    proof_id     BIGINT      NOT NULL REFERENCES delivery_proofs (id) ON DELETE CASCADE,
    kind         VARCHAR(10) NOT NULL,                      -- PHOTO | SIGNATURE
    sort_order   INT         NOT NULL,
    content_type VARCHAR(20) NOT NULL,                      -- image/jpeg | image/png
    size_bytes   INT         NOT NULL,
    content      BYTEA       NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_delivery_proof_files_proof ON delivery_proof_files (proof_id);

-- ==== Chỉ PostgreSQL (test H2 bỏ phần dưới) ====
-- Ảnh và chữ ký không đọc được qua API REST tự sinh của Supabase: chỉ backend (chủ bảng) đọc ghi. Cùng cách với V48.
ALTER TABLE delivery_proofs ENABLE ROW LEVEL SECURITY;
ALTER TABLE delivery_proof_files ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE delivery_proofs, delivery_proof_files FROM PUBLIC;
REVOKE ALL ON SEQUENCE delivery_proofs_id_seq, delivery_proof_files_id_seq FROM PUBLIC;
DO $$
DECLARE
    r text;
BEGIN
    FOREACH r IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
            EXECUTE format('REVOKE ALL ON TABLE delivery_proofs, delivery_proof_files FROM %I', r);
            EXECUTE format('REVOKE ALL ON SEQUENCE delivery_proofs_id_seq, delivery_proof_files_id_seq FROM %I', r);
        END IF;
    END LOOP;
END
$$;
