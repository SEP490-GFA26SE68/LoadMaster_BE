package fu.se184491.loadmaster_be.controller.company;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.response.payroll.RegionalRateResponse;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.payroll.RegionalRateService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/company/regional-payroll")
@RequiredArgsConstructor
@PreAuthorize("hasRole('MANAGER')")
public class RegionalRateController {
    private final RegionalRateService rates;
    private final CurrentUserService current;

    @GetMapping
    public ApiResponse<Map<Region, BigDecimal>> list(@RequestParam LocalDate month) {
        return ApiResponse.success(rates.list(current.getCurrentCompanyId(), month));
    }

    @GetMapping("/settings")
    public ApiResponse<List<RegionalRateResponse>> settings(@RequestParam LocalDate month) {
        return ApiResponse.success(rates.settings(current.getCurrentCompanyId(), month));
    }

    @DeleteMapping("/{region}")
    public ApiResponse<Boolean> delete(@PathVariable Region region, @RequestParam LocalDate effectiveFrom) {
        rates.delete(current.getCurrentCompanyId(), region, effectiveFrom);
        return ApiResponse.success(true);
    }

    public record Change(LocalDate effectiveFrom, BigDecimal monthly) {}

    @PutMapping("/{region}")
    public ApiResponse<BigDecimal> set(@PathVariable Region region, @RequestBody Change change) {
        return ApiResponse.success(rates.set(current.getCurrentCompanyId(), region, change.effectiveFrom(), change.monthly()));
    }
}
