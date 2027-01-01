package fu.se184491.loadmaster_be.repository.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.entity.payroll.RegionalRate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface RegionalRateRepository extends JpaRepository<RegionalRate, Long> {
    @Query("""
            select case when
                exists (select p.id from PayrollPeriod p where p.company.id=:companyId and p.periodStart=:month and p.status=LOCKED)
                or exists (select d.id from DispatcherPayrollPeriod d where d.company.id=:companyId and d.periodStart=:month and d.status=LOCKED)
                or exists (select w.id from WarehousePayrollPeriod w where w.company.id=:companyId and w.periodStart=:month and w.status=LOCKED)
            then true else false end
            """)
    boolean hasLockedPayroll(@Param("companyId") Long companyId, @Param("month") LocalDate month);

    List<RegionalRate> findByCompanyId(Long companyId);

    Optional<RegionalRate> findFirstByCompanyIdAndRegionAndEffectiveFromGreaterThanOrderByEffectiveFromAsc(
            Long companyId, Region region, LocalDate month);

    Optional<RegionalRate> findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
            Long companyId, Region region, LocalDate month);
}
