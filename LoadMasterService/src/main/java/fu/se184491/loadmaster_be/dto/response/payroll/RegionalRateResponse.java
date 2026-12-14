package fu.se184491.loadmaster_be.dto.response.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;

import java.math.BigDecimal;
import java.time.LocalDate;

public record RegionalRateResponse(Region region, BigDecimal minimumMonthly,
                                   BigDecimal monthly, LocalDate effectiveFrom) {}
