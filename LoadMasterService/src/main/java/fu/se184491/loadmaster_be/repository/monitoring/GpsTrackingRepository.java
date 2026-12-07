package fu.se184491.loadmaster_be.repository.monitoring;

import fu.se184491.loadmaster_be.entity.monitoring.GpsTracking;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface GpsTrackingRepository extends JpaRepository<GpsTracking, Long> {

    Optional<GpsTracking> findFirstByTripIdOrderByRecordedAtDescIdDesc(Long tripId);

    List<GpsTracking> findByTripIdOrderByRecordedAtAsc(Long tripId);

    @Query(value = """
            SELECT DISTINCT ON (g.trip_id) g.*
            FROM gps_tracking g
            WHERE g.trip_id IN (:tripIds)
            ORDER BY g.trip_id, g.recorded_at DESC NULLS LAST, g.id DESC
            """, nativeQuery = true)
    List<GpsTracking> findLatestByTripIds(
            @Param("tripIds") Collection<Long> tripIds
    );
}
