package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.dto.request.payroll.CompanyPayrollRateRequest;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.payroll.PayrollMath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-02 Loading/Unloading Fee Policy Setup. The code only has a handling fee per kg (VND/kg) inside the company payroll
 * rate; the driver's share of it is computed by {@link PayrollMath#calculateTripAmounts}. No per-m3 mode exists.
 */
class CommitmentF02HandlingFeeTest {

    private static BigDecimal dec(String value) {
        return new BigDecimal(value);
    }

    private static CompanyPayrollRateRequest rate(String handlingFeePerKg, String handlingDriverPercent) {
        return new CompanyPayrollRateRequest(LocalDate.of(2026, 12, 1), dec("6000000"), dec("12000"), dec("10"),
                dec(handlingFeePerKg), dec(handlingDriverPercent));
    }

    @Test
    @DisplayName("TC-F02-01 – handling fee per kg is charged on the plan weight and the driver gets the configured share")
    void tcF02_01_handlingFeePerKgIsChargedOnPlanWeight() {
        PayrollMath.TripAmounts amounts = PayrollMath.calculateTripAmounts(
                dec("2350.5"), dec("12000"), dec("10"), dec("200"), dec("50"));

        // 2,350.5 kg x 12,000 VND/kg x 10% = 2,820,600 ; 2,350.5 kg x 200 VND/kg x 50% = 235,050
        assertEquals(0, dec("2820600").compareTo(amounts.commissionAmount()));
        assertEquals(0, dec("235050").compareTo(amounts.handlingAmount()));
        assertEquals(0, dec("3055650").compareTo(amounts.totalAmount()));
    }

    @Test
    @DisplayName("TC-F02-02 – a negative handling fee or a driver share above 100% is rejected")
    void tcF02_02_negativeFeeOrShareAboveHundredIsRejected() {
        AppException negativeFee = assertThrows(AppException.class, () -> PayrollMath.calculateTripAmounts(
                dec("100"), dec("12000"), dec("10"), dec("-1"), dec("50")));
        AppException shareTooHigh = assertThrows(AppException.class, () -> PayrollMath.calculateTripAmounts(
                dec("100"), dec("12000"), dec("10"), dec("200"), dec("100.01")));

        assertEquals(ErrorCode.PAYROLL_INVALID_AMOUNT, negativeFee.getErrorCode());
        assertEquals(ErrorCode.PAYROLL_INVALID_AMOUNT, shareTooHigh.getErrorCode());
        // The request record rejects the same values before they reach the service.
        Set<String> invalid = CommitmentValidation.invalidFields(rate("-0.01", "100.01"));
        assertEquals(Set.of("handlingFeeVndPerKg", "handlingDriverPercent"), invalid);
    }

    @Test
    @DisplayName("TC-F02-03 – boundary: 0 VND/kg and 100% share are accepted, half a dong rounds up, 3 decimals rejected")
    void tcF02_03_boundaryValuesOfTheHandlingFee() {
        assertTrue(CommitmentValidation.invalidFields(rate("0.00", "100.00")).isEmpty());
        assertEquals(Set.of("handlingFeeVndPerKg"), CommitmentValidation.invalidFields(rate("150.005", "85")));

        PayrollMath.TripAmounts free = PayrollMath.calculateTripAmounts(
                dec("1000"), dec("0"), dec("0"), dec("0"), dec("100"));
        assertEquals(0, BigDecimal.ZERO.compareTo(free.handlingAmount()));

        // 1 kg x 1 VND/kg x 50% = 0.5 VND -> HALF_UP -> 1 VND
        PayrollMath.TripAmounts half = PayrollMath.calculateTripAmounts(
                dec("1"), dec("0"), dec("0"), dec("1"), dec("50"));
        assertEquals(0, BigDecimal.ONE.compareTo(half.handlingAmount()));
    }
}
