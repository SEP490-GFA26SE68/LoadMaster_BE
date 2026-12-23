# Chép từ LoadMaster_AI/lmai/problem.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Dữ liệu bài toán, cùng định dạng ProblemRequest / EngineOptimizationResponse của OptimizeService.

Quy ước (giống OptimizeService):
- Đơn vị cm, kg.
- X = 0 ở vách trước thùng (sau cabin), X tăng dần về cửa sau (X = inner_l).
- Y theo chiều rộng, Z theo chiều cao.
- stop_index nhỏ hơn = giao trước → nằm gần cửa.
- rotation_type 0..5 = LWH, WLH, LHW, WHL, HLW, HWL (kích thước sau xoay = packed_l, packed_w, packed_h).

Luật ràng buộc theo từng bài (`Problem.physics_v2`), như cờ PHYSICS_RULES_V2 của backend (M4, PR #123):
- False (mặc định, luật cũ): HC-07 tải chồng kg, HC-08 dễ vỡ, HC-05 ρ = 0,70, HC-11 trọng tâm dọc + ngang.
- True (luật mới, spec mục 5): H7 áp lực σ kg/m², H8 ρ theo kiện, H10 tải sàn, H11 chỉ trọng tâm ngang (r_y), H12 mã
  `LIFO_BLOCKED`, H13 `must_load`. Cách lấy σ / ρ / r_y chép đúng `ConstraintEngine.top_load_capacity`,
  `support_ratio_for`, `cog_offset_limit_y` của backend.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field, asdict
from typing import List, Optional, Tuple

# chỉ số (l, w, h) của kiện ứng với từng rotation_type
ROTATIONS = {
    0: (0, 1, 2),  # LWH
    1: (1, 0, 2),  # WLH
    2: (0, 2, 1),  # LHW
    3: (1, 2, 0),  # WHL
    4: (2, 0, 1),  # HLW
    5: (2, 1, 0),  # HWL
}
ROTATION_NAMES = {0: "LWH", 1: "WLH", 2: "LHW", 3: "WHL", 4: "HLW", 5: "HWL"}
UPRIGHT = (0, 1)
DEFAULT_SUPPORT_RATIO = 0.70   # H8: ρ khi kiện không khai (= hằng HC-05 cũ)
FRAGILE_FROM_LEVEL = 3         # Review 3: mức dễ vỡ cũ (0–5) từ đây trở lên đọc là hàng dễ vỡ


@dataclass
class Obstacle:
    """Vật cản cố định trong thùng (hốc bánh, dàn lạnh…), cm. Như `ObstacleData` của OptimizeService."""
    x: float
    y: float
    z: float
    l: float
    w: float
    h: float
    load_bearing: bool = False

    def overlaps(self, x: float, y: float, z: float, l: float, w: float, h: float) -> bool:
        """Giao dương trên cả ba trục (chạm mặt không tính) — `ConstraintEngine.obstacle_overlaps_bounds`."""
        return (min(x + l, self.x + self.l) - max(x, self.x) > 0.0
                and min(y + w, self.y + self.w) - max(y, self.y) > 0.0
                and min(z + h, self.z + self.h) - max(z, self.z) > 0.0)


@dataclass
class Vehicle:
    inner_l: float
    inner_w: float
    inner_h: float
    max_payload_kg: float
    door_w: float
    door_h: float
    front_axle_limit_kg: Optional[float] = None
    rear_axle_limit_kg: Optional[float] = None
    front_axle_x: Optional[float] = None
    rear_axle_x: Optional[float] = None
    empty_front_axle_load_kg: Optional[float] = None
    empty_rear_axle_load_kg: Optional[float] = None
    max_cog_offset_ratio: float = 0.15
    name: str = ""
    # luật mới (M3 / M4 backend): r_y (trống = max_cog_offset_ratio) và tải trọng sàn q_sàn kg/m² (trống = không kiểm)
    max_cog_offset_ratio_y: Optional[float] = None
    floor_load_capacity_kg_m2: Optional[float] = None
    # False: request không khai cửa → backend chặn mọi kiện (DOOR_CONFIG_MISSING). Hình học cửa vẫn điền bằng thùng
    # để bộ dựng không vỡ, nhưng validate.input_violations coi mọi phương án là không hợp lệ.
    door_declared: bool = True
    obstacles: List[Obstacle] = field(default_factory=list)

    @property
    def volume(self) -> float:
        return self.inner_l * self.inner_w * self.inner_h

    @property
    def door_y_min(self) -> float:
        # cửa nằm giữa chiều rộng thùng (giả định của UnloadFeasibilityValidator)
        return (self.inner_w - self.door_w) / 2.0

    @property
    def door_y_max(self) -> float:
        return self.door_y_min + self.door_w

    @property
    def cog_limit_y(self) -> float:
        """H11: r_y; trống thì dùng max_cog_offset_ratio (backend `cog_offset_limit_y`)."""
        return float(self.max_cog_offset_ratio_y if self.max_cog_offset_ratio_y is not None else self.max_cog_offset_ratio)

    @property
    def has_axles(self) -> bool:
        return None not in (self.front_axle_limit_kg, self.rear_axle_limit_kg, self.front_axle_x,
                            self.rear_axle_x, self.empty_front_axle_load_kg, self.empty_rear_axle_load_kg)

    @property
    def axles_usable(self) -> bool:
        """Đủ sáu số trục và số nào cũng có nghĩa. Review 3: khai vô lý xử lý như không khai — không có số tải trục."""
        return (self.has_axles
                and all(math.isfinite(float(x)) for x in (
                    self.front_axle_limit_kg, self.rear_axle_limit_kg, self.front_axle_x, self.rear_axle_x,
                    self.empty_front_axle_load_kg, self.empty_rear_axle_load_kg))
                and self.rear_axle_x > self.front_axle_x
                and self.front_axle_limit_kg > 0 and self.rear_axle_limit_kg > 0
                and self.empty_front_axle_load_kg >= 0 and self.empty_rear_axle_load_kg >= 0)


@dataclass
class Package:
    id: str
    l: float
    w: float
    h: float
    weight: float
    stop_index: int = 1
    allowed_rotations: List[int] = field(default_factory=lambda: [0])
    max_stack_weight_kg: Optional[float] = None  # None: Review 3 = không giới hạn (`r3_stack_limit`); đường cũ = 0
    fragile: bool = False
    rotation_allowed: bool = True
    # luật mới (M3 / M4 backend). Trống / False = như dữ liệu cũ.
    top_load_capacity_kg_m2: Optional[float] = None  # σ đã khai (kg/m²)
    min_support_ratio: Optional[float] = None        # ρ đã khai
    must_load: bool = False                          # H13
    priority: Optional[int] = None
    packing_group: Optional[str] = None
    stackable: Optional[bool] = None
    max_top_load_kg: Optional[float] = None  # cumulative received kg; excludes own weight
    max_layers: Optional[int] = None
    fragility_level: Optional[int] = None

    def __post_init__(self):
        if self.max_layers is not None and (type(self.max_layers) is not int or self.max_layers < 1):
            raise ValueError("max_layers must be a strict integer >= 1 or None")
        if self.fragility_level is not None and (type(self.fragility_level) is not int
                                                or not 0 <= self.fragility_level <= 5):
            raise ValueError("fragility_level must be a strict integer in 0..5 or None")

    @property
    def volume(self) -> float:
        return self.l * self.w * self.h

    def rotations(self) -> List[int]:
        """Các hướng xoay hợp lệ theo HC-03 của ConstraintEngine."""
        allowed = {int(r) for r in self.allowed_rotations if int(r) in ROTATIONS}
        if not self.rotation_allowed:
            allowed &= {0}
        return sorted(allowed)

    def dims(self, rot: int) -> Tuple[float, float, float]:
        d = (self.l, self.w, self.h)
        a, b, c = ROTATIONS[rot]
        return d[a], d[b], d[c]

    @property
    def stack_limit(self) -> float:
        """Tải tối đa được đặt lên kiện. Dễ vỡ hoặc chưa khai = 0."""
        if self.fragile or self.max_stack_weight_kg is None:
            return 0.0
        return max(0.0, float(self.max_stack_weight_kg))

    @property
    def r3_fragile(self) -> bool:
        """Dễ vỡ theo Review 3 (chốt 22/12/2026): chỉ còn có / không — cờ `fragile`, hoặc mức cũ 0–5 từ
        FRAGILE_FROM_LEVEL trở lên."""
        return bool(self.fragile) or (self.fragility_level or 0) >= FRAGILE_FROM_LEVEL

    @property
    def r3_stack_limit(self) -> float:
        """Tải (kg) được đặt lên kiện theo Review 3 (chốt 22/12/2026): dễ vỡ → 0; không khai → không giới hạn (inf)."""
        if self.r3_fragile:
            return 0.0
        return math.inf if self.max_stack_weight_kg is None else max(0.0, float(self.max_stack_weight_kg))

    @property
    def sigma(self) -> Optional[float]:
        """H7: σ [kg/m²] như backend `top_load_capacity`: đã khai > dễ vỡ 0 > K / A_top (A_top = l × w gốc / 10⁴) >
        None = không nhận tải nào (như HC-07 cũ khi trống; backend cảnh báo TOP_LOAD_CAPACITY_MISSING)."""
        if self.top_load_capacity_kg_m2 is not None:
            return float(self.top_load_capacity_kg_m2)
        if self.fragile:
            return 0.0
        if self.max_stack_weight_kg is not None and self.l > 0 and self.w > 0:
            return float(self.max_stack_weight_kg) / (float(self.l) * float(self.w) / 1e4)
        return None

    def support_ratio(self, physics_v2: bool) -> float:
        """H8: ρ của kiện (luật mới) hoặc 0,70 (luật cũ) — backend `support_ratio_for`."""
        if not physics_v2 or self.min_support_ratio is None:
            return DEFAULT_SUPPORT_RATIO
        return float(self.min_support_ratio)


@dataclass
class Stop:
    id: str
    sequence: int


@dataclass
class Problem:
    vehicle: Vehicle
    packages: List[Package]
    stops: List[Stop] = field(default_factory=list)
    objective: str = "MAX_VOLUME_UTIL"
    time_limit_sec: int = 60
    seed: Optional[int] = None
    source: Optional[dict] = None  # nguồn bài (vd. mã đơn BED-BPP) — chỉ để báo cáo / kiểm tra, không gửi cho service
    # Luật ràng buộc dùng để dựng / chấm bài này (= cờ PHYSICS_RULES_V2 của backend). Không gửi cho service: backend dùng
    # cờ của nó — khi so với backend phải đặt cờ backend cùng giá trị (tests/test_parity_v2.py).
    physics_v2: bool = False
    # Luật cứng Review 3 (= cờ PACKING_REVIEW3 của backend; KE-HOACH-CODE-LAI-REVIEW3 mục 7). Bật thì thắng physics_v2 ở
    # những luật nó định nghĩa lại: trọng tâm / tải trục chỉ là số tham khảo (không vào `valid`, xe không khai trục vẫn
    # xếp được), tải chồng so kg, đỡ đáy 0,70, bỏ áp lực kg/m², tải sàn, số tầng, kiện bắt buộc. Mã LIFO vẫn theo
    # physics_v2. Không gửi cho service — khi so với backend phải bật cờ backend cùng giá trị (tests/test_parity_r3.py).
    review3: bool = False
    # Kiện ghim (U7, Lumo-U): vị trí cố định, có mặt từ đầu, bộ dựng xếp phần còn lại quanh chúng. Rỗng = như cũ.
    pinned: List["Placement"] = field(default_factory=list)

    @property
    def v2_rules(self) -> bool:
        """Các luật V2 mà Review 3 định nghĩa lại (H7 áp lực, H10 tải sàn, H8 ρ theo kiện, H13 kiện bắt buộc, bỏ HC-08):
        chỉ khi physics_v2 bật và review3 tắt — như `ConstraintEngine.v2_rules()` của backend."""
        return bool(self.physics_v2) and not bool(self.review3)

    @property
    def cargo_volume(self) -> float:
        return sum(p.volume for p in self.packages)

    def stop_sequences(self) -> List[int]:
        if self.stops:
            return sorted({s.sequence for s in self.stops})
        return sorted({p.stop_index for p in self.packages})

    # ---- chuyển đổi với JSON của OptimizeService ----
    @staticmethod
    def from_request(d: dict, physics_v2: bool = False, review3: bool = False) -> "Problem":
        v = d["vehicle"]
        veh = Vehicle(**{k: v.get(k) for k in Vehicle.__dataclass_fields__
                         if k in v and k not in ("door_declared", "obstacles")})
        veh.obstacles = [Obstacle(float(o["x"]), float(o["y"]), float(o["z"]), float(o["length"]), float(o["width"]),
                                  float(o["height"]), bool(o.get("load_bearing", False)))
                         for o in (v.get("obstacles") or [])]
        if veh.door_w is None or veh.door_h is None:
            veh.door_declared = False
        if veh.door_w is None:
            veh.door_w = veh.inner_w
        if veh.door_h is None:
            veh.door_h = veh.inner_h
        if v.get("max_cog_offset_ratio") is None:
            veh.max_cog_offset_ratio = 0.15
        pkgs = [Package(id=str(p["id"]), l=float(p["l"]), w=float(p["w"]), h=float(p["h"]), weight=float(p["weight"]),
                        stop_index=int(p.get("stop_index") or 0),  # giữ nguyên như OptimizeService (mặc định 0)
                        allowed_rotations=[int(r) for r in (p.get("allowed_rotations", [0]) or [])],
                        max_layers=p.get("max_layers"),
                        fragility_level=p.get("fragility_level"),
                        stackable=p.get("stackable"), max_top_load_kg=_opt_float(p.get("max_top_load_kg")),
                        max_stack_weight_kg=p.get("max_stack_weight_kg"), fragile=bool(p.get("fragile", False)),
                        rotation_allowed=bool(p.get("rotation_allowed", True)),
                        top_load_capacity_kg_m2=_opt_float(p.get("top_load_capacity_kg_m2")),
                        min_support_ratio=_opt_float(p.get("min_support_ratio")), must_load=bool(p.get("must_load", False)),
                        priority=None if p.get("priority") is None else int(p["priority"]),
                        packing_group=None if p.get("packing_group") is None else str(p["packing_group"]))
                for p in d["packages"]]
        stops = [Stop(id=str(s["id"]), sequence=int(s["sequence"])) for s in d.get("stops", [])]
        return Problem(veh, pkgs, stops, d.get("objective", "MAX_VOLUME_UTIL"), int(d.get("time_limit_sec", 60)), d.get("seed"),
                       physics_v2=bool(physics_v2), review3=bool(review3), pinned=_pinned(d.get("pinned") or [], pkgs))

    def to_request(self) -> dict:
        v = asdict(self.vehicle)
        v.pop("name", None)
        if not v.pop("door_declared", True):
            v["door_w"] = v["door_h"] = None
        v["obstacles"] = [{"id": i + 1, "type": "OBSTACLE", "x": o.x, "y": o.y, "z": o.z, "length": o.l, "width": o.w,
                           "height": o.h, "load_bearing": o.load_bearing}
                          for i, o in enumerate(self.vehicle.obstacles)]
        return {
            "vehicle": v,
            "packages": [asdict(p) for p in self.packages],
            "stops": [asdict(s) for s in self.stops],
            "pinned": [{"package_id": p.package_id, "pos_x": p.x, "pos_y": p.y, "pos_z": p.z, "rotation_type": p.rotation_type,
                        "packed_l": p.packed_l, "packed_w": p.packed_w, "packed_h": p.packed_h} for p in self.pinned],
            "objective": self.objective,
            "time_limit_sec": self.time_limit_sec,
            "seed": self.seed,
        }


def _opt_float(x) -> Optional[float]:
    return None if x is None else float(x)


def _pinned(pins: list, pkgs: List[Package]) -> List["Placement"]:
    """Như `OptimizationClient._pinned_placements` của backend: bỏ kiện lạ và kiện trùng; thiếu kích thước thì suy từ hướng."""
    by_id, out, seen = {p.id: p for p in pkgs}, [], set()
    for q in pins:
        key = str(q["package_id"])
        if key not in by_id or key in seen:
            continue
        seen.add(key)
        rot = int(q.get("rotation_type") or 0)
        size = by_id[key].dims(rot if rot in ROTATIONS else 0)
        dims = [float(q[k]) if q.get(k) is not None else float(s) for k, s in zip(("packed_l", "packed_w", "packed_h"), size)]
        out.append(Placement(key, float(q["pos_x"]), float(q["pos_y"]), float(q["pos_z"]), *dims, rot, len(out) + 1,
                             str(by_id[key].stop_index)))
    return out


@dataclass
class Placement:
    package_id: str
    x: float
    y: float
    z: float
    packed_l: float
    packed_w: float
    packed_h: float
    rotation_type: int = 0
    step_sequence: int = 1
    stop_zone_id: Optional[str] = None
