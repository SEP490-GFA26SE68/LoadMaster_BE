package fu.se184491.loadmaster_be.repository.route;

import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface RoutePlanRepository extends JpaRepository<RoutePlan, Long> {

    Optional<RoutePlan> findByTripIdAndIsActiveTrue(Long tripId);

    Optional<RoutePlan> findByIdAndTripCompanyId(Long id, Long companyId);

    Optional<RoutePlan> findByTripIdAndTripCompanyIdAndIsActiveTrue(Long tripId, Long companyId);

    Page<RoutePlan> findByTripIdAndTripCompanyIdOrderByPlanVersionDesc(Long tripId, Long companyId, Pageable pageable);

    List<RoutePlan> findByTripId(Long tripId);

    List<RoutePlan> findByTripIdAndRunIdOrderByCandidateLabelAsc(Long tripId, String runId);

    /**
     * Mã lần chạy của bản tuyến ứng viên (có mã lần chạy và nhãn A·B·C) lưu sau cùng của chuyến, mới nhất trước; chỉ đọc cột
     * mã lần chạy (không nạp {@code proposal_json}). Bản chỉnh tay hay bản nhân từ gợi ý đường không thuộc lần chạy nào nên
     * không được tính. Chuyến phải thuộc công ty {@code companyId}. Lấy dòng đầu bằng {@code PageRequest.of(0, 1)}.
     */
    @Query("""
        SELECT rp.runId
        FROM RoutePlan rp
        WHERE rp.trip.id = :tripId
          AND rp.trip.company.id = :companyId
          AND rp.runId IS NOT NULL
          AND rp.candidateLabel IS NOT NULL
        ORDER BY rp.id DESC
        """)
    List<String> findLatestCandidateRunIds(
            @Param("tripId") Long tripId,
            @Param("companyId") Long companyId,
            Pageable pageable
    );

    /** Các bản ứng viên (nhãn A·B·C) của một lần chạy, theo nhãn; chuyến phải thuộc công ty {@code companyId}. */
    @Query("""
        SELECT rp
        FROM RoutePlan rp
        WHERE rp.trip.id = :tripId
          AND rp.trip.company.id = :companyId
          AND rp.runId = :runId
          AND rp.candidateLabel IS NOT NULL
        ORDER BY rp.candidateLabel ASC
        """)
    List<RoutePlan> findCandidatesOfRun(
            @Param("tripId") Long tripId,
            @Param("companyId") Long companyId,
            @Param("runId") String runId
    );

    /**
     * Số bản đã duyệt của chuyến nằm ngoài một lần chạy (của lần chạy khác, hay bản chỉnh tay không thuộc lần chạy nào);
     * chỉ đếm, không nạp bản nào.
     */
    @Query("""
        SELECT COUNT(rp)
        FROM RoutePlan rp
        WHERE rp.trip.id = :tripId
          AND rp.trip.company.id = :companyId
          AND rp.approved = true
          AND (rp.runId IS NULL OR rp.runId <> :runId)
        """)
    long countApprovedOutsideRun(
            @Param("tripId") Long tripId,
            @Param("companyId") Long companyId,
            @Param("runId") String runId
    );


    /**
     * Lấy ID của các chuyến có kế hoạch tuyến đường đang hoạt động.
     * Dùng cho API danh sách chuyến để tránh truy vấn từng chuyến.
     */
    @Query("""
        SELECT DISTINCT rp.trip.id
        FROM RoutePlan rp
        WHERE rp.trip.id IN :tripIds
          AND rp.isActive = true
        """)
    List<Long> findTripIdsWithActiveRoutePlan(
            @Param("tripIds") List<Long> tripIds
    );
    @Modifying
    @Query("UPDATE RoutePlan rp SET rp.isActive = false WHERE rp.trip.id = :tripId")
    void deactivateAllByTripId(@Param("tripId") Long tripId);

    @Query("""
    SELECT rp
    FROM RoutePlan rp
            WHERE rp.trip.id IN :tripIds
      AND rp.isActive = true
    """)
    List<RoutePlan> findActiveByTripIds(
            @Param("tripIds") List<Long> tripIds
    );
}
