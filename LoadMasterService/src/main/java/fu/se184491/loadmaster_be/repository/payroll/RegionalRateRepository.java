package fu.se184491.loadmaster_be.repository.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.entity.payroll.RegionalRate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Optional;

public interface RegionalRateRepository extends JpaRepository<RegionalRate, Long> {
    Optional<RegionalRate> findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
            Long companyId, Region region, LocalDate month);
}
