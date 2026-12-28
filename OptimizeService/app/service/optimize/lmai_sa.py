"""
Chuỗi SA của gói PRO trên bộ dựng lmai (Review 3, KE-HOACH-CODE-LAI-REVIEW3 mục 9): MỘT chuỗi `sa.anneal` mỗi job theo
khoá so sánh của `r3_plan`, tối đa R3_PRO_SEARCH_SEC. Việc thật ở `review3_plans.run_chain`; module này giữ chỗ gọi (và chỗ
test thay `run_review3_chain`).
"""
from __future__ import annotations

from typing import Optional

from app.config.settings import settings


def run_review3_chain(problem, client, built, deadline: float, max_evals: Optional[int] = None, on_search=None):
    """MỘT chuỗi SA mỗi job theo khoá so sánh của `r3_plan`, tối đa R3_PRO_SEARCH_SEC và không quá `deadline` (trừ phần
    giữ cho bước kiểm và bước dồn nén sau chuỗi); mọi phương án gặp trên đường vào bộ giữ phương án. Xem
    `review3_plans.run_chain`."""
    from app.service.optimize.review3_plans import run_chain

    return run_chain(problem, client, built, deadline, "sa", max_evals=max_evals,
                     new_core=settings.PACKING_LOI_MOI, on_search=on_search)
