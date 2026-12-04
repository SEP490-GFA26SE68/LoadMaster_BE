"""
Hạt giống của từng chuỗi tìm kiếm trong một lần chạy (SA lmai, Lumo Ultimate, lượt lấy mẫu Lumo-R1).

Lần chạy thường: job không có seed (`problem.seed` là None) → chuỗi thứ i nhận i + 1, như trước đây — kết quả của
lần chạy thường không đổi. "Chạy lại tối ưu": Java sinh một seed ngẫu nhiên cho job → mỗi chuỗi nhận một hạt giống
tất định từ (seed của job, vị trí chuỗi), khác nhau giữa các seed khác nhau, nên lần chạy lại đi theo đường tìm kiếm
khác lần trước. Cùng seed thì cùng hạt giống, kể cả khi các chuỗi chạy song song ở tiến trình phụ (parallel_pool).
"""
from __future__ import annotations

from typing import Optional

# Khoảng cách giữa hai seed của job: đủ lớn để chuỗi của hai seed liền nhau không trùng (mỗi lần chạy < 1.000 chuỗi).
SEED_STRIDE = 1_000


def chain_seed(problem_seed: Optional[int], index: int) -> int:
    """Hạt giống của chuỗi thứ `index` (0, 1, 2…). `problem_seed` None → index + 1 (như cũ); có → luôn không âm."""
    if problem_seed is None:
        return index + 1
    return abs(int(problem_seed)) * SEED_STRIDE + index + 1
