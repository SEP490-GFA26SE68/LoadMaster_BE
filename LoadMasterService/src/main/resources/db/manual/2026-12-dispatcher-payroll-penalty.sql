-- SỬA TAY MỘT LẦN trên Supabase SQL Editor — KHÔNG phải Flyway (Flyway chỉ quét db/migration).
-- Khớp db/migration/V67__dispatcher_payroll_penalty.sql. Chạy lại được: cột/ràng buộc đã có thì bỏ qua.
--
-- Việc: thêm tiền phạt từng điều phối viên, từng tháng trên dispatcher_payrolls.
--   penalty_vnd  NUMERIC(15,0) NOT NULL DEFAULT 0
--   penalty_note VARCHAR(200)  NULL khi không phạt
-- Dòng lương cũ coi như không bị phạt (0, không lý do).
-- Có phạt thì bắt buộc lý do không rỗng (tối đa 200 ký tự).
--
-- Nếu backend Flyway V67 đã chạy trên DB này rồi, script này không đổi gì.

ALTER TABLE dispatcher_payrolls ADD COLUMN IF NOT EXISTS penalty_vnd NUMERIC(15, 0) NOT NULL DEFAULT 0;
ALTER TABLE dispatcher_payrolls ADD COLUMN IF NOT EXISTS penalty_note VARCHAR(200);

ALTER TABLE dispatcher_payrolls DROP CONSTRAINT IF EXISTS chk_dispatcher_payrolls_penalty;
ALTER TABLE dispatcher_payrolls ADD CONSTRAINT chk_dispatcher_payrolls_penalty CHECK (
    (penalty_vnd = 0 AND penalty_note IS NULL)
    OR (penalty_vnd > 0 AND penalty_note IS NOT NULL AND length(btrim(penalty_note)) > 0)
);

-- Kiểm tra sau khi chạy:
SELECT column_name, data_type, is_nullable, column_default
FROM information_schema.columns
WHERE table_name = 'dispatcher_payrolls'
  AND column_name IN ('penalty_vnd', 'penalty_note')
ORDER BY column_name;
