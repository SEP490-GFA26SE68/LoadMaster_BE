-- Mô tả thuật toán trong subscription_plans.features còn ghi GA (đã gỡ khỏi gói đang bán từ 26/11/2026, D2) và thiếu
-- Heuristic-4 / Lumo Ultimate. Sửa theo thuật toán dịch vụ tối ưu thật sự chạy (algorithm_tier_service.plan_algorithms_for):
--   BASIC    = EP-DBLF + Heuristic-4 (bộ dựng M9)
--   PRO      = + SA theo 3 hồ sơ A / B / C
--   ULTIMATE = + AI Lumo Ultimate; SA và Lumo-R1 / R1.1 chỉ chạy dự phòng khi Lumo Ultimate không chạy được.
-- Chỉ thay đúng dòng mô tả thuật toán cũ (replace theo chuỗi), các dòng khác của features giữ nguyên; gói đã được sửa tay
-- (không còn chuỗi cũ) thì không đổi. Chạy lại nhiều lần vẫn cho cùng kết quả. Trợ lý Lumo đọc features khi trả lời về gói.

UPDATE subscription_plans
SET features = replace(features, '"Tối ưu xếp hàng 3D cơ bản (EP-DBLF)"', '"Tối ưu xếp hàng 3D cơ bản (EP-DBLF + Heuristic-4)"')
WHERE plan_code = 'BASIC_MONTHLY' AND features LIKE '%"Tối ưu xếp hàng 3D cơ bản (EP-DBLF)"%';

UPDATE subscription_plans
SET features = replace(features, '"Tối ưu 3D nâng cao (EP-DBLF + Genetic Algorithm)"',
                       '"Tối ưu 3D nâng cao (EP-DBLF + Heuristic-4 + SA theo 3 hồ sơ)"')
WHERE plan_code = 'PRO_MONTHLY' AND features LIKE '%"Tối ưu 3D nâng cao (EP-DBLF + Genetic Algorithm)"%';

UPDATE subscription_plans
SET features = replace(features, '"Toàn bộ 3 thuật toán + AI Heuristic (EP-DBLF + GA + AI)"',
                       '"Tối ưu 3D với AI Lumo Ultimate (EP-DBLF + Heuristic-4 + Lumo Ultimate; dự phòng SA, Lumo-R1, R1.1)"')
WHERE plan_code = 'ULTIMATE_MONTHLY' AND features LIKE '%"Toàn bộ 3 thuật toán + AI Heuristic (EP-DBLF + GA + AI)"%';
