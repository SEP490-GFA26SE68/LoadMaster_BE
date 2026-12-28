-- Bao bì của kiện (packages.packaging_kind): khai tuỳ chọn ở form kiện, để khung 3D của web vẽ đúng mặt kiện
-- (carton, thùng gỗ, pallet, thùng xốp, bao mềm). Bộ tối ưu không đọc cột này.
-- Chỉ THÊM cột (cho phép trống) và một ràng buộc kiểm giá trị, không đổi cột cũ, không sửa dữ liệu: dòng cũ để trống.
-- Chạy lại an toàn.
-- Chạy tay trên DB dùng chung: sao lưu, chạy db/manual/2026-12-bao-bi-kien-preview.sql, chạy file này, kiểm lại bằng chính
-- file xem trước, rồi mới deploy LoadMasterService (ddl-auto: validate đòi cột này, thiếu cột thì máy chủ không khởi động).
-- Giá trị: CARTON_3PLY, CARTON_5PLY, WOOD_CRATE, PALLET, FOAM_BOX, SOFT_BAG.
ALTER TABLE packages
    ADD COLUMN IF NOT EXISTS packaging_kind VARCHAR(20);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_packages_packaging_kind') THEN
        ALTER TABLE packages ADD CONSTRAINT chk_packages_packaging_kind
            CHECK (packaging_kind IS NULL OR packaging_kind IN
                ('CARTON_3PLY', 'CARTON_5PLY', 'WOOD_CRATE', 'PALLET', 'FOAM_BOX', 'SOFT_BAG'));
    END IF;
END $$;
