package fu.se184491.loadmaster_be.repository.vehicle;

import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface VehicleTypeRepository extends JpaRepository<VehicleType, Long> {
    Page<VehicleType> findByCompanyId(Long companyId, Pageable pageable);
    Page<VehicleType> findAllByCompanyId(
            Long companyId,
            Pageable pageable
    );

    Page<VehicleType> findAllByCompanyIdAndNameContainingIgnoreCase(
            Long companyId,
            String name,
            Pageable pageable
    );
    Optional<VehicleType> findByIdAndCompanyId(
            Long id,
            Long companyId
    );

    @Query("""
    SELECT DISTINCT vt
    FROM VehicleType vt
    LEFT JOIN FETCH vt.obstacles
    WHERE vt.id IN :typeIds
      AND vt.company.id = :companyId
    """)
    List<VehicleType> findAllWithObstaclesByIds(
            @Param("companyId") Long companyId,
            @Param("typeIds") Collection<Long> typeIds
    );
}
