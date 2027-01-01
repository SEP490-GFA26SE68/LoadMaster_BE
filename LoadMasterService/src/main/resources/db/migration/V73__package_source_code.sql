-- Mã kiện gốc lúc tạo/nhập (source_package_code): nhóm kiện đồng loại để sửa thông số một lần.
-- Kiện lẻ giữ đúng package_code. Hậu tố máy sinh khi quantity > 1 là base-%03d (ít nhất 3 chữ số).
-- Không cắt hậu tố 2 chữ số kiểu HK-DNG-2609-06.

ALTER TABLE packages
    ADD COLUMN IF NOT EXISTS source_package_code VARCHAR(100);

UPDATE packages
SET source_package_code = package_code
WHERE source_package_code IS NULL
  AND package_code IS NOT NULL;

UPDATE packages
SET source_package_code = regexp_replace(package_code, '-[0-9]{3,}$', '')
WHERE package_code ~ '.+-[0-9]{3,}$';

CREATE INDEX IF NOT EXISTS idx_packages_company_source_code
    ON packages (company_id, source_package_code);
