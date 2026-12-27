from sqlalchemy import Column, Integer, BigInteger, String, ForeignKey, Numeric, Boolean, JSON
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import relationship

from app.config.database import Base


class LoadPlan(Base):
    __tablename__ = "load_plans"

    id = Column(Integer().with_variant(BigInteger, "postgresql"), primary_key=True, autoincrement=True)
    job_id = Column(Integer().with_variant(BigInteger, "postgresql"), ForeignKey("optimization_jobs.id"), nullable=False)
    plan_name = Column(String(100), nullable=True)
    packed_items_count = Column(Integer, nullable=True, default=0)
    volume_utilization = Column(Numeric(7, 4), nullable=True)
    weight_utilization = Column(Numeric(7, 4), nullable=True)
    stale = Column("is_stale", Boolean, nullable=True, default=False)
    approved = Column("is_approved", Boolean, default=False)
    approved_by_id = Column("approved_by", Integer().with_variant(BigInteger, "postgresql"), nullable=True)
    cog_x = Column(Numeric(10, 3), nullable=True)
    cog_y = Column(Numeric(10, 3), nullable=True)
    cog_z = Column(Numeric(10, 3), nullable=True)
    front_axle_load = Column(Numeric(10, 2), nullable=True)
    rear_axle_load = Column(Numeric(10, 2), nullable=True)
    # Cột của phương án trước Review 3: giữ trong bảng, không ghi không đọc.
    rehandling_count = Column(Integer, nullable=True)
    # Phương án ứng viên của job: tên phương án (GON_NHAT | GOM_DIEM_GIAO | VUNG_NHAT; phương án cũ giữ mục tiêu cũ) và
    # nhãn theo thứ tự (A | B | C). Phương án của lần chạy lại để trống.
    objective = Column(String(30), nullable=True)
    candidate_label = Column(String(1), nullable=True)
    # Thuật toán đã thật sự sinh ra phương án (EP_DBLF | GA | SA | SA_V2 | EP_LUMO_R1_1 | LUMO_R1 | LUMO_R1_1 |
    # LUMO_ULTIMATE | LUMO_ULTIMATE_V2 | LUMO_R2).
    # Khác optimization_jobs.algorithm_name (hạng của gói). Phương án cũ / engine ngoài để trống.
    algorithm_name = Column(String(60), nullable=True)
    # Chỉ số của phương án Review 3: {schema: "r3", plan_name, complete, plan_metrics, unfit} — tên cột giữ từ V57.
    # JSON không có schema "r3" là của phương án cũ, không đọc.
    plan_score = Column(JSON().with_variant(JSONB(), "postgresql"), nullable=True)
    # Hai cột của phương án trước Review 3 (V57): giữ trong bảng, không ghi không đọc.
    candidate_profile = Column(String(20), nullable=True)
    duplicate_of = Column(String(1), nullable=True)

    job = relationship("OptimizationJob")
    placements = relationship("PackagePlacement", back_populates="load_plan", cascade="all, delete-orphan")
    unplaced = relationship("UnplacedPackage", back_populates="load_plan", cascade="all, delete-orphan")
