"""Review 2 commitment (BM04, WF-04) — F-10: the 7 physical hard constraints of the 3D solver.

Each test calls the real ConstraintEngine (app/service/optimize/constraint_engine.py) with inputs built here.
Units: cm, kg, kg/m² (contact area m² = cm² / 10⁴). Hand-computed numbers are in the docstrings.

TC-F10-01 box inside bounds        check_boundary        BOUNDARY_VIOLATION
TC-F10-02 no overlap               check_non_overlap     NON_OVERLAP_VIOLATION
TC-F10-03 payload kg               check_payload         PAYLOAD_EXCEEDED
TC-F10-04 front / rear axle kg     check_axle_load       AXLE_LOAD_EXCEEDED
TC-F10-05 top-face load kg/m²      check_stacking (H7)   STACK_PRESSURE_EXCEEDED (only with PHYSICS_RULES_V2)
TC-F10-06 base support >= 70 %     check_support_area    INSUFFICIENT_SUPPORT_AREA
TC-F10-07 allowed orientations     check_rotation_allowed ORIENTATION_NOT_ALLOWED
"""
import pytest

from app.config.settings import settings
from app.constant.optimization import violation_codes as VC
from app.dto.optimization.engine.engine_response import PlacementData
from app.dto.optimization.engine.problem_request import PackageData, VehicleData
from app.service.optimize.constraint_engine import ConstraintEngine as CE


def vehicle(**kw):
    data = dict(inner_l=620, inner_w=240, inner_h=250, door_w=240, door_h=250, max_payload_kg=1000,
                max_cog_offset_ratio=0.15, front_axle_x=100, rear_axle_x=350, front_axle_limit_kg=2200,
                rear_axle_limit_kg=3300, empty_front_axle_load_kg=1500, empty_rear_axle_load_kg=1800)
    data.update(kw)
    return VehicleData(**data)


def pkg(id, l=100, w=100, h=50, weight=10, **kw):
    kw.setdefault("allowed_rotations", [0])
    return PackageData(id=id, l=l, w=w, h=h, weight=weight, **kw)


def at(p, x=0, y=0, z=0, l=None, w=None, h=None, rotation=0):
    return PlacementData(package_id=p.id, x=x, y=y, z=z, packed_l=l or p.l, packed_w=w or p.w,
                         packed_h=h or p.h, rotation_type=rotation, step_sequence=1)


# ------------------------------------------------------------------------------------------- TC-F10-01 bounds

@pytest.mark.parametrize("x,y,z,ok", [
    (520, 140, 200, True),    # 520+100 = 620 = L, 140+100 = 240 = W, 200+50 = 250 = H: touching every wall
    (521, 0, 0, False),       # 621 > 620 along X (length)
    (0, 141, 0, False),       # 241 > 240 along Y (width)
    (0, 0, 201, False),       # 251 > 250 along Z (height)
    (-1, 0, 0, False),        # negative coordinate
])
def test_tc_f10_01_box_outside_container_is_rejected(x, y, z, ok):
    """TC-F10-01: a box must lie fully inside the 620 x 240 x 250 cm cargo space; 1 cm out on any axis fails."""
    box = pkg("A")
    result = CE.check_boundary(at(box, x=x, y=y, z=z), vehicle())
    assert result.passed is ok
    if not ok:
        assert result.violation_code == "BOUNDARY_VIOLATION"


# ------------------------------------------------------------------------------------------ TC-F10-02 overlap

@pytest.mark.parametrize("x,y,z,ok", [
    (100, 0, 0, True),    # face contact along X is allowed
    (0, 0, 50, True),     # resting exactly on top is allowed
    (99, 0, 0, False),    # 1 cm interpenetration along X
    (50, 50, 25, False),  # partial 3D overlap
])
def test_tc_f10_02_overlapping_boxes_are_rejected(x, y, z, ok):
    """TC-F10-02: two boxes may touch (faces, edges) but never share volume."""
    a, b = pkg("A"), pkg("B")
    result = CE.check_non_overlap(at(b, x=x, y=y, z=z), [at(a)])
    assert result.passed is ok
    if not ok:
        assert result.violation_code == "NON_OVERLAP_VIOLATION"
        assert "overlaps package A" in result.detail


# ------------------------------------------------------------------------------------------ TC-F10-03 payload

@pytest.mark.parametrize("third_kg,ok", [(400, True), (400.5, False)])
def test_tc_f10_03_total_weight_above_payload_is_rejected(third_kg, ok):
    """TC-F10-03: payload 1,000 kg. 300 + 300 + 400 = 1,000 kg passes; 300 + 300 + 400.5 = 1,000.5 kg fails."""
    a, b, c = pkg("A", weight=300), pkg("B", weight=300), pkg("C", weight=third_kg)
    result = CE.check_payload(at(c, x=200), [at(a), at(b, x=100)], vehicle(max_payload_kg=1000),
                              {"A": a, "B": b, "C": c})
    assert result.passed is ok
    if not ok:
        assert result.violation_code == "PAYLOAD_EXCEEDED"
        assert "1000.500 kg" in result.detail


# --------------------------------------------------------------------------------------------- TC-F10-04 axle

@pytest.mark.parametrize("x,weight,ok,side,load", [
    # Axles at X 100 / 350 cm (wheelbase 250), empty loads 1,500 / 1,800 kg, limits 2,200 / 3,300 kg.
    # rear cargo = m·(x̄ − 100)/250, front cargo = m − rear cargo.
    (175, 500, True, None, None),       # x̄ 225: rear 250, front 250 → 1,750 / 2,050 kg
    (50, 1000, False, "Front", "2500.00"),  # x̄ 100: rear 0, front 1,000 → front 2,500 > 2,200
    (550, 1000, False, "Rear", "3800.00"),  # x̄ 600: rear 2,000, front −1,000 → rear 3,800 > 3,300
])
def test_tc_f10_04_front_or_rear_axle_overload_is_rejected(x, weight, ok, side, load):
    """TC-F10-04: static two-axle lever model; each axle load (empty + cargo share) must stay within its kg limit."""
    box = pkg("A", weight=weight)
    result = CE.check_axle_load([at(box, x=x)], vehicle(max_payload_kg=5000), {"A": box})
    assert result.passed is ok
    if not ok:
        assert result.violation_code == "AXLE_LOAD_EXCEEDED"
        assert f"{side} axle load {load} kg" in result.detail


def test_tc_f10_04_axle_check_refuses_vehicle_without_axle_data():
    """TC-F10-04: a vehicle with no axle configuration is not silently accepted (AXLE_CONFIG_MISSING)."""
    box = pkg("A")
    bare = VehicleData(inner_l=620, inner_w=240, inner_h=250, max_payload_kg=1000)
    result = CE.check_axle_load([at(box)], bare, {"A": box})
    assert result.passed is False
    assert result.violation_code == "AXLE_CONFIG_MISSING"


# ---------------------------------------------------------------------------------------- TC-F10-05 top load

@pytest.fixture
def physics_v2(monkeypatch):
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", True)


@pytest.mark.parametrize("top_w,top_kg,ok", [
    (100, 30.0, True),    # full contact 1.00 m²: p = 30 / 1.00 = 30 kg/m² = σ
    (100, 30.1, False),   # p = 30.1 kg/m² > 30
    (50, 15.0, True),     # half contact 0.50 m²: p = 15 / 0.50 = 30 kg/m²
    (50, 16.0, False),    # p = 16 / 0.50 = 32 kg/m² > 30 (same kg rule would have passed)
])
def test_tc_f10_05_top_face_pressure_above_kg_per_m2_limit_is_rejected(physics_v2, top_w, top_kg, ok):
    """TC-F10-05: bottom box 100 x 100 cm with σ = 30 kg/m²; pressure = load on top / contact area must be <= σ."""
    bottom = pkg("A", top_load_capacity_kg_m2=30)
    top = pkg("B", w=top_w, weight=top_kg)
    result = CE.check_stacking(at(top, z=50), [at(bottom)], {"A": bottom, "B": top})
    assert result.passed is ok
    if not ok:
        assert result.violation_code == VC.STACK_PRESSURE_EXCEEDED


def test_tc_f10_05_without_physics_v2_flag_the_limit_is_kg_not_kg_per_m2():
    """TC-F10-05 (default config): PHYSICS_RULES_V2 is off, so the top-face rule is the legacy kg limit.

    Same 16 kg on half the face that fails in kg/m² above passes here (16 kg <= max_stack_weight 30 kg),
    and σ given in kg/m² alone is ignored: a box with no kg limit accepts no load at all.
    """
    assert settings.PHYSICS_RULES_V2 is False
    bottom = pkg("A", max_stack_weight_kg=30)
    top = pkg("B", w=50, weight=16)
    assert CE.check_stacking(at(top, z=50), [at(bottom)], {"A": bottom, "B": top}).passed is True
    only_sigma = pkg("A", top_load_capacity_kg_m2=1000)
    result = CE.check_stacking(at(top, z=50), [at(only_sigma)], {"A": only_sigma, "B": top})
    assert result.violation_code == "STACKING_WEIGHT_EXCEEDED"


# ----------------------------------------------------------------------------------------- TC-F10-06 support

def test_tc_f10_06_default_support_threshold_in_code_is_70_percent():
    """TC-F10-06: the code's default base-support ratio is 0.70 (BM04 commits >= 70 %)."""
    assert CE.DEFAULT_SUPPORT_RATIO == 0.70
    assert CE.support_ratio_for(None) == 0.70


@pytest.mark.parametrize("support_w,ok", [
    (70, True),    # supported area 100 x 70 = 7,000 of 10,000 cm² = 70 %
    (69, False),   # 6,900 / 10,000 = 69 % < 70 %
    (100, True),   # 100 %
])
def test_tc_f10_06_box_with_less_than_70_percent_base_support_is_rejected(support_w, ok):
    """TC-F10-06: an upper box 100 x 100 cm needs >= 70 % of its base resting on boxes directly below."""
    below = pkg("A", w=support_w)
    upper = pkg("B")
    result = CE.check_support_area(at(upper, z=50), [at(below)])
    assert result.passed is ok
    if not ok:
        assert result.violation_code == "INSUFFICIENT_SUPPORT_AREA"
        assert "below required 70%" in result.detail


def test_tc_f10_06_support_from_two_boxes_is_summed():
    """TC-F10-06: two supports of 100 x 35 cm each (y 0–35 and y 65–100) give 7,000 cm² = 70 % → accepted."""
    left, right, upper = pkg("L", w=35), pkg("R", w=35), pkg("B")
    assert CE.check_support_area(at(upper, z=50), [at(left), at(right, y=65)]).passed is True
    assert CE.check_support_area(at(upper, z=50), [at(left), at(pkg("R", w=34), y=66)]).passed is False


# ------------------------------------------------------------------------------------- TC-F10-07 orientation

@pytest.mark.parametrize("allowed,rotation_allowed,rotation,dims,ok", [
    ([0], True, 0, (120, 80, 60), True),          # original orientation
    ([0], True, 1, (80, 120, 60), False),         # rotation 1 not in the whitelist
    ([0, 1], True, 1, (80, 120, 60), True),       # rotation 1 allowed, packed dims W x L x H
    ([0, 1], False, 1, (80, 120, 60), False),     # master switch off: only rotation 0
    ([0, 1], True, 1, (120, 80, 60), False),      # code 1 but packed dims of code 0: inconsistent
    ([0, 1, 2, 3, 4, 5], True, 5, (60, 80, 120), True),  # code 5 = (h, w, l): laid on its side
])
def test_tc_f10_07_forbidden_orientation_is_rejected(allowed, rotation_allowed, rotation, dims, ok):
    """TC-F10-07: a box 120 x 80 x 60 cm may only be placed in a whitelisted rotation with matching packed dims."""
    box = pkg("A", l=120, w=80, h=60, allowed_rotations=allowed, rotation_allowed=rotation_allowed)
    l, w, h = dims
    result = CE.check_rotation_allowed(box, at(box, l=l, w=w, h=h, rotation=rotation))
    assert result.passed is ok
    if not ok:
        assert result.violation_code == "ORIENTATION_NOT_ALLOWED"
