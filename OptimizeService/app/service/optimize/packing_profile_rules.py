"""Gộp hồ sơ xếp hàng riêng của kiện (cargo_package_packing_profiles) với loại kiện thành thông số cho bộ giải.

Một luật cho mọi đường (EP/DBLF, GA/SA, LUMO): mọi bộ giải đọc cùng PackageData do runner dựng từ các hàm này,
nhánh ml/lmai chỉ đọc lại JSON của PackageData (Problem.from_request), không đọc hồ sơ riêng.

Thứ tự ưu tiên của mỗi thông số: hồ sơ kiện > loại kiện > mặc định cũ. Hồ sơ không có hoặc mọi ô trống thì kết quả
y như trước khi có module này.
"""
from typing import Iterable, List, Optional, Tuple

from app.dto.optimization.engine.packing_profile_orientation import parse_profile_orientation

ALL_ROTATIONS = (0, 1, 2, 3, 4, 5)
UPRIGHT_ROTATIONS = (0, 1)
# fragility_level của hồ sơ: thang số nguyên 0–5 (LoadMasterService chặn ngoài khoảng); từ mức này trở lên là dễ vỡ.
FRAGILE_FROM_LEVEL = 3


def _attr(profile, name):
    return getattr(profile, name, None) if profile is not None else None


def restrict_rotations(allowed: Iterable[int], profile) -> List[int]:
    """Hồ sơ chỉ thu hẹp: hướng phải nằm trong danh sách của hồ sơ (nếu có) và giữ thẳng đứng nếu upright_only."""
    if profile is None:
        return list(allowed)
    profile_codes = parse_profile_orientation(_attr(profile, "orientation"))
    return [code for code in allowed
            if (profile_codes is None or code in profile_codes)
            and (_attr(profile, "upright_only") is not True or code in UPRIGHT_ROTATIONS)]


def rotations_without_type(profile) -> Tuple[List[int], bool]:
    """Kiện không gắn loại kiện. Hồ sơ có hướng đặt: các hướng đó (đã đổi sang mã của bộ giải), rồi áp upright_only.
    Hồ sơ không có hướng đặt: chỉ hướng gốc [0] như trước.

    rotation_allowed là công tắc tổng của bộ giải (tắt thì chỉ còn hướng 0), nên bật khi có bất kỳ hướng nào khác 0 —
    không phải "có hơn một hướng": hồ sơ chỉ cho đúng một hướng khác 0 (ví dụ "1" = WLH) mà tắt công tắc thì kiện
    không còn hướng nào đặt được.
    """
    if parse_profile_orientation(_attr(profile, "orientation")) is None:
        return restrict_rotations([0], profile), False
    allowed = restrict_rotations(ALL_ROTATIONS, profile)
    return allowed, any(code != 0 for code in allowed)


def profile_gives_rotations(profile) -> bool:
    return parse_profile_orientation(_attr(profile, "orientation")) is not None


def resolve_fragile(type_fragile: bool, profile) -> bool:
    """Dễ vỡ là có / không (chốt 22/12): cờ của loại kiện, hoặc mức dễ vỡ cũ 0–5 trong hồ sơ từ `FRAGILE_FROM_LEVEL`
    trở lên. Kiện dễ vỡ không nhận gì đè lên."""
    level = _attr(profile, "fragility_level")
    return bool(type_fragile) or (level is not None and int(level) >= FRAGILE_FROM_LEVEL)


def _layers_cap_kg(profile, weight_kg: float) -> Optional[float]:
    """Xấp xỉ bảo thủ cho max_layers (bộ kiểm chưa có ràng buộc đếm tầng): kiện chịu tối đa (max_layers − 1) kiện
    nặng bằng chính nó. Đúng khi các kiện chồng lên giống nó, chặt hơn khi kiện bên trên nhẹ hơn; max_layers = 1 →
    không gì được đặt lên. Không có max_layers → None (không giới hạn thêm)."""
    layers = _attr(profile, "max_layers")
    if layers is None:
        return None
    return max(int(layers) - 1, 0) * max(float(weight_kg), 0.0)


def resolve_max_stack(
    type_max_stack,
    profile,
    weight_kg: float,
) -> Optional[float]:
    """Tải trên tối đa [kg]: hồ sơ kiện > loại kiện; trống = không giới hạn. Không quy đổi từ số tầng."""

    if _attr(profile, "stackable") is False:
        return 0.0

    if _attr(profile, "max_top_load_kg") is not None:
        return float(_attr(profile, "max_top_load_kg"))

    if type_max_stack is not None:
        return float(type_max_stack)

    return None


def resolve_sigma(
    type_sigma,
    profile,
    l_cm: float,
    w_cm: float,
    weight_kg: float,
) -> Optional[float]:
    """Resolve explicitly configured pressure capacity.

    Layer count, stackability and absolute received load
    are enforced independently by the constraint engines.
    """

    if _attr(profile, "stackable") is False:
        return 0.0

    if _attr(profile, "top_load_capacity_kg_m2") is not None:
        return float(
            _attr(profile, "top_load_capacity_kg_m2")
        )

    if type_sigma is not None:
        return float(type_sigma)

    return None
