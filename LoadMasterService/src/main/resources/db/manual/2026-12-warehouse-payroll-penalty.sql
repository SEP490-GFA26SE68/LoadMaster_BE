-- SỬA TAY MỘT LẦN trên Supabase SQL Editor — khớp db/migration/V68__warehouse_payroll_penalty.sql. Chạy lại được.

ALTER TABLE warehouse_payrolls ADD COLUMN IF NOT EXISTS penalty_vnd NUMERIC(15, 0) NOT NULL DEFAULT 0;
ALTER TABLE warehouse_payrolls ADD COLUMN IF NOT EXISTS penalty_note VARCHAR(200);

ALTER TABLE warehouse_payrolls DROP CONSTRAINT IF EXISTS chk_warehouse_payrolls_penalty;
ALTER TABLE warehouse_payrolls ADD CONSTRAINT chk_warehouse_payrolls_penalty CHECK (
    (penalty_vnd = 0 AND penalty_note IS NULL)
    OR (penalty_vnd > 0 AND penalty_note IS NOT NULL AND length(btrim(penalty_note)) > 0)
);

SELECT column_name, data_type, is_nullable, column_default
FROM information_schema.columns
WHERE table_name = 'warehouse_payrolls'
  AND column_name IN ('penalty_vnd', 'penalty_note')
ORDER BY column_name;
