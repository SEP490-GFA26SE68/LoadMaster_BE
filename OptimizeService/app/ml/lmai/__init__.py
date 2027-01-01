# Chép từ LoadMaster_AI/lmai/__init__.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""
Bản chép gói `lmai` của dự án LoadMaster_AI (E:/SEP490/LoadMaster_AI, thư mục lmai/) — chỉ các mô-đun OptimizeService
chạy trên đường Review 3: problem, state, validate, packer, result, env, generator, heuristics, teacher (bộ dựng M9);
sa, lumo_ultimate, u_lns, u_search (một chuỗi tìm kiếm mỗi job); r3_plan, r3_compact, rb_r3 (so sánh, dồn nén, bài thử);
deadline, load_order, seed_guard; zones, plan_score, profiles + plan_profiles.json còn chép vì các mô-đun trên import
chúng (đường trước Review 3 của lmai), service không dùng điểm J hay vùng điểm giao. Không có phần huấn luyện chạy
trong service; không huấn luyện mô hình ở đây. Cần numpy, không cần torch.
"""
