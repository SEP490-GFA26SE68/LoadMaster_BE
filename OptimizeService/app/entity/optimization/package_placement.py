from sqlalchemy import Column, Integer, BigInteger, ForeignKey, Numeric, Boolean, JSON
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import relationship

from app.config.database import Base


class PackagePlacement(Base):
    __tablename__ = "package_placements"

    id = Column(Integer().with_variant(BigInteger, "postgresql"), primary_key=True, autoincrement=True)
    load_plan_id = Column(Integer().with_variant(BigInteger, "postgresql"), ForeignKey("load_plans.id"), nullable=False)
    package_id = Column(Integer().with_variant(BigInteger, "postgresql"), ForeignKey("packages.id"), nullable=True)
    pos_x = Column(Numeric(10, 2), nullable=True)
    pos_y = Column(Numeric(10, 2), nullable=True)
    pos_z = Column(Numeric(10, 2), nullable=True)
    packed_length = Column(Numeric(10, 2), nullable=True)
    packed_width = Column(Numeric(10, 2), nullable=True)
    packed_height = Column(Numeric(10, 2), nullable=True)
    rotation_type = Column(Integer, nullable=True, default=0)
    step_sequence = Column(Integer, nullable=True, default=1)
    pinned = Column(Boolean, default=False)
    # Điểm giao của kiện (tên cột giữ từ trước Review 3).
    stop_zone_id = Column(Integer().with_variant(BigInteger, "postgresql"), ForeignKey("delivery_stops.id"), nullable=True)
    # Lý do đặt + số đo của chỗ đặt (V57; trống ở phương án cũ và bản chỉnh tay).
    reason_codes = Column(JSON().with_variant(JSONB(), "postgresql"), nullable=True)
    stack_pressure_kg_m2 = Column(Numeric(16, 3), nullable=True)
    top_load_capacity_kg_m2 = Column(Numeric(16, 3), nullable=True)
    support_ratio = Column(Numeric(5, 4), nullable=True)
    distance_to_door_cm = Column(Numeric(10, 3), nullable=True)

    load_plan = relationship("LoadPlan", back_populates="placements")
    cargo_package = relationship("CargoPackage")
