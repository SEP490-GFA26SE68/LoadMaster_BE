package fu.se184491.loadmaster_be.repository.monitoring;

import fu.se184491.loadmaster_be.entity.monitoring.TripReroute;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TripRerouteRepository extends JpaRepository<TripReroute, Long> {

    Optional<TripReroute> findFirstByTripIdOrderByRequestedAtDescIdDesc(Long tripId);

    Optional<TripReroute> findFirstByTripIdAndConfirmedAtIsNotNullOrderByConfirmedAtDescIdDesc(Long tripId);

    List<TripReroute> findByTripIdAndConfirmedAtIsNotNullOrderByConfirmedAtAsc(Long tripId);

    @Query(value = """
            SELECT DISTINCT ON (r.trip_id) r.*
            FROM trip_reroutes r
            WHERE r.trip_id IN (:tripIds)
              AND r.confirmed_at IS NOT NULL
            ORDER BY r.trip_id, r.confirmed_at DESC, r.id DESC
            """, nativeQuery = true)
    List<TripReroute> findLatestConfirmedByTripIds(
            @Param("tripIds") Collection<Long> tripIds
    );
}
