from typing import List, Optional

from pydantic import BaseModel, Field


class VehicleSuggestionRequest(BaseModel):
    """Gợi ý xe, lớp 2 (Review 3 giai đoạn 5, _fix/r3/gd5/thiet-ke.md mục 3.1). Đúng một trong `trip_id` /
    `requirement_ids` (thứ tự = thứ tự giao). `vehicle_ids`: các xe đã qua lớp 1 ở Java."""
    company_id: int = Field(gt=0)
    trip_id: Optional[int] = Field(default=None, gt=0)
    requirement_ids: Optional[List[int]] = None
    vehicle_ids: List[int] = Field(min_length=1, max_length=200)
    # Vắng = settings.R3_SUGGEST_BUDGET_SEC.
    time_budget_sec: Optional[float] = Field(default=None, gt=0, le=60)
    # Mã thuật toán của gói công ty, như job (EP_DBLF | EP_DBLF_GA | EP_DBLF_GA_AI). Vắng hoặc lạ = BASIC.
    algorithm_name: Optional[str] = None
