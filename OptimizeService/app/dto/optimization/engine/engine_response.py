from __future__ import annotations

from typing import Optional, List, Union
from uuid import UUID
from pydantic import BaseModel, Field, model_serializer
from app.dto.optimization.engine.rotation_contract import RotationCode


class PlacementData(BaseModel):
    """Vị trí và hướng xoay của một kiện hàng được xếp thành công."""
    package_id: Union[UUID, str]
    x: float
    y: float
    z: float
    packed_l: float
    packed_w: float
    packed_h: float
    rotation_type: RotationCode = 0
    step_sequence: int = 1
    stop_zone_id: Optional[Union[UUID, str, int]] = None
    # Kiện đã ghim: giữ nguyên vị trí và hướng của phương án trước.
    pinned: bool = False
    # Lý do đặt + số đo của chỗ đặt (spec 7.3; chỉ điền khi PLAN_SCORE_J bật). Suy từ phương án cuối, không phải
    # nhật ký của bộ giải: mã vùng, nằm sàn / chịu tải, kiện bắt buộc, kiện ghim.
    reason_codes: Optional[List[str]] = None
    stack_pressure_kg_m2: Optional[float] = None       # pⱼ: áp lực trên mặt trên (H7); 0 khi không có gì đè
    top_load_capacity_kg_m2: Optional[float] = None    # σⱼ dùng khi kiểm H7 (trống = không nhận tải)
    support_ratio: Optional[float] = None              # diện tích đáy được đỡ / diện tích đáy (H8); 1 trên sàn
    distance_to_door_cm: Optional[float] = None        # L − (x + l)


class UnplacedData(BaseModel):
    """Kiện hàng không thể xếp kèm lý do."""
    package_id: Union[UUID, str]
    reason: str
    violated_constraints: List[str] = Field(default_factory=list)


class MetricsData(BaseModel):
    """Các chỉ số hiệu quả xếp hàng và thời gian tính toán."""
    volume_utilization: float = 0.0
    weight_utilization: float = 0.0
    packed_count: int = 0
    computation_ms: int = 0
    cog_x: Optional[float] = None
    cog_y: Optional[float] = None
    cog_z: Optional[float] = None
    front_axle_load: Optional[float] = None
    rear_axle_load: Optional[float] = None
    rehandling_count: int = 0


class PlanScoreComponentData(BaseModel):
    """Một dòng của bảng phân rã J: Vₖ, wₖ và đóng góp −100·wₖ·Vₖ."""
    code: str
    name: str
    value: float
    weight: float
    contribution: float
    computed: bool = True  # False: "không tính" (S3 khi xe thiếu dữ liệu trục; S7, S8 chưa làm)


class PlanScoreData(BaseModel):
    """Điểm J của phương án theo một hồ sơ ưu tiên (spec mục 6), kèm phân rã."""
    profile: str
    profile_name: str
    assumed_weights: bool = True  # True = trọng số còn là số giả định; file hồ sơ ghi `assumed` (chốt 26/11/2026: false)
    j: float
    u_vol: float
    u_n: float
    w_vol: float
    w_n: float
    components: List[PlanScoreComponentData] = Field(default_factory=list)
    # Phương án thay thế (candidate_plans.pick_candidates_by_j): cách xếp tốt nhất theo hồ sơ này đã thuộc một nhãn đứng
    # trước, nên nhãn này lấy cách tốt nhất kế tiếp. `best_label` = nhãn đang giữ cách tốt nhất, `best_j` = J của cách đó
    # theo hồ sơ này (≥ j). Trống khi phương án là cách tốt nhất của chính hồ sơ.
    best_label: Optional[str] = None
    best_j: Optional[float] = None


def _drop_absent(data: dict, fields: tuple[str, ...]) -> dict:
    """Bỏ khỏi JSON các trường Review 3 đang trống: cờ PACKING_REVIEW3 tắt thì JSON y hệt bản trước."""
    for name in fields:
        if name in data and data[name] is None:
            del data[name]
    return data


class R3StopMetricsData(BaseModel):
    """Chỉ số của một điểm giao trong phương án (Review 3 mục 9). cm, kg."""
    stop_index: int
    package_count: int
    volume_cm3: float
    weight_kg: float
    x_start_cm: float                    # đoạn thùng điểm giao chiếm theo X (vách trước = 0)
    x_end_cm: float
    farthest_from_door_cm: float         # khoảng cách xa nhất từ cửa tới một kiện của điểm này = L − x_start
    unload_order: Optional[List[str]] = None   # mã kiện theo thứ tự dỡ (trống khi phương án không dỡ được)


class R3PackageTypeMetricsData(BaseModel):
    """Chỉ số của một loại kiện trong phương án. `package_type_id` trống = kiện chưa gắn loại."""
    package_type_id: Optional[str] = None
    package_count: int
    on_floor_count: int
    upper_count: int
    max_top_load_kg: float               # tải đè lớn nhất lên một kiện của loại này
    top_load_limit_kg: Optional[float] = None   # giới hạn tải trên của kiện đó; trống = không giới hạn
    max_load_ratio: Optional[float] = None      # tải đè / giới hạn lớn nhất; trống = không giới hạn
    min_support_ratio: float             # tỉ lệ đỡ đáy thấp nhất (1 = nằm sàn)


class R3ReferenceData(BaseModel):
    """Số tham khảo (không chặn, không chọn phương án): chỉ có khi xe khai đủ trục, không thì mọi giá trị trống."""
    cog_x_cm: Optional[float] = None
    cog_y_cm: Optional[float] = None
    cog_z_cm: Optional[float] = None
    front_axle_kg: Optional[float] = None
    rear_axle_kg: Optional[float] = None


class R3LoosePackageData(BaseModel):
    """Kiện dễ đổ hoặc dễ trượt. Tình huống: BRAKING (xe phanh) | CORNERING (vào cua)."""
    package_id: str
    tips_when: List[str] = Field(default_factory=list)
    slides_when: List[str] = Field(default_factory=list)


class R3RestraintData(BaseModel):
    """Cảnh báo kiện dễ đổ / dễ trượt (`r3_restraint`, chốt 22/12/2026): không chặn phương án. Kèm các số đã dùng để màn
    hình ghi rõ hệ số ma sát là giả định."""
    loose_count: int                     # số kiện có ít nhất một tình huống dễ đổ hoặc dễ trượt
    tip_count: int
    slide_count: int
    packages: List[R3LoosePackageData] = Field(default_factory=list)   # chỉ các kiện có cảnh báo
    braking_g: float
    cornering_g: float
    friction: float
    max_gap_cm: float
    friction_assumed: bool = True


class R3PlanMetricsData(BaseModel):
    """Chỉ số trả ra cùng mỗi phương án dưới Review 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 9), từ `r3_plan.plan_metrics`."""
    used_length_cm: float                # chiều dài thùng đã dùng (mép phía cửa của kiện xa vách trước nhất)
    used_length_ratio: float
    volume_fill: float                   # thể tích kiện / thể tích thùng (0–1)
    weight_fill: Optional[float] = None  # khối lượng / tải trọng (0–1); trống khi xe không khai tải trọng
    packed_count: int
    total_count: int
    stop_overlap_cm: float               # Gom theo điểm giao: tổng chồng đoạn thùng của hai điểm giao kề nhau
    weight_height_kgcm: float            # Vững nhất: Σ khối lượng × độ cao đáy
    min_support_ratio: float
    stops: List[R3StopMetricsData] = Field(default_factory=list)
    package_types: List[R3PackageTypeMetricsData] = Field(default_factory=list)
    restraint: Optional[R3RestraintData] = None   # trống ở phương án lưu trước 22/12/2026
    reference: R3ReferenceData = Field(default_factory=R3ReferenceData)


class R3UnfitReasonData(BaseModel):
    code: str                            # TOTAL_WEIGHT_EXCEEDS_PAYLOAD | TOTAL_VOLUME_EXCEEDS_CARGO_SPACE |
    package_ids: List[str] = Field(default_factory=list)   # PACKAGE_EXCEEDS_CARGO_SPACE | PACKAGE_CANNOT_PASS_DOOR


class R3UnfitData(BaseModel):
    """Khi phương án không xếp đủ kiện (Review 3 mục 9):
    `kind` CANNOT_FIT = chắc chắn không vừa (kèm `reasons`); NOT_FOUND_IN_TIME = chưa tìm ra trong thời gian cho phép."""
    kind: str
    reasons: List[R3UnfitReasonData] = Field(default_factory=list)
    unplaced_package_ids: List[str] = Field(default_factory=list)


R3_RESULT_FIELDS = ("plan_name", "plan_metrics", "unfit")
R3_CANDIDATE_FIELDS = ("plan_name", "complete")


class EngineOptimizationResponse(BaseModel):
    """Kết quả trả về từ Optimization Engine."""
    placements: List[PlacementData] = Field(default_factory=list)
    unplaced: List[UnplacedData] = Field(default_factory=list)
    metrics: MetricsData = Field(default_factory=MetricsData)
    # Ba phương án ứng viên của một job (A · B · C), chỉ bộ giải nội bộ điền.
    # Không đưa ra JSON: lần chạy lại và engine ngoài vẫn là một kết quả.
    candidates: List["CandidatePlanData"] = Field(default_factory=list, exclude=True)
    # Thuật toán đã sinh ra cách xếp này (mã của PlanAlgorithm: EP_DBLF, GA, SA, EP_LUMO_R1_1,
    # LUMO_R1, LUMO_R1_1, LUMO_R2). Engine ngoài không điền thì để trống.
    algorithm_name: Optional[str] = None
    # Các thuật toán job đã chạy (kể cả cách không được chọn); chỉ để ghi log, không đưa ra JSON.
    algorithms_tried: List[str] = Field(default_factory=list, exclude=True)
    # Điểm J + phân rã theo hồ sơ của phương án (M6, cờ PLAN_SCORE_J); tắt cờ thì để trống.
    plan_score: Optional[PlanScoreData] = None
    # Review 3 (cờ PACKING_REVIEW3, mục 9). Trống thì không có trong JSON (cờ tắt: JSON y hệt trước).
    # Tên phương án: GON_NHAT (Gọn nhất, mặc định) | GOM_DIEM_GIAO (Gom theo điểm giao) | VUNG_NHAT (Vững nhất).
    plan_name: Optional[str] = None
    plan_metrics: Optional[R3PlanMetricsData] = None
    # Chỉ khi phương án thiếu kiện: chắc chắn không vừa / chưa tìm ra trong thời gian cho phép.
    unfit: Optional[R3UnfitData] = None

    @model_serializer(mode="wrap")
    def _serialize(self, handler):
        return _drop_absent(handler(self), R3_RESULT_FIELDS)


class CandidatePlanData(BaseModel):
    """Một phương án ứng viên: nhãn (A | B | C), mục tiêu và kết quả xếp."""
    label: str
    objective: str
    result: EngineOptimizationResponse
    # Cờ PLAN_SCORE_J: hồ sơ đã chọn phương án này (A | B | C) và nhãn trước đó đã chọn trùng phương án (vd "A").
    profile: Optional[str] = None
    duplicate_of: Optional[str] = None
    # Review 3: tên phương án (như result.plan_name) và có đủ kiện hay không. Nhãn A / B / C giữ làm nhãn vị trí.
    plan_name: Optional[str] = None
    complete: Optional[bool] = None

    @model_serializer(mode="wrap")
    def _serialize(self, handler):
        return _drop_absent(handler(self), R3_CANDIDATE_FIELDS)


EngineOptimizationResponse.model_rebuild()


# Alias cho phép sử dụng cả 2 tên gọi OptimizationResult và EngineOptimizationResponse
OptimizationResult = EngineOptimizationResponse
