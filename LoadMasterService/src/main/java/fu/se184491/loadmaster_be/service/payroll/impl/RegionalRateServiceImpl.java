package fu.se184491.loadmaster_be.service.payroll.impl;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.response.payroll.RegionalRateResponse;
import fu.se184491.loadmaster_be.entity.payroll.RegionalRate;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import fu.se184491.loadmaster_be.repository.payroll.RegionalRateRepository;
import fu.se184491.loadmaster_be.service.payroll.RegionalRateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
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

    @Override
    public BigDecimal base(Long companyId, Region region, LocalDate period, BigDecimal legacy) {
        // Chỉ kỳ cũ và tài khoản cũ chưa gán vùng mới dùng giá trị lưu theo vai trò.
        if (period.isBefore(START) || region == null) return legacy;
        return effectiveRate(companyId, region, period).map(RegionalRate::getMonthly)
                .orElse(BigDecimal.valueOf(region.monthly2027()));
    }

    private Optional<RegionalRate> effectiveRate(Long companyId, Region region, LocalDate month) {
        return repository.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                companyId, region, month);
    }

    public List<RegionalRateResponse> settings(Long companyId, LocalDate month) {
        if (month == null || month.isBefore(START) || month.getDayOfMonth() != 1) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_PERIOD);
        }
        return Arrays.stream(Region.values()).map(region -> {
            var minimum = BigDecimal.valueOf(region.monthly2027());
            var row = effectiveRate(companyId, region, month);
            return new RegionalRateResponse(region, minimum, row.map(RegionalRate::getMonthly).orElse(minimum),
                    row.map(RegionalRate::getEffectiveFrom).orElse(null));
        }).toList();
    }

    public Map<Region, BigDecimal> list(Long companyId, LocalDate month) {
        var rates = new EnumMap<Region, BigDecimal>(Region.class);
        settings(companyId, month).forEach(row -> rates.put(row.region(), row.monthly()));
        return rates;
    }

    private void requireFutureMonth(LocalDate month) {
        if (month == null || month.isBefore(START) || month.getDayOfMonth() != 1
                || !month.isAfter(LocalDate.now(VietnamTime.ZONE))) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_PERIOD);
        }
    }

    @Transactional
    public void delete(Long companyId, Region region, LocalDate month) {
        requireFutureMonth(month);
        var row = effectiveRate(companyId, region, month)
                .filter(r -> month.equals(r.getEffectiveFrom()))
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT, "Không có mức lương vùng của tháng này"));
        repository.delete(row);
    }

    @Transactional
    public BigDecimal set(Long companyId, Region region, LocalDate month, BigDecimal amount) {
        requireFutureMonth(month);
        if (amount == null || amount.scale() > 0 || amount.precision() - amount.scale() > 18
                || amount.compareTo(BigDecimal.valueOf(region.monthly2027())) < 0) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Lương phải là số nguyên và đạt mức tối thiểu vùng");
        }
        var row = effectiveRate(companyId, region, month)
                .filter(r -> month.equals(r.getEffectiveFrom())).orElseGet(RegionalRate::new);
        row.setCompanyId(companyId);
        row.setRegion(region);
        row.setEffectiveFrom(month);
        row.setMonthly(amount);
        return repository.save(row).getMonthly();
    }
}
