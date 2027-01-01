package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface OptimizationJobRepository extends JpaRepository<OptimizationJob, Long> {

    Optional<OptimizationJob> findByJobUuid(String jobUuid);

    /** Chuyến có job ở một trong các trạng thái đó không (chỉ đọc; thẻ chạy tối ưu của trợ lý hỏi job chưa kết thúc). */
    boolean existsByTripIdAndStatusIn(Long tripId, java.util.Collection<fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus> statuses);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select j from OptimizationJob j where j.jobUuid = :reference")
    Optional<OptimizationJob> findByJobUuidForUpdate(@org.springframework.data.repository.query.Param("reference") String reference);

    /** Khoá các job có execution_generation của chuyến, ở một trong các trạng thái đó (lệnh đổi thứ tự điểm giao). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("""
            select j from OptimizationJob j
            where j.trip.id = :tripId and j.executionGeneration is not null and j.status in :statuses order by j.id
            """)
    java.util.List<OptimizationJob> findFencedByTripIdForUpdate(
            @org.springframework.data.repository.query.Param("tripId") Long tripId,
            @org.springframework.data.repository.query.Param("statuses") java.util.Collection<fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus> statuses);

    /** Job kiểu cũ (không có execution_generation) của chuyến, ở một trong các trạng thái đó; chỉ đọc, không khoá. */
    @org.springframework.data.jpa.repository.Query("""
            select j from OptimizationJob j
            where j.trip.id = :tripId and j.executionGeneration is null and j.status in :statuses order by j.id
            """)
    java.util.List<OptimizationJob> findLegacyByTripId(
            @org.springframework.data.repository.query.Param("tripId") Long tripId,
            @org.springframework.data.repository.query.Param("statuses") java.util.Collection<fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus> statuses);
}
