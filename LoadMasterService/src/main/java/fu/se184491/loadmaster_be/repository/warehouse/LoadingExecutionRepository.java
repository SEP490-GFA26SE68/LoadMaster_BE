package fu.se184491.loadmaster_be.repository.warehouse;

import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface LoadingExecutionRepository extends JpaRepository<LoadingExecution, Long> {

    Optional<LoadingExecution> findByLoadPlanId(Long loadPlanId);

    Optional<LoadingExecution> findByLoadPlanJobTripId(Long tripId);

    List<LoadingExecution> findAllByLoadPlanJobTripId(Long tripId);

    List<LoadingExecution> findByWorkerId(Long workerId);

    boolean existsByLoadPlanIdAndStatus(Long loadPlanId, LoadingExecutionStatus status);

    boolean existsByLoadPlanJobTripIdAndStatus(Long tripId, LoadingExecutionStatus status);

    @Query("""
        SELECT e
        FROM LoadingExecution e
        WHERE e.loadPlan.id IN :planIds
        """)
    List<LoadingExecution> findAllByLoadPlanIds(
            @Param("planIds") Collection<Long> planIds
    );

    @Query("""
        SELECT e
        FROM LoadingExecution e
        JOIN FETCH e.loadPlan p
        JOIN FETCH p.job j
        WHERE j.trip.id IN :tripIds
          AND e.id = (
              SELECT MAX(e2.id)
              FROM LoadingExecution e2
              WHERE e2.loadPlan.job.trip.id = j.trip.id
          )
        """)
    List<LoadingExecution> findLatestByTripIds(
            @Param("tripIds") Collection<Long> tripIds
    );
}
