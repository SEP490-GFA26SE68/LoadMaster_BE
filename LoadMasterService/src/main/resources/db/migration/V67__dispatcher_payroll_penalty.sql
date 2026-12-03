-- Tiền phạt trong lương điều phối: quản lý công ty nhập tay cho TỪNG điều phối viên, từng tháng (giống V60 tài xế).
-- Tổng lương = lương cứng + tăng ca + thưởng KPI - tiền phạt; không bao giờ âm.
-- Có phạt thì bắt buộc ghi lý do (tối đa 200 ký tự).

ALTER TABLE dispatcher_payrolls ADD COLUMN IF NOT EXISTS penalty_vnd NUMERIC(15, 0) NOT NULL DEFAULT 0;
ALTER TABLE dispatcher_payrolls ADD COLUMN IF NOT EXISTS penalty_note VARCHAR(200);

ALTER TABLE dispatcher_payrolls DROP CONSTRAINT IF EXISTS chk_dispatcher_payrolls_penalty;
ALTER TABLE dispatcher_payrolls ADD CONSTRAINT chk_dispatcher_payrolls_penalty CHECK (
    (penalty_vnd = 0 AND penalty_note IS NULL)
    OR (penalty_vnd > 0 AND penalty_note IS NOT NULL AND length(btrim(penalty_note)) > 0)
);
