package fu.se184491.loadmaster_be.repository.cargo;

import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface CargoPackageRepository extends JpaRepository<CargoPackage, Long>, JpaSpecificationExecutor<CargoPackage> {

    List<CargoPackage> findByOrderId(Long orderId);

    Optional<CargoPackage> findByIdAndCompany_Id(Long id, Long companyId);

    List<CargoPackage> findByCompany_IdAndSourcePackageCodeIgnoreCase(Long companyId, String sourcePackageCode);

    long countByCompany_IdAndSourcePackageCodeIgnoreCase(Long companyId, String sourcePackageCode);

    // Scalar IDs keep package entities unloaded until the locking query acquires the rows.
    @Query("select p.id from DeliveryRequirement r join r.packages p where r.id = :requirementId order by p.id")
    List<Long> findIdsByRequirementId(@Param("requirementId") Long requirementId);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from CargoPackage p where p.id in :ids order by p.id")
    List<CargoPackage> findAllByIdForUpdate(@Param("ids") List<Long> ids);

    /** Mã kiện nếu kiện thuộc công ty, chưa nạp kiện (rỗng khi không có). */
    @Query("select p.id from CargoPackage p where p.id = :id and p.company.id = :companyId")
    List<Long> findIdsByCompany(@Param("companyId") Long companyId, @Param("id") Long id);

    /** Mã các kiện của công ty cùng mã nguồn (không phân biệt hoa thường), chưa nạp kiện. */
    @Query("""
            select p.id from CargoPackage p
            where p.company.id = :companyId and upper(p.sourcePackageCode) = upper(:sourcePackageCode)
            order by p.id
            """)
    List<Long> findIdsBySourceCode(@Param("companyId") Long companyId, @Param("sourcePackageCode") String sourcePackageCode);

    /** Khoá các kiện thuộc một loại kiện, trừ kiện ở các trạng thái {@code except}. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select p from CargoPackage p
            where p.company.id = :companyId and p.packageType.id = :packageTypeId and p.status not in :except
            order by p.id
            """)
    List<CargoPackage> findByPackageTypeIdForUpdate(
            @Param("companyId") Long companyId,
            @Param("packageTypeId") Long packageTypeId,
            @Param("except") Collection<PackageStatus> except
    );

    interface PackageTripRow {
        Long getPackageId();

        Long getTripId();
    }

    /** Chuyến (ở một trong các trạng thái đó) giữ kiện qua yêu cầu giao. */
    @Query("""
            select p.id as packageId, t.id as tripId
            from DeliveryRequirement r join r.trip t join r.packages p
            where p.id in :packageIds and t.company.id = :companyId and t.status in :statuses
            """)
    List<PackageTripRow> findTripsByRequirement(
            @Param("companyId") Long companyId,
            @Param("packageIds") Collection<Long> packageIds,
            @Param("statuses") Collection<TripStatus> statuses
    );

    /** Như trên, qua đơn hàng của điểm giao. */
    @Query("""
            select p.id as packageId, t.id as tripId
            from CargoPackage p join p.order o join o.deliveryStop s join s.trip t
            where p.id in :packageIds and t.company.id = :companyId and t.status in :statuses
            """)
    List<PackageTripRow> findTripsByOrder(
            @Param("companyId") Long companyId,
            @Param("packageIds") Collection<Long> packageIds,
            @Param("statuses") Collection<TripStatus> statuses
    );

    Optional<CargoPackage> findByQrToken(String qrToken);

    boolean existsByQrToken(String qrToken);

    boolean existsByTrackingBarcode(String trackingBarcode);

    boolean existsByPackageCode(String packageCode);

    List<CargoPackage> findByOrderDeliveryStopId(Long stopId);

    List<CargoPackage> findAllByIdInAndOrderCompanyId(List<Long> ids, Long companyId);

    List<CargoPackage> findByOrderDeliveryStopTripIdOrderByIdAsc(Long tripId);


    interface DroppedRequirementCount {
        Long getRequirementId();

        Long getDroppedCount();
    }

    @Query(value = """
            SELECT
                p.dropped_requirement_id AS "requirementId",
                COUNT(*) AS "droppedCount"
            FROM public.packages p
            JOIN public.delivery_requirements dr
              ON dr.id = p.dropped_requirement_id
            WHERE dr.company_id = :companyId
              AND p.company_id = :companyId
              AND p.dropped_requirement_id IN (:requirementIds)
            GROUP BY p.dropped_requirement_id
            """, nativeQuery = true)
    List<DroppedRequirementCount> countDroppedByRequirementIds(
            @Param("companyId") Long companyId,
            @Param("requirementIds") Collection<Long> requirementIds
    );

    /**
     * Kiện của một điểm giao, theo liên kết điểm giao → yêu cầu giao → kiện.
     */
    @Query("""
            SELECT DISTINCT p
            FROM DeliveryStop s
            JOIN s.deliveryRequirement r
            JOIN r.packages p
            WHERE s.id = :stopId
              AND (s.requirementDestination IS NULL
                   OR p.requirementDestination IS NULL
                   OR p.requirementDestination.id = s.requirementDestination.id)
            ORDER BY p.id
            """)
    List<CargoPackage> findByRequirementStopId(@Param("stopId") Long stopId);

    /**
     * Kiện của mọi yêu cầu giao đang gán vào chuyến.
     */
    @Query("""
            SELECT DISTINCT p
            FROM DeliveryRequirement r
            JOIN r.packages p
            WHERE r.trip.id = :tripId
            ORDER BY p.id
            """)
    List<CargoPackage> findByRequirementTripId(@Param("tripId") Long tripId);

    /**
     * Số kiện OptimizeService sẽ đọc cho chuyến: cùng phép nối với bước dựng đầu vào của nó
     * (kiện của yêu cầu giao thuộc chuyến, có điểm giao của chính yêu cầu đó trên chuyến), mỗi dòng nối là một kiện.
     */
    @Query("""
            SELECT COUNT(DISTINCT p)
            FROM DeliveryStop s
            JOIN s.deliveryRequirement r
            JOIN r.packages p
            WHERE r.trip.id = :tripId AND s.trip.id = :tripId
              AND (s.requirementDestination IS NULL
                   OR p.requirementDestination IS NULL
                   OR p.requirementDestination.id = s.requirementDestination.id)
            """)
    long countPackagesSentToOptimizer(@Param("tripId") Long tripId);

    /**
     * Mã các kiện của {@link #countPackagesSentToOptimizer(Long)}, theo đúng thứ tự OptimizeService đọc: điểm giao
     * trước, rồi mã kiện.
     */
    @Query("""
            SELECT p.id
            FROM DeliveryStop s
            JOIN s.deliveryRequirement r
            JOIN r.packages p
            WHERE r.trip.id = :tripId AND s.trip.id = :tripId
              AND (s.requirementDestination IS NULL
                   OR p.requirementDestination IS NULL
                   OR p.requirementDestination.id = s.requirementDestination.id)
            ORDER BY s.stopSequence, p.id
            """)
    List<Long> findIdsSentToOptimizer(@Param("tripId") Long tripId);

    /**
     * Số kiện kho đã bỏ khỏi chuyến (thiếu, hỏng) khi chúng còn thuộc yêu cầu giao này.
     */
    long countByDroppedRequirementId(Long requirementId);

    interface TripPackageRow {
        Long getTripId();

        Long getPackageId();

        PackageStatus getPackageStatus();

        BigDecimal getActualWeightKg();
    }

    @Query("""

            SELECT
        r.trip.id AS tripId,
        p.id AS packageId,
        p.status AS packageStatus,
        p.actualWeightKg AS actualWeightKg
    FROM DeliveryRequirement r
    JOIN r.packages p
    WHERE r.trip.id IN :tripIds
    """)
    List<TripPackageRow> findDashboardPackagesByRequirementTripIds(
            @Param("tripIds") Collection<Long> tripIds
    );

    @Query("""
    SELECT
        s.trip.id AS tripId,
        p.id AS packageId,
        p.status AS packageStatus,
        p.actualWeightKg AS actualWeightKg
    FROM CargoPackage p
    JOIN p.order o
    JOIN o.deliveryStop s
    WHERE s.trip.id IN :tripIds
    """)
    List<TripPackageRow> findDashboardPackagesByOrderTripIds(
            @Param("tripIds") Collection<Long> tripIds
    );

    interface DashboardStopPackageRow {
        Long getStopId();
        Long getPackageId();
        PackageStatus getPackageStatus();
    }

    @Query("""
    SELECT
        s.id AS stopId,
        p.id AS packageId,
        p.status AS packageStatus
    FROM DeliveryStop s
    JOIN s.deliveryRequirement r
    JOIN r.packages p
    WHERE s.id IN :stopIds
    """)
    List<DashboardStopPackageRow> findDashboardRequirementStopPackages(
            @Param("stopIds") Collection<Long> stopIds
    );

    @Query("""
    SELECT
        s.id AS stopId,
        p.id AS packageId,
        p.status AS packageStatus
    FROM CargoPackage p
    JOIN p.order o
    JOIN o.deliveryStop s
    WHERE s.id IN :stopIds
    """)
    List<DashboardStopPackageRow> findDashboardOrderStopPackages(
            @Param("stopIds") Collection<Long> stopIds
    );

    @Query("""
        SELECT p
        FROM CargoPackage p
        LEFT JOIN FETCH p.packageType
        WHERE p.company.id = :companyId
          AND p.id IN :ids
        """)
    List<CargoPackage> findAllByCompanyIdAndIdsWithType(
            @Param("companyId") Long companyId,
            @Param("ids") Collection<Long> ids
    );
}
