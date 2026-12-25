package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface LoadPlanRepository extends JpaRepository<LoadPlan, Long> {

    Optional<LoadPlan> findFirstByJobTripIdAndApprovedTrueOrderByIdDesc(Long tripId);

    List<LoadPlan> findByJobTripCompanyIdAndApprovedTrue(Long companyId);

    @Modifying
    @Query("UPDATE LoadPlan p SET p.approved = false WHERE p.approved = true"
            + " AND p.job.id IN (SELECT j.id FROM OptimizationJob j WHERE j.trip.id = :tripId)")
    int unapproveAllByTripId(@Param("tripId") Long tripId);

    /**
     * Mọi phương án của chuyến thành lỗi thời (hàng, xe hoặc điểm giao vừa đổi) và thôi là bản duyệt: kho không xếp theo phương án
     * tính cho đầu vào cũ.
     */
    @Modifying
    // Match Python approval's ascending Plan locks, including writers that do not hold Trip.
    @Query(value = """
            WITH locked_plans AS MATERIALIZED (
                SELECT p.id FROM load_plans p
                WHERE p.job_id IN (SELECT j.id FROM optimization_jobs j WHERE j.trip_id = :tripId)
                ORDER BY p.id FOR UPDATE
            )
            UPDATE load_plans p SET is_stale = true, is_approved = false
            FROM locked_plans locked WHERE p.id = locked.id
            """, nativeQuery = true)
    int markStaleByTripId(@Param("tripId") Long tripId);

    /**
     * Cho lỗi thời các phương án còn hiệu lực không còn đúng với chuyến: tính cho xe khác, tập kiện (đã xếp cộng chưa xếp) khác
     * tập kiện của chuyến, hay có kiện xếp cho điểm giao không phải của nó. Trả số phương án vừa đánh dấu.
     *
     * <p>Kiện của chuyến đọc như {@code TripPackageResolver}: theo yêu cầu giao, cộng đường cũ qua đơn vận chuyển. Bản chỉnh tay
     * không chép danh sách kiện chưa xếp nên lấy của phương án nguồn cùng job. Job cũ không ghi xe thì không so xe.
     */
    @Modifying
    @Query(value = """
            WITH RECURSIVE locked_plans AS MATERIALIZED (
                SELECT p.id, p.job_id, p.is_stale FROM load_plans p
                WHERE p.job_id IN (SELECT j.id FROM optimization_jobs j WHERE j.trip_id = :tripId)
                ORDER BY p.id FOR UPDATE
            ), fresh AS (
                SELECT id, job_id FROM locked_plans WHERE is_stale IS NOT TRUE
            ), cargo AS (
                SELECT p.id AS package_id, s.id AS stop_id
                FROM delivery_requirements r
                JOIN delivery_requirement_packages rp ON rp.delivery_requirement_id = r.id
                JOIN packages p ON p.id = rp.package_id
                LEFT JOIN delivery_stops s ON s.delivery_requirement_id = r.id AND s.trip_id = r.trip_id
                    AND (s.requirement_destination_id IS NULL OR p.requirement_destination_id IS NULL
                         OR s.requirement_destination_id = p.requirement_destination_id)
                WHERE r.trip_id = :tripId
                UNION
                SELECT p.id, s.id
                FROM packages p
                JOIN orders o ON o.id = p.order_id
                JOIN delivery_stops s ON s.id = o.delivery_stop_id
                WHERE s.trip_id = :tripId
            ), lineage AS (
                SELECT f.id AS plan_id, f.id AS source_id, f.job_id FROM fresh f
                UNION
                SELECT l.plan_id, parent.id, l.job_id
                FROM lineage l
                JOIN load_plans child ON child.id = l.source_id
                JOIN load_plans parent ON parent.id = child.parent_plan_id AND parent.job_id = l.job_id
            ), planned AS (
                SELECT f.id AS plan_id, pp.package_id
                FROM fresh f JOIN package_placements pp ON pp.load_plan_id = f.id
                WHERE pp.package_id IS NOT NULL
                UNION
                SELECT l.plan_id, up.package_id
                FROM lineage l JOIN unplaced_packages up ON up.load_plan_id = l.source_id
                WHERE up.package_id IS NOT NULL
            )
            UPDATE load_plans p SET is_stale = true, is_approved = false
            FROM fresh f
            JOIN optimization_jobs j ON j.id = f.job_id
            JOIN trips t ON t.id = j.trip_id
            WHERE p.id = f.id AND (
                (j.vehicle_id IS NOT NULL AND j.vehicle_id IS DISTINCT FROM t.vehicle_id)
                OR EXISTS (SELECT 1 FROM cargo c WHERE NOT EXISTS (
                    SELECT 1 FROM planned k WHERE k.plan_id = f.id AND k.package_id = c.package_id))
                OR EXISTS (SELECT 1 FROM planned k WHERE k.plan_id = f.id AND NOT EXISTS (
                    SELECT 1 FROM cargo c WHERE c.package_id = k.package_id))
                OR EXISTS (SELECT 1 FROM package_placements pp
                    WHERE pp.load_plan_id = f.id AND pp.package_id IS NOT NULL AND pp.stop_zone_id IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM cargo c
                          WHERE c.package_id = pp.package_id AND c.stop_id = pp.stop_zone_id))
            )
            """, nativeQuery = true)
    int markStaleWhereTripDiffers(@Param("tripId") Long tripId);

    /**
     * Số phương án còn hiệu lực (chưa lỗi thời) của chuyến thuộc một job ở một trong các trạng thái
     * {@code jobStatuses} — khác 0 là điều kiện để "Chạy lại tối ưu". Chỉ đọc.
     */
    @Query("""
        SELECT COUNT(p)
        FROM LoadPlan p
        JOIN p.job j
        WHERE j.trip.id = :tripId
          AND j.status IN :jobStatuses
          AND (p.stale IS NULL OR p.stale = false)
        """)
    long countFreshPlansOfTrip(
            @Param("tripId") Long tripId,
            @Param("jobStatuses") java.util.Collection<fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus> jobStatuses
    );

    /**
     * Mã các chuyến của công ty ở trạng thái {@code tripStatus} có phương án còn hiệu lực mà chưa phương án nào được
     * duyệt. Chỉ đọc.
     */
    @Query("""
        SELECT DISTINCT t.tripCode
        FROM LoadPlan p
        JOIN p.job j
        JOIN j.trip t
        WHERE t.company.id = :companyId
          AND t.status = :tripStatus
          AND (p.stale IS NULL OR p.stale = false)
          AND NOT EXISTS (
              SELECT 1 FROM LoadPlan q
              WHERE q.job.trip = t
                AND q.approved = true)
        """)
    List<String> findTripCodesAwaitingApproval(
            @Param("companyId") Long companyId,
            @Param("tripStatus") TripStatus tripStatus
    );

    /**
     * Mã các chuyến của công ty ở trạng thái {@code tripStatus} có phương án lỗi thời và không còn phương án nào còn
     * hiệu lực. Chỉ đọc.
     */
    @Query("""
        SELECT DISTINCT t.tripCode
        FROM LoadPlan p
        JOIN p.job j
        JOIN j.trip t
        WHERE t.company.id = :companyId
          AND t.status = :tripStatus
          AND p.stale = true
          AND NOT EXISTS (
              SELECT 1 FROM LoadPlan q
              WHERE q.job.trip = t
                AND (q.stale IS NULL OR q.stale = false))
        """)
    List<String> findTripCodesWithOnlyStalePlans(
            @Param("companyId") Long companyId,
            @Param("tripStatus") TripStatus tripStatus
    );

    @Query("""
    SELECT j.trip.id, p.volumeUtilization
    FROM LoadPlan p
    JOIN p.job j
    WHERE j.trip.company.id = :companyId
      AND j.trip.id IN :tripIds
      AND p.approved = true
      AND p.id = (
          SELECT MAX(p2.id)
          FROM LoadPlan p2
          JOIN p2.job j2
          WHERE j2.trip.id = j.trip.id
            AND p2.approved = true
      )
    """)
    List<Object[]> findDashboardApprovedFillByTripIds(
            @Param("companyId") Long companyId,
            @Param("tripIds") List<Long> tripIds
    );

    @Query("""
        SELECT p FROM LoadPlan p
        LEFT JOIN FETCH p.job
        WHERE p.id IN :ids
        """)
    List<LoadPlan> findAllByIdsWithJob(
            @Param("ids") Collection<Long> ids
    );

    @Query("""
        SELECT p
        FROM LoadPlan p
        JOIN FETCH p.job j
        WHERE j.trip.id IN :tripIds
          AND p.approved = true
          AND p.id = (
              SELECT MAX(p2.id)
              FROM LoadPlan p2
              WHERE p2.job.trip.id = j.trip.id
                AND p2.approved = true
          )
        """)
    List<LoadPlan> findLatestApprovedByTripIds(
            @Param("tripIds") Collection<Long> tripIds
    );
}
