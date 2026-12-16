from __future__ import annotations

from enum import Enum
from typing import Optional, Set, Dict


class SubscriptionTier(str, Enum):
    BASIC = "BASIC"
    PRO = "PRO"
    ULTIMATE = "ULTIMATE"


class AlgorithmName(str, Enum):
    EP_DBLF = "EP_DBLF"
    EP_DBLF_GA = "EP_DBLF_GA"
    EP_DBLF_GA_AI = "EP_DBLF_GA_AI"
    DEFAULT_GREEDY = "DEFAULT_GREEDY"


class AlgorithmTierService:
    """
    Service quản lý việc chọn thuật toán xếp hàng dựa trên subscription tier của Company (S5b-05).
    Quy tắc:
      - BASIC: EP + DBLF (greedy in-process)
      - PRO: EP + DBLF + GA (local search / di truyền)
      - ULTIMATE: EP + DBLF + GA + AI
    """

    TIER_DEFAULT_ALGORITHM: Dict[str, str] = {
        SubscriptionTier.BASIC.value: AlgorithmName.EP_DBLF.value,
        SubscriptionTier.PRO.value: AlgorithmName.EP_DBLF_GA.value,
        SubscriptionTier.ULTIMATE.value: AlgorithmName.EP_DBLF_GA_AI.value,
    }

    TIER_ALLOWED_ALGORITHMS: Dict[str, Set[str]] = {
        SubscriptionTier.BASIC.value: {
            AlgorithmName.EP_DBLF.value,
            AlgorithmName.DEFAULT_GREEDY.value,
            "BASIC",
        },
        SubscriptionTier.PRO.value: {
            AlgorithmName.EP_DBLF.value,
            AlgorithmName.DEFAULT_GREEDY.value,
            AlgorithmName.EP_DBLF_GA.value,
            "GA",
            "PRO",
            "BASIC",
        },
        SubscriptionTier.ULTIMATE.value: {
            AlgorithmName.EP_DBLF.value,
            AlgorithmName.DEFAULT_GREEDY.value,
            AlgorithmName.EP_DBLF_GA.value,
            AlgorithmName.EP_DBLF_GA_AI.value,
            "GA",
            "AI",
            "ULTIMATE",
            "PRO",
            "BASIC",
        },
    }

    @classmethod
    def normalize_tier(cls, tier: Optional[str]) -> str:
        """Chuẩn hóa subscription tier, mặc định BASIC nếu không hợp lệ."""
        if not tier:
            return SubscriptionTier.BASIC.value
        t_upper = str(tier).strip().upper()
        if t_upper in (SubscriptionTier.BASIC.value, SubscriptionTier.PRO.value, SubscriptionTier.ULTIMATE.value):
            return t_upper
        return SubscriptionTier.BASIC.value

    @classmethod
    def resolve_algorithm(
        cls,
        subscription_tier: Optional[str],
        requested_algorithm: Optional[str] = None,
    ) -> str:
        """
        Chọn thuật toán dựa trên subscription tier.
        Nếu client gửi requested_algorithm và tier cho phép thì dùng requested_algorithm,
        ngược lại fallback về default algorithm của tier.
        """
        tier = cls.normalize_tier(subscription_tier)
        if requested_algorithm:
            req_upper = requested_algorithm.strip().upper()
            if cls.is_algorithm_allowed(tier, req_upper):
                return req_upper

        return cls.TIER_DEFAULT_ALGORITHM.get(tier, AlgorithmName.EP_DBLF.value)

    @classmethod
    def is_algorithm_allowed(cls, subscription_tier: Optional[str], algorithm_name: str) -> bool:
        """Kiểm tra subscription tier có quyền sử dụng algorithm_name không."""
        tier = cls.normalize_tier(subscription_tier)
        allowed = cls.TIER_ALLOWED_ALGORITHMS.get(tier, set())
        return algorithm_name.strip().upper() in allowed

    @classmethod
    def get_algorithm_tier(cls, subscription_tier: Optional[str]) -> str:
        """Trả về tên tier chuẩn hóa."""
        return cls.normalize_tier(subscription_tier)

    # Mã thuật toán của job → hạng thuật toán thật sự được chạy.
    _FAMILY_OF: Dict[str, str] = {
        AlgorithmName.EP_DBLF_GA_AI.value: SubscriptionTier.ULTIMATE.value,
        "AI": SubscriptionTier.ULTIMATE.value,
        "ULTIMATE": SubscriptionTier.ULTIMATE.value,
        AlgorithmName.EP_DBLF_GA.value: SubscriptionTier.PRO.value,
        "GA": SubscriptionTier.PRO.value,
        "PRO": SubscriptionTier.PRO.value,
    }

    @classmethod
    def family_of(cls, algorithm_name: Optional[str]) -> str:
        """
        Hạng thuật toán của job theo mã thuật toán đã chọn (gói đã được quy ra mã lúc tạo job).
        Mã lạ hoặc vắng là BASIC — chỉ EP + DBLF.
        """
        if not algorithm_name:
            return SubscriptionTier.BASIC.value
        return cls._FAMILY_OF.get(str(algorithm_name).strip().upper(), SubscriptionTier.BASIC.value)

    @classmethod
    def plan_algorithms_for(cls, algorithm_name: Optional[str]) -> list[str]:
        """
        Các thuật toán sinh phương án mà job được chạy, theo thứ tự (mã của PlanAlgorithm):
          BASIC    → EP_DBLF
          PRO      → EP_DBLF, SA
          ULTIMATE → EP_DBLF, SA, LUMO_R1, LUMO_R1_1 (+ LUMO_ULTIMATE khi lumo_ultimate_on(): chạy trước, có kết quả
                     thì thay Lumo-R1 / R1.1 + SA; không có thì các bước đó chạy như cũ)
        Mã AI chỉ là "được phép": thiếu torch hoặc trọng số thì bước đó bị bỏ qua.

        D2 (chủ dự án chốt 26/11/2026): gỡ GA, EP_LUMO_R1_1, LUMO_R2 khỏi gói đang bán — đo M7: trong 60 s chúng
        không lần nào được chạy, và mô hình một lượt không hơn Heuristic-4. Code giữ cho thí nghiệm R9:
        TIER_LEGACY_ALGORITHMS_ENABLED = true trả lại danh sách cũ (PRO + GA; ULTIMATE + GA, EP_LUMO_R1_1, LUMO_R2).
        """
        from app.config.settings import settings
        from app.constant.optimization.plan_algorithm import PlanAlgorithm as P

        family = cls.family_of(algorithm_name)
        if bool(getattr(settings, "PACKING_REVIEW3", False)):
            # Review 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 4, 9): chung một bộ dựng, khác thời gian tìm kiếm. BASIC không tìm
            # kiếm (một phương án); PRO một chuỗi SA; ULTIMATE một chuỗi Lumo Ultimate (không kho), lỗi thì lùi về SA.
            # Lumo-R1 / R1.1 gỡ khỏi đường chạy; Lumo Ultimate không còn đòi PHYSICS_RULES_V2 + PLAN_SCORE_J (J đã bỏ).
            codes = [P.EP_DBLF.value]
            if family in (SubscriptionTier.PRO.value, SubscriptionTier.ULTIMATE.value):
                codes.append(P.SA.value)
            if family == SubscriptionTier.ULTIMATE.value and settings.OPTIMIZATION_LUMO_ULTIMATE_ENABLED:
                codes.append(P.LUMO_ULTIMATE.value)
            return codes
        legacy = bool(settings.TIER_LEGACY_ALGORITHMS_ENABLED)
        codes = [P.EP_DBLF.value]
        if family in (SubscriptionTier.PRO.value, SubscriptionTier.ULTIMATE.value):
            codes += [P.GA.value, P.SA.value] if legacy else [P.SA.value]
        if family == SubscriptionTier.ULTIMATE.value:
            codes += ([P.EP_LUMO_R1_1.value, P.LUMO_R1.value, P.LUMO_R1_1.value, P.LUMO_R2.value] if legacy
                      else [P.LUMO_R1.value, P.LUMO_R1_1.value])
            if not legacy and lumo_ultimate_on():
                codes.append(P.LUMO_ULTIMATE.value)
        return codes


def lumo_ultimate_on() -> bool:
    """Lumo Ultimate được chạy trong gói ULTIMATE: cờ của nó + luật mới + J (điều kiện đã đo, LoadMaster_AI U8)."""
    from app.config.settings import settings

    return bool(settings.OPTIMIZATION_LUMO_ULTIMATE_ENABLED and settings.PHYSICS_RULES_V2 and settings.PLAN_SCORE_J)
