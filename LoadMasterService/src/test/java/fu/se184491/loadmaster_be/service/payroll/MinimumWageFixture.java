package fu.se184491.loadmaster_be.service.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.entity.payroll.MinimumWage;
import fu.se184491.loadmaster_be.repository.payroll.MinimumWageRepository;

import java.time.LocalDate;
import java.util.Optional;

import static org.mockito.Mockito.*;

public final class MinimumWageFixture {
    private MinimumWageFixture() {}

    public static MinimumWageRepository history() {
        var repo = mock(MinimumWageRepository.class);
        lenient().when(repo.findFirstByRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(any(), any()))
                .thenAnswer(call -> {
                    Region region = call.getArgument(0);
                    LocalDate month = call.getArgument(1);
                    boolean newer = month.getYear() >= 2027;
                    int[] monthly = newer ? new int[]{5700000,5080000,4450000,4040000}
                            : new int[]{5310000,4730000,4140000,3700000};
                    int[] hourly = newer ? new int[]{27400,24400,21400,19400} : new int[]{25500,22700,20000,17800};
                    return Optional.of(new MinimumWage(region, LocalDate.of(newer ? 2027 : 2026,1,1),
                            monthly[region.ordinal()], hourly[region.ordinal()], newer ? "399" : "293"));
                });
        return repo;
    }
}
