package fu.se184491.loadmaster_be.repository.driver;

import fu.se184491.loadmaster_be.entity.driver.UnloadConfirmation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Collection;
import java.util.Optional;

@Repository
public interface UnloadConfirmationRepository extends JpaRepository<UnloadConfirmation, Long> {

    Optional<UnloadConfirmation> findByCargoPackageId(Long packageId);

    boolean existsByCargoPackageId(Long packageId);

    @Query("SELECT DISTINCT u.cargoPackage.id FROM UnloadConfirmation u WHERE u.cargoPackage.id IN :packageIds")
    List<Long> findConfirmedPackageIds(@Param("packageIds") Collection<Long> packageIds);

    List<UnloadConfirmation> findByDeliveryStopId(Long deliveryStopId);

    long countByDeliveryStopId(Long deliveryStopId);

    boolean existsByCargoPackageIdAndDeliveryStopId(Long packageId, Long deliveryStopId);
}
