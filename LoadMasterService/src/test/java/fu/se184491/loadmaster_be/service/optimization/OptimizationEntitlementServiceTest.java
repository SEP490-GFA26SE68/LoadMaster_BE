package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.constant.billing.AlgorithmTier;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionTier;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationAlgorithm;
import fu.se184491.loadmaster_be.entity.billing.CompanySubscription;
import fu.se184491.loadmaster_be.entity.billing.SubscriptionPlan;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.billing.CompanySubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static fu.se184491.loadmaster_be.exception.ErrorCode.OPTIMIZATION_ENTITLEMENT_REQUIRED;
import static fu.se184491.loadmaster_be.exception.ErrorCode.OPTIMIZATION_TIER_INVALID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Lần chạy thật và gợi ý xe đọc gói cước bằng cùng một luật: chỗ này từ chối, chỗ kia coi như Basic. */
class OptimizationEntitlementServiceTest {

    private final CompanySubscriptionRepository subscriptions = mock(CompanySubscriptionRepository.class);
    private final OptimizationEntitlementService service = new OptimizationEntitlementService(subscriptions);

    private static CompanySubscription.CompanySubscriptionBuilder active(SubscriptionPlan plan) {
        return CompanySubscription.builder().status(SubscriptionStatus.ACTIVE).plan(plan)
                .startedAt(LocalDateTime.now().minusDays(1)).expiresAt(LocalDateTime.now().plusDays(1));
    }

    private static SubscriptionPlan plan(SubscriptionTier tier, AlgorithmTier algorithm, boolean active) {
        return SubscriptionPlan.builder().tier(tier).algorithmTier(algorithm).active(active).build();
    }

    private void stored(CompanySubscription sub) {
        when(subscriptions.findByCompanyIdForEntitlement(1L)).thenReturn(Optional.ofNullable(sub));
        when(subscriptions.findAllByCompanyIdsWithPlan(List.of(1L))).thenReturn(sub == null ? List.of() : List.of(sub));
    }

    static Stream<Arguments> usable() {
        return Stream.of(
                Arguments.of(SubscriptionTier.BASIC, AlgorithmTier.EP_DBLF, OptimizationAlgorithm.EP_DBLF),
                Arguments.of(SubscriptionTier.PRO, AlgorithmTier.EP_DBLF_GA, OptimizationAlgorithm.EP_DBLF_GA),
                Arguments.of(SubscriptionTier.ULTIMATE, AlgorithmTier.EP_DBLF_GA_AI, OptimizationAlgorithm.EP_DBLF_GA_AI));
    }

    @ParameterizedTest
    @MethodSource("usable")
    void usablePackageRunsAndSuggestsWithTheSameAlgorithm(SubscriptionTier tier, AlgorithmTier algorithm,
                                                          OptimizationAlgorithm expected) {
        CompanySubscription sub = active(plan(tier, algorithm, true)).build();
        stored(sub);

        assertThat(service.requireActive(1L)).isSameAs(sub);
        assertThat(OptimizationEntitlementService.algorithmOf(sub)).isEqualTo(expected);
        assertThat(service.suggestionAlgorithm(1L)).isEqualTo(expected);
    }

    static Stream<Arguments> unusable() {
        SubscriptionPlan pro = plan(SubscriptionTier.PRO, AlgorithmTier.EP_DBLF_GA, true);
        SubscriptionPlan wrong = plan(SubscriptionTier.BASIC, AlgorithmTier.EP_DBLF_GA_AI, true);
        LocalDateTime now = LocalDateTime.now();
        return Stream.of(
                Arguments.of("chưa có gói", null, OPTIMIZATION_ENTITLEMENT_REQUIRED),
                Arguments.of("đã huỷ", active(pro).status(SubscriptionStatus.CANCELLED).build(),
                        OPTIMIZATION_ENTITLEMENT_REQUIRED),
                Arguments.of("chưa bắt đầu", active(pro).startedAt(now.plusHours(1)).build(),
                        OPTIMIZATION_ENTITLEMENT_REQUIRED),
                Arguments.of("hết hạn", active(pro).expiresAt(now.minusSeconds(1)).build(), OPTIMIZATION_ENTITLEMENT_REQUIRED),
                Arguments.of("không có ngày hết hạn", active(pro).expiresAt(null).build(), OPTIMIZATION_ENTITLEMENT_REQUIRED),
                Arguments.of("hết hạn và sai cấu hình: báo hết hạn trước", active(wrong).expiresAt(now.minusSeconds(1)).build(),
                        OPTIMIZATION_ENTITLEMENT_REQUIRED),
                Arguments.of("không có gói gắn kèm", active(null).build(), OPTIMIZATION_TIER_INVALID),
                Arguments.of("gói ngừng dùng", active(plan(SubscriptionTier.PRO, AlgorithmTier.EP_DBLF_GA, false)).build(),
                        OPTIMIZATION_TIER_INVALID),
                Arguments.of("thiếu thuật toán", active(plan(SubscriptionTier.PRO, null, true)).build(),
                        OPTIMIZATION_TIER_INVALID),
                Arguments.of("thuật toán khác hạng", active(wrong).build(), OPTIMIZATION_TIER_INVALID));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unusable")
    void unusablePackageIsRefusedForARunAndBasicForASuggestion(String name, CompanySubscription sub, ErrorCode code) {
        stored(sub);

        assertThatThrownBy(() -> service.requireActive(1L)).isInstanceOf(AppException.class)
                .satisfies(ex -> assertThat(((AppException) ex).getErrorCode()).isEqualTo(code));
        assertThat(service.suggestionAlgorithm(1L)).isEqualTo(OptimizationAlgorithm.EP_DBLF);
    }

    @Test
    void failingToReadThePackageSuggestsAsBasic() {
        when(subscriptions.findAllByCompanyIdsWithPlan(any())).thenThrow(new IllegalStateException("db"));

        assertThat(service.suggestionAlgorithm(1L)).isEqualTo(OptimizationAlgorithm.EP_DBLF);
    }
}
