package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.constant.billing.*;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationAlgorithm;
import fu.se184491.loadmaster_be.entity.billing.CompanySubscription;
import fu.se184491.loadmaster_be.exception.*;
import fu.se184491.loadmaster_be.repository.billing.CompanySubscriptionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Gói cước của công ty cho phần tối ưu xếp hàng. Điều kiện dùng được gói nằm một chỗ ({@link #problemOf}): lần chạy thật
 * ({@link #requireActive}) từ chối theo nó, gợi ý xe ({@link #suggestionAlgorithm}) thì coi như gói Basic.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OptimizationEntitlementService {
    private final CompanySubscriptionRepository subscriptions;

    @Transactional
    public CompanySubscription requireActive(Long companyId) {
        CompanySubscription sub = subscriptions.findByCompanyIdForEntitlement(companyId).orElse(null);
        // Preserve the existing subscription wall-clock convention. Do not reinterpret old strings as UTC.
        ErrorCode problem = problemOf(sub, LocalDateTime.now());
        if (problem != null) {
            throw new AppException(problem);
        }
        return sub;
    }

    /**
     * Mã thuật toán để xếp thử khi gợi ý xe: đúng mã lần chạy thật của công ty sẽ mang. Chưa có gói, gói hết hạn, gói sai cấu
     * hình hay đọc gói lỗi thì {@code EP_DBLF} (Basic) — gợi ý không bao giờ hỏng vì gói cước. Đọc không khoá, không ném lỗi.
     */
    public OptimizationAlgorithm suggestionAlgorithm(Long companyId) {
        try {
            CompanySubscription sub = subscriptions.findAllByCompanyIdsWithPlan(List.of(companyId)).stream()
                    .findFirst().orElse(null);
            return problemOf(sub, LocalDateTime.now()) == null ? algorithmOf(sub) : OptimizationAlgorithm.EP_DBLF;
        } catch (RuntimeException ex) {
            log.warn("Gợi ý xe: không đọc được gói cước của công ty {}, xếp thử theo gói Basic: {}", companyId, ex.toString());
            return OptimizationAlgorithm.EP_DBLF;
        }
    }

    /** Mã thuật toán của một gói đã qua {@link #problemOf}. */
    static OptimizationAlgorithm algorithmOf(CompanySubscription sub) {
        return OptimizationAlgorithm.valueOf(sub.getPlan().getAlgorithmTier().name());
    }

    /** Vì sao gói không dùng để tối ưu được; {@code null} là dùng được. Không ném lỗi. */
    static ErrorCode problemOf(CompanySubscription sub, LocalDateTime now) {
        if (sub == null || sub.getStatus() != SubscriptionStatus.ACTIVE || sub.getStartedAt() == null
                || sub.getStartedAt().isAfter(now) || sub.getExpiresAt() == null
                || !sub.getExpiresAt().isAfter(now)) {
            return ErrorCode.OPTIMIZATION_ENTITLEMENT_REQUIRED;
        }
        if (sub.getPlan() == null || !Boolean.TRUE.equals(sub.getPlan().getActive())
                || sub.getPlan().getTier() == null || sub.getPlan().getAlgorithmTier() == null) {
            return ErrorCode.OPTIMIZATION_TIER_INVALID;
        }
        AlgorithmTier expected = switch (sub.getPlan().getTier()) {
            case BASIC -> AlgorithmTier.EP_DBLF;
            case PRO -> AlgorithmTier.EP_DBLF_GA;
            case ULTIMATE -> AlgorithmTier.EP_DBLF_GA_AI;
        };
        return sub.getPlan().getAlgorithmTier() == expected ? null : ErrorCode.OPTIMIZATION_TIER_INVALID;
    }
}
