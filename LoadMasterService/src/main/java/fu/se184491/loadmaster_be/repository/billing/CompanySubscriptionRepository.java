package fu.se184491.loadmaster_be.repository.billing;

import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.entity.billing.CompanySubscription;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface CompanySubscriptionRepository extends JpaRepository<CompanySubscription, Long>, JpaSpecificationExecutor<CompanySubscription> {
    Optional<CompanySubscription> findByCompanyId(Long companyId);
    @Query("""
        SELECT s FROM CompanySubscription s
        LEFT JOIN FETCH s.plan
        WHERE s.company.id IN :companyIds
        """)
    List<CompanySubscription> findAllByCompanyIdsWithPlan(
            @Param("companyIds") Collection<Long> companyIds
    );

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_READ)
    @org.springframework.data.jpa.repository.Query("select s from CompanySubscription s where s.company.id = :companyId")
    Optional<CompanySubscription> findByCompanyIdForEntitlement(@org.springframework.data.repository.query.Param("companyId") Long companyId);

    Optional<CompanySubscription> findByCompanyIdAndStatus(Long companyId, SubscriptionStatus status);

    boolean existsByPlanIdAndStatus(Long planId, SubscriptionStatus status);

    /**
     * Còn đăng ký nào (mọi trạng thái) trỏ tới gói: `plan_id` là khoá ngoại bắt buộc.
     */
    boolean existsByPlanId(Long planId);

    long countByPlanIdAndStatus(Long planId, SubscriptionStatus status);

    List<CompanySubscription> findByStatusAndExpiresAtBefore(SubscriptionStatus status, LocalDateTime dateTime);

    long countByStatus(SubscriptionStatus status);

    long countByStatusAndExpiresAtBetween(SubscriptionStatus status, LocalDateTime start, LocalDateTime end);
}
