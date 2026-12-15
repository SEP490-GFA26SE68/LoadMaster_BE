package fu.se184491.loadmaster_be.repository.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.entity.payroll.MinimumWage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.Optional;

public interface MinimumWageRepository extends JpaRepository<MinimumWage, Long> {
    Optional<MinimumWage> findFirstByRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
            Region region, LocalDate month);

    @Modifying
    @Query(value = """
            INSERT INTO minimum_wage_rates(region, effective_from, monthly, hourly, decree, synced_at)
            VALUES (?1, ?2, ?3, ?4, ?5, CURRENT_TIMESTAMP)
            ON CONFLICT (region, effective_from) DO UPDATE SET
                monthly = excluded.monthly, hourly = excluded.hourly,
                decree = excluded.decree, synced_at = excluded.synced_at
            """, nativeQuery = true)
    void upsert(String region, LocalDate effectiveFrom, int monthly, int hourly, String decree);
}
