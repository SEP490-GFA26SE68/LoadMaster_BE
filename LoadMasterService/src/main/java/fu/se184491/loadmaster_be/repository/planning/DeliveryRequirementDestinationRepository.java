package fu.se184491.loadmaster_be.repository.planning;

import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DeliveryRequirementDestinationRepository
        extends JpaRepository<DeliveryRequirementDestination, Long> {

    List<DeliveryRequirementDestination> findByRequirementIdOrderBySequenceNoAsc(Long requirementId);
}
