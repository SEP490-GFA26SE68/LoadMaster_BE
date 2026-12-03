-- Tiền phạt trong lương kho: quản lý công ty nhập tay cho TỪNG nhân viên kho, từng tháng (giống V60 tài xế, V67 điều phối).
-- Tổng lương = lương cứng + tiền theo kg đã xếp + thưởng KPI - tiền phạt; không bao giờ âm.
-- Có phạt thì bắt buộc ghi lý do (tối đa 200 ký tự).

ALTER TABLE warehouse_payrolls ADD COLUMN IF NOT EXISTS penalty_vnd NUMERIC(15, 0) NOT NULL DEFAULT 0;
ALTER TABLE warehouse_payrolls ADD COLUMN IF NOT EXISTS penalty_note VARCHAR(200);

ALTER TABLE warehouse_payrolls DROP CONSTRAINT IF EXISTS chk_warehouse_payrolls_penalty;
ALTER TABLE warehouse_payrolls ADD CONSTRAINT chk_warehouse_payrolls_penalty CHECK (
    (penalty_vnd = 0 AND penalty_note IS NULL)
    OR (penalty_vnd > 0 AND penalty_note IS NOT NULL AND length(btrim(penalty_note)) > 0)
);
