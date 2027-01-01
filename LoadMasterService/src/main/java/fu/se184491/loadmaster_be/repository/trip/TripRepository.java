package fu.se184491.loadmaster_be.repository.trip;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TripRepository extends
        JpaRepository<Trip, Long>,
        JpaSpecificationExecutor<Trip> {
    Optional<Trip> findByTripCode(String tripCode);

    List<Trip> findByCompanyId(Long companyId);

    @Query("select distinct t.driver.id from Trip t where t.company.id = :companyId " +
            "and t.driver is not null and t.status in :statuses")
    List<Long> findAssignedDriverIds(@Param("companyId") Long companyId,
                                     @Param("statuses") Collection<TripStatus> statuses);

    List<Trip> findByCompanyIdAndStatus(Long companyId, TripStatus status);

    List<Trip> findByCompanyIdAndStatusAndCompletedAtGreaterThanEqualAndCompletedAtLessThan(
            Long companyId,
            TripStatus status,
            java.time.LocalDateTime start,
            java.time.LocalDateTime end
    );

    List<Trip> findByCompanyIdAndStatusAndCompletedAtIsNull(Long companyId, TripStatus status);

    List<Trip> findByDriver_IdOrderByDepartureTimeDesc(Long driverId);

    List<Trip> findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(Long driverId, Long companyId);



    Optional<Trip> findByIdAndCompanyId(Long id, Long companyId);

    Optional<Trip> findByTripCodeAndCompanyId(String tripCode, Long companyId);
    boolean existsByVehicleIdAndStatusIn(
            Long vehicleId,
            Collection<TripStatus> statuses
    );

    boolean existsByVehicleId(Long vehicleId);

    List<Trip> findByVehicleIdAndStatusIn(Long vehicleId, Collection<TripStatus> statuses);

    List<Trip> findByVehicle_VehicleType_IdAndStatusIn(Long vehicleTypeId, Collection<TripStatus> statuses);

    Page<Trip> findByCompanyId(Long companyId, Pageable pageable);

    /** Chuyến của công ty có giờ xuất phát trong [start, end). */
    @Query("""
            SELECT t
            FROM Trip t
            LEFT JOIN FETCH t.vehicle
            LEFT JOIN FETCH t.driver
            WHERE t.company.id = :companyId
              AND t.departureTime >= :start
              AND t.departureTime < :end
            """)
    List<Trip> findDepartingBetween(
            @Param("companyId") Long companyId,
            @Param("start") java.time.LocalDateTime start,
            @Param("end") java.time.LocalDateTime end
    );

    /**
     * Khoá dòng chuyến tới hết transaction: các lệnh đổi trạng thái chuyến chạy lần lượt. Không flush trước khi khoá:
     * chuyến đọc trước đó (cột JSON luôn bị coi là đã sửa) sẽ ghi đè trạng thái lệnh khác vừa ghi.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
    @Query("SELECT t FROM Trip t WHERE t.id = :tripId")
    Optional<Trip> findByIdForUpdate(@Param("tripId") Long tripId);

    /**
     * Khoá mọi chuyến dùng một xe, ở một trong các trạng thái đó, theo mã tăng dần. Không flush trước khi khoá (như trên).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
    @Query("""
        SELECT t
        FROM Trip t
        WHERE t.company.id = :companyId
          AND t.vehicle.id = :vehicleId
          AND t.status IN :statuses
        ORDER BY t.id
        """)
    List<Trip> findByVehicleIdForUpdate(
            @Param("companyId") Long companyId,
            @Param("vehicleId") Long vehicleId,
            @Param("statuses") Collection<TripStatus> statuses
    );

    /** Như trên, cho mọi chuyến dùng xe thuộc một loại xe. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
    @Query("""
        SELECT t
        FROM Trip t
        WHERE t.company.id = :companyId
          AND t.vehicle.id IN (SELECT v.id FROM Vehicle v WHERE v.vehicleType.id = :vehicleTypeId)
          AND t.status IN :statuses
        ORDER BY t.id
        """)
    List<Trip> findByVehicleTypeIdForUpdate(
            @Param("companyId") Long companyId,
            @Param("vehicleTypeId") Long vehicleTypeId,
            @Param("statuses") Collection<TripStatus> statuses
    );

    /** Khoá các chuyến theo mã tăng dần. Không flush trước khi khoá (như trên). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
    @Query("SELECT t FROM Trip t WHERE t.id IN :tripIds ORDER BY t.id")
    List<Trip> findAllByIdForUpdate(@Param("tripIds") Collection<Long> tripIds);

    /** Như trên, cho mọi chuyến có kiện thuộc một loại kiện (kiện của yêu cầu giao, hoặc của đơn hàng ở điểm giao). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
    @Query("""
        SELECT t
        FROM Trip t
        WHERE t.company.id = :companyId
          AND t.status IN :statuses
          AND (t.id IN (SELECT rt.id FROM DeliveryRequirement r JOIN r.trip rt JOIN r.packages rp
                        WHERE rp.packageType.id = :packageTypeId)
               OR t.id IN (SELECT st.id FROM CargoPackage p JOIN p.order o JOIN o.deliveryStop s JOIN s.trip st
                           WHERE p.packageType.id = :packageTypeId))
        ORDER BY t.id
        """)
    List<Trip> findByPackageTypeIdForUpdate(
            @Param("companyId") Long companyId,
            @Param("packageTypeId") Long packageTypeId,
            @Param("statuses") Collection<TripStatus> statuses
    );

    /** Mã các chuyến mà {@link #findByPackageTypeIdForUpdate} khoá; không khoá gì. */
    @Query("""
        SELECT t.id
        FROM Trip t
        WHERE t.company.id = :companyId
          AND t.status IN :statuses
          AND (t.id IN (SELECT rt.id FROM DeliveryRequirement r JOIN r.trip rt JOIN r.packages rp
                        WHERE rp.packageType.id = :packageTypeId)
               OR t.id IN (SELECT st.id FROM CargoPackage p JOIN p.order o JOIN o.deliveryStop s JOIN s.trip st
                           WHERE p.packageType.id = :packageTypeId))
        """)
    List<Long> findIdsByPackageType(
            @Param("companyId") Long companyId,
            @Param("packageTypeId") Long packageTypeId,
            @Param("statuses") Collection<TripStatus> statuses
    );

    /** Mã chuyến của điểm giao mà một đơn hàng thuộc về (không có, hoặc một). */
    @Query("""
        SELECT t.id
        FROM TransportOrder o
        JOIN o.deliveryStop s
        JOIN s.trip t
        WHERE o.id = :orderId
          AND t.company.id = :companyId
          AND t.status IN :statuses
        """)
    List<Long> findIdsByOrder(
            @Param("companyId") Long companyId,
            @Param("orderId") Long orderId,
            @Param("statuses") Collection<TripStatus> statuses
    );

    /**
     * Khóa chuyến trong transaction khi gán yêu cầu giao.
     * Giúp các request gán cùng một chuyến được xử lý tuần tự.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT t
        FROM Trip t
        WHERE t.id = :tripId
          AND t.company.id = :companyId
        """)
    Optional<Trip> findByIdAndCompanyIdForUpdate(
            @Param("tripId") Long tripId,
            @Param("companyId") Long companyId
    );

    /** Số chuyến theo trạng thái. */
    interface StatusCount {

        TripStatus getStatus();

        Long getTotal();
    }

    /** Số chuyến của công ty có giờ xuất phát trong [start, end), theo trạng thái. Chỉ đọc. */
    @Query("""
        SELECT t.status AS status, COUNT(t) AS total
        FROM Trip t
        WHERE t.company.id = :companyId
          AND t.departureTime >= :start
          AND t.departureTime < :end
        GROUP BY t.status
        """)
    List<StatusCount> countDepartingBetweenByStatus(
            @Param("companyId") Long companyId,
            @Param("start") java.time.LocalDateTime start,
            @Param("end") java.time.LocalDateTime end
    );

    @Query("""
            SELECT t
            FROM Trip t
            LEFT JOIN FETCH t.vehicle v
            LEFT JOIN FETCH v.vehicleType
            LEFT JOIN FETCH t.driver
            WHERE t.company.id = :companyId
              AND t.status = :status
            """)
    List<Trip> findDispatcherBoardTrips(
            @Param("companyId") Long companyId,
            @Param("status") TripStatus status
    );
}
