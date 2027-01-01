package fu.se184491.loadmaster_be.service.payroll.impl;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.response.payroll.RegionalRateResponse;
import fu.se184491.loadmaster_be.entity.payroll.MinimumWage;
import fu.se184491.loadmaster_be.entity.payroll.RegionalRate;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import fu.se184491.loadmaster_be.repository.payroll.MinimumWageRepository;
import fu.se184491.loadmaster_be.repository.payroll.RegionalRateRepository;
import fu.se184491.loadmaster_be.service.payroll.RegionalDraftService;
import fu.se184491.loadmaster_be.service.payroll.RegionalRateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RegionalRateServiceImpl implements RegionalRateService {
    private final RegionalRateRepository repository;
    private final MinimumWageRepository minimumWages;
    private final RegionalDraftService drafts;

    private MinimumWage minimum(Region region, LocalDate month) {
        return minimumWages.findFirstByRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(region, month)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_MINIMUM_WAGE_MISSING));
    }

    private BigDecimal applied(Optional<RegionalRate> rate, BigDecimal floor) {
        return rate.map(RegionalRate::getMonthly).orElse(floor).max(floor);
    }

    @Override
    public BigDecimal base(Long companyId, Region region, LocalDate period, BigDecimal legacy) {
        return validateIndividualSalary(companyId, region, period, legacy, null);
    }

    @Override
    public BigDecimal validateIndividualSalary(Long companyId, Region region, LocalDate period,
                                               BigDecimal legacy, BigDecimal salary) {
        if (period.isBefore(START) || region == null) return legacy;
        var floor = BigDecimal.valueOf(minimum(region, period).getMonthly());
        if (salary != null && salary.compareTo(floor) < 0) {
            throw new AppException(ErrorCode.PAYROLL_BELOW_REGIONAL_MINIMUM, Map.of(
                    "minimum", floor, "region", region.name(), "month", period.format(DateTimeFormatter.ofPattern("MM/yyyy"))));
        }
        return applied(effectiveRate(companyId, region, period), floor);
    }

    @Override
    public BigDecimal hourly(Long companyId, Region region, LocalDate period, BigDecimal legacy) {
        if (period.isBefore(START) || region == null) return legacy;
        return appliedHourly(effectiveRate(companyId, region, period), minimum(region, period));
    }

    private BigDecimal appliedHourly(Optional<RegionalRate> row, MinimumWage wage) {
        var floor = BigDecimal.valueOf(wage.getHourly());
        return row.map(RegionalRate::getHourly).orElse(floor).max(floor);
    }

    private Optional<RegionalRate> effectiveRate(Long companyId, Region region, LocalDate month) {
        return repository.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                companyId, region, month)
                .filter(row -> row.getEffectiveUntil() == null || month.isBefore(row.getEffectiveUntil()));
    }

    public List<RegionalRateResponse> settings(Long companyId, LocalDate month) {
        if (month == null || month.isBefore(START) || month.getDayOfMonth() != 1) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_PERIOD);
        }
        boolean locked = repository.hasLockedPayroll(companyId, month);
        return Arrays.stream(Region.values()).map(region -> {
            var wage = minimum(region, month);
            var minimum = BigDecimal.valueOf(wage.getMonthly());
            var row = effectiveRate(companyId, region, month);
            return new RegionalRateResponse(region, minimum, applied(row, minimum),
                    row.map(RegionalRate::getEffectiveFrom).orElse(null), wage.getHourly(),
                    appliedHourly(row, wage), wage.getDecree(), wage.getEffectiveFrom(), wage.getSyncedAt(), locked);
        }).toList();
    }

    public Map<Region, BigDecimal> list(Long companyId, LocalDate month) {
        var rates = new EnumMap<Region, BigDecimal>(Region.class);
        settings(companyId, month).forEach(row -> rates.put(row.region(), row.monthly()));
        return rates;
    }

    private void requireEditableMonth(Long companyId, LocalDate month) {
        if (month == null || month.isBefore(START) || month.getDayOfMonth() != 1
                || month.isBefore(LocalDate.now(VietnamTime.ZONE).withDayOfMonth(1))) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_PERIOD);
        }
        drafts.lockCompany(companyId);
        if (repository.hasLockedPayroll(companyId, month)) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_LOCKED);
        }
    }

    @Transactional
    public void delete(Long companyId, Region region, LocalDate month) {
        requireEditableMonth(companyId, month);
        var row = effectiveRate(companyId, region, month)
                .filter(r -> month.equals(r.getEffectiveFrom()))
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT, "Không có mức lương vùng của tháng này"));
        repository.delete(row);
        refreshDrafts(companyId, row);
    }

    private void refreshDrafts(Long companyId, RegionalRate row) {
        var next = repository.findFirstByCompanyIdAndRegionAndEffectiveFromGreaterThanOrderByEffectiveFromAsc(
                companyId, row.getRegion(), row.getEffectiveFrom()).map(RegionalRate::getEffectiveFrom);
        var end = row.getEffectiveUntil();
        drafts.refresh(companyId, row.getEffectiveFrom(),
                next.filter(date -> end == null || date.isBefore(end)).orElse(end));
    }

    @Override
    @Transactional
    public void reset(Long companyId, LocalDate month) {
        requireEditableMonth(companyId, month);
        for (var region : Region.values()) minimum(region, month);
        for (var row : repository.findByCompanyId(companyId)) {
            if (!row.getEffectiveFrom().isBefore(month)) {
                repository.delete(row);
            } else if (row.getEffectiveUntil() == null || row.getEffectiveUntil().isAfter(month)) {
                row.setEffectiveUntil(month);
            }
        }
        repository.flush();
        drafts.refresh(companyId, month, null);
    }

    @Transactional
    public BigDecimal set(Long companyId, Region region, LocalDate month, BigDecimal amount, BigDecimal hourly) {
        requireEditableMonth(companyId, month);
        var wage = minimum(region, month);
        if (hourly != null && !validAmount(hourly, wage.getHourly())) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Đơn giá giờ phải là số nguyên và đạt mức tối thiểu giờ của vùng");
        }
        if (!validAmount(amount, wage.getMonthly())) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Lương phải là số nguyên và đạt mức tối thiểu vùng");
        }
        var previous = effectiveRate(companyId, region, month);
        var row = previous.filter(r -> month.equals(r.getEffectiveFrom())).orElseGet(RegionalRate::new);
        row.setEffectiveUntil(previous.map(RegionalRate::getEffectiveUntil).orElse(null));
        row.setCompanyId(companyId);
        row.setRegion(region);
        row.setEffectiveFrom(month);
        row.setMonthly(amount);
        if (hourly != null) row.setHourly(hourly);
        var saved = repository.save(row);
        refreshDrafts(companyId, saved);
        return saved.getMonthly();
    }

    private boolean validAmount(BigDecimal amount, long minimum) {
        return amount != null && amount.scale() <= 0 && amount.precision() - amount.scale() <= 18
                && amount.compareTo(BigDecimal.valueOf(minimum)) >= 0;
    }
}
