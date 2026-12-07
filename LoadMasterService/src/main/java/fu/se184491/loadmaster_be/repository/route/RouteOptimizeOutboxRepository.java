package fu.se184491.loadmaster_be.repository.route;

import fu.se184491.loadmaster_be.entity.route.RouteOptimizeOutbox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface RouteOptimizeOutboxRepository extends JpaRepository<RouteOptimizeOutbox, Long> {

    List<RouteOptimizeOutbox> findTop50ByPublishedAtIsNullOrderByIdAsc();

    boolean existsByJobUuidAndPublishedAtIsNull(String jobUuid);
}
