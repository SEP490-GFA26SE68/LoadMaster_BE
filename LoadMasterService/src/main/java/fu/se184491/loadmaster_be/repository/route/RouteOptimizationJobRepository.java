package fu.se184491.loadmaster_be.repository.route;

import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizationJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface RouteOptimizationJobRepository extends JpaRepository<RouteOptimizationJob, Long> {

    Optional<RouteOptimizationJob> findByJobUuid(String jobUuid);

    @Query("SELECT j FROM RouteOptimizationJob j JOIN FETCH j.trip WHERE j.jobUuid = :jobUuid")
    Optional<RouteOptimizationJob> findByJobUuidWithTrip(@Param("jobUuid") String jobUuid);

    Optional<RouteOptimizationJob> findByJobUuidAndCompanyId(String jobUuid, Long companyId);

    List<RouteOptimizationJob> findByTripIdAndStatusIn(Long tripId, Collection<RouteOptimizationJobStatus> statuses);

    @Query("""
            SELECT j FROM RouteOptimizationJob j JOIN FETCH j.trip
            WHERE j.status = :status
              AND j.nextAttemptAt IS NOT NULL
              AND j.nextAttemptAt <= :now
            ORDER BY j.nextAttemptAt ASC
            """)
    List<RouteOptimizationJob> findDueRetries(
            @Param("status") RouteOptimizationJobStatus status,
            @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE RouteOptimizationJob j
            SET j.status = :running,
                j.startedAt = :now,
                j.updatedAt = :now
            WHERE j.jobUuid = :jobUuid
              AND j.status IN :openStatuses
            """)
    int claimRunning(
            @Param("jobUuid") String jobUuid,
            @Param("now") LocalDateTime now,
            @Param("running") RouteOptimizationJobStatus running,
            @Param("openStatuses") Collection<RouteOptimizationJobStatus> openStatuses);
}
