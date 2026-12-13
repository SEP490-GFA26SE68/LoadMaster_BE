package fu.se184491.loadmaster_be.repository.planning;

import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DeliveryRequirementFileRepository extends JpaRepository<DeliveryRequirementFile, Long> {

    Optional<DeliveryRequirementFile> findByRequirementId(Long requirementId);

    boolean existsByRequirementId(Long requirementId);
}
