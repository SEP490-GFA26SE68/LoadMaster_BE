package fu.se184491.loadmaster_be.service.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.response.payroll.RegionalRateResponse;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public interface RegionalRateService {
    LocalDate START = LocalDate.of(2027, 1, 1);

    BigDecimal base(Long companyId, Region region, LocalDate period, BigDecimal legacy);
    Map<Region, BigDecimal> list(Long companyId, LocalDate month);
    List<RegionalRateResponse> settings(Long companyId, LocalDate month);
    BigDecimal set(Long companyId, Region region, LocalDate month, BigDecimal amount);
    void delete(Long companyId, Region region, LocalDate month);
}
