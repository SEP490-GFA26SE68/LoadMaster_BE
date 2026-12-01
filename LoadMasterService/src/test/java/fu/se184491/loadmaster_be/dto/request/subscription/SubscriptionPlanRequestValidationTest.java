package fu.se184491.loadmaster_be.dto.request.subscription;

import fu.se184491.loadmaster_be.constant.billing.AlgorithmTier;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionTier;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Gói cước không còn hạng "không giới hạn" (V61): mọi gói phải ghi credit mỗi tháng. Để trống thì backend không cấp credit nào,
 * trong khi web và mobile lại đọc {@code null} là "Không giới hạn".
 */
class SubscriptionPlanRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static SubscriptionPlanRequest.SubscriptionPlanRequestBuilder ultimate() {
        return SubscriptionPlanRequest.builder()
                .planCode("ULTIMATE_MONTHLY")
                .name("Gói Toàn Diện (Ultimate AI)")
                .priceVnd(new BigDecimal("7900000"))
                .tier(SubscriptionTier.ULTIMATE)
                .monthlyCredits(30000)
                .algorithmTier(AlgorithmTier.EP_DBLF_GA_AI);
    }

    private static Set<String> invalidFields(SubscriptionPlanRequest request) {
        return validator.validate(request).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void aPlanWithMonthlyCreditsIsValid() {
        assertThat(invalidFields(ultimate().build())).isEmpty();
    }

    @Test
    void emptyMonthlyCreditsIsRejectedBecauseNoPlanIsUnlimitedAnyMore() {
        assertThat(invalidFields(ultimate().monthlyCredits(null).build())).containsExactly("monthlyCredits");
    }

    @Test
    void zeroOrNegativeMonthlyCreditsIsStillRejected() {
        assertThat(invalidFields(ultimate().monthlyCredits(0).build())).containsExactly("monthlyCredits");
        assertThat(invalidFields(ultimate().monthlyCredits(-1).build())).containsExactly("monthlyCredits");
    }
}
