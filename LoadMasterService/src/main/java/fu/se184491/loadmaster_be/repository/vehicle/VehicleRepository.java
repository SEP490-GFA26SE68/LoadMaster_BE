package fu.se184491.loadmaster_be.repository.vehicle;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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
public interface VehicleRepository extends JpaRepository<Vehicle, Long>, JpaSpecificationExecutor<Vehicle> {
    boolean existsByLicensePlateIgnoreCase(String licensePlate);

    Optional<Vehicle> findByLicensePlateIgnoreCase(String licensePlate);

    Page<Vehicle> findByCompanyId(Long companyId, Pageable pageable);

    Optional<Vehicle> findByIdAndCompanyId(
            Long id,
            Long companyId
    );

    long countByVehicleTypeId(Long vehicleTypeId);

    /** Khoá mọi xe của một loại xe theo mã tăng dần; nơi gọi đã khoá các chuyến dùng chúng. Không flush trước khi khoá. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
    @Query("SELECT v FROM Vehicle v WHERE v.vehicleType.id = :vehicleTypeId ORDER BY v.id")
    List<Vehicle> findByVehicleTypeIdForUpdate(@Param("vehicleTypeId") Long vehicleTypeId);

    @Query("""
    SELECT DISTINCT t.vehicle.id
    FROM Trip t
    WHERE t.company.id = :companyId
      AND t.vehicle.id IS NOT NULL
      AND t.status IN :statuses
    """)
    List<Long> findOccupiedVehicleIds(
            @Param("companyId") Long companyId,
            @Param("statuses") Collection<TripStatus> statuses
    );

    @Query("""
    SELECT v.vehicleType.id, COUNT(v.id)
    FROM Vehicle v
    WHERE v.vehicleType.id IN :typeIds
    GROUP BY v.vehicleType.id
    """)
    List<Object[]> countVehiclesByTypeIds(
            @Param("typeIds") Collection<Long> typeIds
    );
}
