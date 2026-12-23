-- XEM TRƯỚC (chỉ đọc) cho db/migration/V79__package_packaging_kind.sql. Không ghi gì, chạy bao nhiêu lần cũng được.
-- Chạy được cả TRƯỚC lẫn SAU V79 (không đọc cột mới).
--
-- V79 thêm packages.packaging_kind (cho phép trống) và ràng buộc chk_packages_packaging_kind. Dòng cũ để trống: web vẽ kiện
-- như trước, nên không có dòng nào phải điền.

-- 0. Cột mới đã có chưa (trước V79: không dòng nào; sau V79: một dòng, character varying 20, YES).
SELECT table_name, column_name, data_type, character_maximum_length, is_nullable
FROM information_schema.columns
WHERE table_schema = current_schema()
  AND table_name = 'packages'
  AND column_name = 'packaging_kind';

-- 1. Ràng buộc kiểm giá trị đã có chưa (trước V79: không dòng nào).
SELECT c.conname, pg_get_constraintdef(c.oid) AS definition
FROM pg_constraint c
WHERE c.conrelid = 'packages'::regclass
  AND c.conname = 'chk_packages_packaging_kind';

-- 2. Số kiện, theo công ty. Mọi dòng sẽ có packaging_kind trống sau V79.
SELECT company_id, count(*) AS so_kien
FROM packages
GROUP BY company_id
ORDER BY company_id;

SELECT count(*) AS tong_kien
FROM packages;
