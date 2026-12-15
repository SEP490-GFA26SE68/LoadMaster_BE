package fu.se184491.loadmaster_be.controller.company;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.response.payroll.RegionalRateResponse;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.payroll.MinimumWageSyncService;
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
    private final MinimumWageSyncService wageSync;

    @PostMapping("/sync")
    public ApiResponse<Boolean> sync() {
        current.getCurrentCompanyId();
        wageSync.sync();
        return ApiResponse.success(true);
    }

    @GetMapping
    public ApiResponse<Map<Region, BigDecimal>> list(@RequestParam LocalDate month) {
        return ApiResponse.success(rates.list(current.getCurrentCompanyId(), month));
    }

    @GetMapping("/settings")
    public ApiResponse<List<RegionalRateResponse>> settings(@RequestParam LocalDate month) {
        return ApiResponse.success(rates.settings(current.getCurrentCompanyId(), month));
    }

    public record Reset(LocalDate effectiveFrom) {}

    @PostMapping("/reset")
    public ApiResponse<Boolean> reset(@RequestBody Reset request) {
        rates.reset(current.getCurrentCompanyId(), request.effectiveFrom());
        return ApiResponse.success(true);
    }

    @DeleteMapping("/{region}")
    public ApiResponse<Boolean> delete(@PathVariable Region region, @RequestParam LocalDate effectiveFrom) {
        rates.delete(current.getCurrentCompanyId(), region, effectiveFrom);
        return ApiResponse.success(true);
    }

    public record Change(LocalDate effectiveFrom, BigDecimal monthly, BigDecimal hourly) {}

    @PutMapping("/{region}")
    public ApiResponse<BigDecimal> set(@PathVariable Region region, @RequestBody Change change) {
        return ApiResponse.success(rates.set(current.getCurrentCompanyId(), region,
                change.effectiveFrom(), change.monthly(), change.hourly()));
    }
}
