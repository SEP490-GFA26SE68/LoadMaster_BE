package fu.se184491.loadmaster_be.repository.optimization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.DataWarningResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobLayoutResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobStatusResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.SmallerVehicleResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.UnplacedPackageResponse;
import fu.se184491.loadmaster_be.dto.response.trip.ScheduleConflict;
import fu.se184491.loadmaster_be.service.cargo.CargoMarks;
import fu.se184491.loadmaster_be.service.optimization.manual.ManualLayoutValidator;
import fu.se184491.loadmaster_be.service.trip.VehicleScheduleConflicts;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.TimeZone;

/**
 * Đọc phương án xếp hàng bằng SQL thuần.
 *
 * <p>Các bảng {@code load_plans}, {@code package_placements}, {@code unplaced_packages},
 * {@code optimization_jobs} do dịch vụ tối ưu (Python) ghi: toạ độ là số thập phân, mã thuật
 * toán và mã lý do có giá trị ngoài enum của Java. Đọc qua entity JPA sẽ cắt số hoặc lỗi enum,
 * nên lớp này đọc thẳng cột và giữ chuỗi như đã lưu.</p>
 */
@Repository
@RequiredArgsConstructor
public class LoadPlanReadRepository {

    /** Chủ của một job: chuyến và công ty của chuyến. */
    public record JobOwner(Long jobId, String jobUuid, Long tripId, Long companyId) {
    }

    /** Phương án kèm mã công ty của chuyến. */
    public record PlanWithCompany(LoadPlanDetailResponse plan, Long companyId) {
    }

    public record PlacementRow(Long planId, PlacementDetailResponse placement) {
    }

    public record UnplacedRow(Long planId, UnplacedPackageResponse unplaced) {
    }

    /*
     * plan_created_at: phương án của lần chạy lấy giờ của job. Bản sao do duyệt (chỉnh tay hoặc chỉ đổi ghim: dùng chung job
     * với bản gốc, cha của nó không phải cha của job) lấy giờ nhật ký duyệt đầu tiên của chính nó — dòng ghi cùng giao dịch
     * tạo ra nó; các lần duyệt lại sau không tính. Truy vấn con chỉ chạy cho bản sao và đi theo chỉ mục (company_id, created_at).
     */
    private static final String PLAN_SELECT = """
            SELECT lp.id, lp.job_id, lp.plan_name, lp.version, lp.parent_plan_id,
                   lp.packed_items_count, lp.volume_utilization, lp.weight_utilization,
                   lp.is_approved, lp.approved_by, u.full_name AS approved_by_name,
                   lp.cog_x, lp.cog_y, lp.cog_z, lp.front_axle_load, lp.rear_axle_load,
                   lp.objective AS plan_objective, lp.candidate_label,
                   lp.algorithm_name AS plan_algorithm,
                   COALESCE(lp.manually_edited, FALSE) AS manually_edited,
                   COALESCE(lp.is_stale, FALSE) AS is_stale,
                   lp.plan_score,
                   j.job_uuid, j.trip_id, j.status AS job_status, j.objective,
                   j.algorithm_name, j.computation_ms, j.vehicle_id, t.company_id,
                   CASE WHEN COALESCE(lp.manually_edited, FALSE)
                             OR (lp.parent_plan_id IS NOT NULL
                                 AND lp.parent_plan_id IS DISTINCT FROM j.parent_plan_id)
                        THEN (SELECT MIN(al.created_at) FROM audit_logs al
                              WHERE al.company_id = t.company_id
                                AND al.created_at >= j.created_at
                                AND al.action_type = 'PLAN_APPROVED'
                                AND al.entity_name = 'LOAD_PLAN'
                                AND al.entity_id = CAST(lp.id AS VARCHAR))
                        ELSE j.created_at END AS plan_created_at
            FROM load_plans lp
            JOIN optimization_jobs j ON j.id = lp.job_id
            JOIN trips t ON t.id = j.trip_id
            LEFT JOIN users u ON u.id = lp.approved_by
            """;

    // Cả Java lẫn dịch vụ tối ưu ghi created_at theo giờ Việt Nam, không múi giờ.
    private static final TimeZone VIETNAM = TimeZone.getTimeZone("Asia/Ho_Chi_Minh");

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final RowMapper<LoadPlanDetailResponse> PLAN_MAPPER = (rs, i) -> mapPlan(rs);

    private final NamedParameterJdbcTemplate jdbc;

    public Optional<JobOwner> findJobOwner(String jobUuid) {
        List<JobOwner> rows = jdbc.query("""
                        SELECT j.id, j.job_uuid, j.trip_id, t.company_id
                        FROM optimization_jobs j
                        JOIN trips t ON t.id = j.trip_id
                        WHERE j.job_uuid = :key
                        """,
                Map.of("key", jobUuid),
                (rs, i) -> new JobOwner(
                        rs.getLong("id"),
                        rs.getString("job_uuid"),
                        rs.getLong("trip_id"),
                        nullableLong(rs, "company_id")));
        return rows.stream().findFirst();
    }

    public Optional<PlanWithCompany> findPlan(Long planId) {
        List<PlanWithCompany> rows = jdbc.query(PLAN_SELECT + " WHERE lp.id = :id",
                Map.of("id", planId),
                (rs, i) -> new PlanWithCompany(mapPlan(rs), nullableLong(rs, "company_id")));
        return rows.stream().findFirst();
    }

    public List<LoadPlanDetailResponse> findPlansByTrip(Long tripId) {
        return jdbc.query(PLAN_SELECT + " WHERE j.trip_id = :tripId ORDER BY lp.id",
                Map.of("tripId", tripId), PLAN_MAPPER);
    }

    /** Trạng thái một job kèm số phương án đã lưu có kiện xếp được. */
    public Optional<OptimizationJobStatusResponse> findJobStatus(Long jobId) {
        List<OptimizationJobStatusResponse> rows = jdbc.query("""
                        SELECT j.id, j.job_uuid, j.trip_id, j.objective, j.time_limit_sec, j.status,
                               j.computation_ms, j.created_at, j.algorithm_name, j.failure_code, j.data_warnings,
                               j.progress - 'best_layout' AS progress, (j.seed IS NOT NULL) AS rerun,
                               CASE WHEN j.status = 'RUNNING' AND j.execution_started_at IS NOT NULL
                                    THEN CAST(EXTRACT(EPOCH FROM (clock_timestamp() - j.execution_started_at)) * 1000 AS BIGINT)
                               END AS elapsed_ms,
                               (SELECT CASE WHEN tx.amount=0 THEN 'ZERO_DEBIT'
                                    WHEN tx.refunded THEN 'REFUNDED'
                                    WHEN j.execution_generation IS NOT NULL AND ((j.status IN ('TIMEOUT','NO_SOLUTION') AND j.execution_generation>0 AND j.execution_started_at IS NOT NULL)
                OR (j.status='FAILED' AND (
                  (j.failure_code='PACKING_PROFILE_ORIENTATION_INVALID' AND j.execution_generation=0 AND j.execution_started_at IS NULL)
                  OR (j.failure_code='ENGINE_EXECUTION_FAILED' AND j.execution_generation>0 AND j.execution_started_at IS NOT NULL)
                  OR (j.failure_code='DISPATCH_EXPIRED' AND j.execution_generation=1 AND j.execution_started_at IS NULL)
                  OR (j.failure_code='LEASE_EXPIRED' AND j.execution_generation>=2)
                  OR (j.failure_code IN ('STOP_ORDER_CHANGED', 'TRIP_INPUT_CHANGED') AND j.execution_generation>=1))))
                                      THEN 'REFUND_PENDING' ELSE 'CHARGED' END
                                FROM credit_transactions tx WHERE tx.reference=j.job_uuid AND tx.type='USAGE' LIMIT 1) AS credit_status,
                               (SELECT COUNT(*) FROM load_plans lp
                                WHERE lp.job_id = j.id AND COALESCE(lp.packed_items_count, 0) > 0) AS packed_plans,
                               (SELECT COALESCE(MAX(per_plan.pins), 0) FROM (
                                    SELECT COUNT(*) AS pins FROM package_placements pp
                                    JOIN load_plans lp ON lp.id = pp.load_plan_id
                                    WHERE lp.job_id = j.id AND pp.pinned = TRUE
                                    GROUP BY lp.id) per_plan) AS pinned_count
                        FROM optimization_jobs j
                        WHERE j.id = :id
                        """,
                Map.of("id", jobId),
                (rs, i) -> {
                    return OptimizationJobStatusResponse.builder()
                            .id(rs.getLong("id"))
                            .jobId(rs.getString("job_uuid"))
                            .tripId(nullableLong(rs, "trip_id"))
                            .objective(rs.getString("objective"))
                            .timeLimitSec(nullableInt(rs, "time_limit_sec"))
                            .status(rs.getString("status"))
                            .computationMs(nullableLong(rs, "computation_ms"))
                            .runAlgorithm(rs.getString("algorithm_name"))
                            .createdAt(vietnamInstant(rs, "created_at"))
                            .packedPlanCount(rs.getInt("packed_plans"))
                            .pinnedCount(rs.getInt("pinned_count"))
                            .failureCode(rs.getString("failure_code"))
                            .creditStatus(rs.getString("credit_status"))
                            .dataWarnings(dataWarnings(rs.getString("data_warnings")))
                            .smallerVehicle(smallerVehicle(rs.getString("data_warnings")))
                            .elapsedMs(nullableLong(rs, "elapsed_ms"))
                            .progress(JobProgressJson.read(rs.getString("progress")))
                            .rerun(rs.getBoolean("rerun"))
                            .build();
                });
        Optional<OptimizationJobStatusResponse> status = rows.stream().findFirst();
        status.ifPresent(found -> found.setSmallerVehicle(named(jobId, found.getSmallerVehicle())));
        return status;
    }

    /**
     * Gói cách xếp dịch vụ tối ưu gửi kèm tiến độ. Chỉ trả khi lần chạy còn RUNNING: job dừng giữa chừng có thể còn gói cũ
     * nằm lại trong cột.
     */
    public Optional<OptimizationJobLayoutResponse> findBestLayout(Long jobId) {
        return jdbc.query("""
                        SELECT j.progress->'layout_seq' AS layout_seq, j.progress->'best_layout' AS best_layout
                        FROM optimization_jobs j
                        WHERE j.id = :id AND j.status = 'RUNNING'
                        """,
                Map.of("id", jobId),
                (rs, i) -> JobLayoutJson.read(rs.getString("layout_seq"), rs.getString("best_layout")))
                .stream().filter(Objects::nonNull).findFirst();
    }

    /** Thêm tên, biển số của xe nhỏ hơn; xe không còn hay không cùng công ty với chuyến của job → bỏ gợi ý. */
    private SmallerVehicleResponse named(Long jobId, SmallerVehicleResponse smaller) {
        if (smaller == null) {
            return null;
        }
        List<SmallerVehicleResponse> rows = jdbc.query("""
                        SELECT v.name, v.license_plate
                        FROM vehicles v
                        JOIN optimization_jobs j ON j.id = :jobId
                        JOIN trips t ON t.id = j.trip_id
                        WHERE v.id = :vehicleId AND v.company_id = t.company_id
                        """,
                Map.of("jobId", jobId, "vehicleId", Long.valueOf(smaller.vehicleId())),
                (rs, i) -> new SmallerVehicleResponse(smaller.vehicleId(), rs.getString("name"),
                        rs.getString("license_plate"), smaller.placed(), smaller.total()));
        return rows.stream().findFirst().map(row -> withSchedule(jobId, row)).orElse(null);
    }

    /** Lịch của xe nhỏ hơn lúc đọc, cùng luật với gợi ý xe ({@link VehicleScheduleConflicts}). */
    private SmallerVehicleResponse withSchedule(Long jobId, SmallerVehicleResponse smaller) {
        List<LocalDateTime> departures = new ArrayList<>();
        List<ScheduleConflict> others = jdbc.query("""
                        SELECT t.departure_time AS own_departure, other.trip_code, other.departure_time
                        FROM optimization_jobs j
                        JOIN trips t ON t.id = j.trip_id
                        JOIN trips other ON other.company_id = t.company_id AND other.id <> t.id
                        WHERE j.id = :jobId AND other.vehicle_id = :vehicleId AND other.status IN ('DRAFT', 'PLANNED')
                        """,
                Map.of("jobId", jobId, "vehicleId", Long.valueOf(smaller.vehicleId())),
                (rs, i) -> {
                    departures.add(localDateTime(rs.getTimestamp("own_departure")));
                    return new ScheduleConflict(rs.getString("trip_code"),
                            localDateTime(rs.getTimestamp("departure_time")));
                });
        VehicleScheduleConflicts.Schedule schedule =
                VehicleScheduleConflicts.schedule(departures.isEmpty() ? null : departures.get(0), others);
        return new SmallerVehicleResponse(smaller.vehicleId(), smaller.vehicleName(), smaller.licensePlate(),
                smaller.placed(), smaller.total(), schedule.conflicts(), schedule.unknown());
    }

    private static LocalDateTime localDateTime(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }

    public List<LoadPlanDetailResponse> findPlansByJob(Long jobId) {
        return jdbc.query(PLAN_SELECT + " WHERE lp.job_id = :jobId ORDER BY lp.id",
                Map.of("jobId", jobId), PLAN_MAPPER);
    }

    /** Kiện đã xếp của các phương án, theo phương án rồi thứ tự xếp. */
    public List<PlacementRow> findPlacements(Collection<Long> planIds) {
        if (planIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                        SELECT pp.id, pp.load_plan_id, pp.package_id, p.package_code, p.tracking_barcode,
                               p.actual_weight_kg, p.handling_class, p.packaging_kind, pp.pos_x, pp.pos_y, pp.pos_z,
                               pp.packed_length, pp.packed_width, pp.packed_height,
                               pp.rotation_type, pp.step_sequence, pp.pinned,
                               pp.stop_zone_id, ds.stop_name, ds.stop_sequence,
                               pp.reason_codes, pp.stack_pressure_kg_m2, pp.top_load_capacity_kg_m2,
                               pp.support_ratio, pp.distance_to_door_cm,
                               pt.id AS package_type_id, pt.rotation_allowed, pt.is_fragile,
                               pt.allow_rotate_x, pt.allow_rotate_y, pt.allow_rotate_z,
                               cpp.upright_only, cpp.fragility_level
                        FROM package_placements pp
                        LEFT JOIN packages p ON p.id = pp.package_id
                        LEFT JOIN package_types pt ON pt.id = p.package_type_id
                        LEFT JOIN cargo_package_packing_profiles cpp ON cpp.package_id = p.id
                        LEFT JOIN delivery_stops ds ON ds.id = pp.stop_zone_id
                        WHERE pp.load_plan_id IN (:ids)
                        ORDER BY pp.load_plan_id, pp.step_sequence, pp.id
                        """,
                Map.of("ids", planIds),
                (rs, i) -> new PlacementRow(rs.getLong("load_plan_id"), withMarks(rs)
                        .id(rs.getLong("id"))
                        .packageId(nullableLong(rs, "package_id"))
                        .packageCode(rs.getString("package_code"))
                        .trackingBarcode(rs.getString("tracking_barcode"))
                        .weightKg(rs.getBigDecimal("actual_weight_kg"))
                        .posX(rs.getBigDecimal("pos_x"))
                        .posY(rs.getBigDecimal("pos_y"))
                        .posZ(rs.getBigDecimal("pos_z"))
                        .packedLength(rs.getBigDecimal("packed_length"))
                        .packedWidth(rs.getBigDecimal("packed_width"))
                        .packedHeight(rs.getBigDecimal("packed_height"))
                        .rotationType(nullableInt(rs, "rotation_type"))
                        .stepSequence(nullableInt(rs, "step_sequence"))
                        .pinned(rs.getBoolean("pinned"))
                        .stopId(nullableLong(rs, "stop_zone_id"))
                        .stopName(rs.getString("stop_name"))
                        .stopSequence(nullableInt(rs, "stop_sequence"))
                        .allowedRotations(allowedRotations(rs))
                        // Lý do đặt và số đo của chỗ đặt (V57): dịch vụ tối ưu không ghi thì trống.
                        .reasonCodes(PlanIndicatorsJson.reasonCodes(rs.getString("reason_codes")))
                        .stackPressureKgM2(rs.getBigDecimal("stack_pressure_kg_m2"))
                        .topLoadCapacityKgM2(rs.getBigDecimal("top_load_capacity_kg_m2"))
                        .supportRatio(rs.getBigDecimal("support_ratio"))
                        .distanceToDoorCm(rs.getBigDecimal("distance_to_door_cm"))
                        .build()));
    }

    /** Chỗ xếp đã có dấu hàng của kiện. */
    private static PlacementDetailResponse.PlacementDetailResponseBuilder withMarks(ResultSet rs) throws SQLException {
        CargoMarks marks = CargoMarks.of(rs.getString("handling_class"), rs.getBoolean("is_fragile"),
                nullableInt(rs, "fragility_level"), rs.getBoolean("upright_only"), rs.getString("packaging_kind"));
        return PlacementDetailResponse.builder()
                .handlingClass(marks.handlingClass())
                .fragile(marks.fragile())
                .keepUpright(marks.keepUpright())
                .packagingKind(marks.packagingKind());
    }

    /**
     * Hướng kiện được nhận khi chỉnh tay: như dịch vụ tối ưu đọc loại kiện (không có loại kiện thì không xoay), bỏ hướng nằm
     * nghiêng khi kiện phải giữ thẳng đứng, cộng hướng đang xếp.
     */
    private static List<Integer> allowedRotations(ResultSet rs) throws SQLException {
        boolean typed = nullableLong(rs, "package_type_id") != null;
        Set<Integer> codes = new TreeSet<>(ManualLayoutValidator.allowedRotations(typed && rs.getBoolean("rotation_allowed"),
                rs.getBoolean("allow_rotate_x"), rs.getBoolean("allow_rotate_y"), rs.getBoolean("allow_rotate_z"),
                rs.getBoolean("upright_only")));
        Integer current = nullableInt(rs, "rotation_type");
        codes.add(current == null || current < 0 || current > 5 ? 0 : current);
        return List.copyOf(codes);
    }

    public List<UnplacedRow> findUnplaced(Collection<Long> planIds) {
        if (planIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                        SELECT up.load_plan_id, up.package_id, p.package_code, p.tracking_barcode,
                               up.rejection_reason, up.violated_constraints, p.actual_length, p.actual_width,
                               p.actual_height, p.actual_weight_kg
                        FROM unplaced_packages up
                        LEFT JOIN packages p ON p.id = up.package_id
                        WHERE up.load_plan_id IN (:ids)
                        ORDER BY up.load_plan_id, up.id
                        """,
                Map.of("ids", planIds),
                (rs, i) -> new UnplacedRow(rs.getLong("load_plan_id"), UnplacedPackageResponse.builder()
                        .packageId(nullableLong(rs, "package_id"))
                        .packageCode(rs.getString("package_code"))
                        .trackingBarcode(rs.getString("tracking_barcode"))
                        .reason(rs.getString("rejection_reason"))
                        .violatedConstraints(violatedConstraints(rs))
                        .lengthCm(rs.getBigDecimal("actual_length"))
                        .widthCm(rs.getBigDecimal("actual_width"))
                        .heightCm(rs.getBigDecimal("actual_height"))
                        .weightKg(rs.getBigDecimal("actual_weight_kg"))
                        .build()));
    }

    /** Tên các loại kiện theo mã; loại đã xoá thì không có trong kết quả. */
    public Map<Long, String> findPackageTypeNames(Collection<Long> typeIds) {
        if (typeIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>();
        jdbc.query("SELECT pt.id, pt.name FROM package_types pt WHERE pt.id IN (:ids)", Map.of("ids", typeIds),
                (rs, i) -> names.put(rs.getLong("id"), rs.getString("name")));
        return names;
    }

    private static LoadPlanDetailResponse mapPlan(ResultSet rs) throws SQLException {
        // Cột plan_score (tên của V57) nay chứa tên phương án và bảng chỉ số; phương án cũ thì mọi trường đọc từ đây là null.
        PlanIndicatorsJson.Indicators indicators = PlanIndicatorsJson.indicators(rs.getString("plan_score"));
        return LoadPlanDetailResponse.builder()
                .id(rs.getLong("id"))
                .tripId(nullableLong(rs, "trip_id"))
                .vehicleId(nullableLong(rs, "vehicle_id"))
                .jobId(nullableLong(rs, "job_id"))
                .jobUuid(rs.getString("job_uuid"))
                .jobStatus(rs.getString("job_status"))
                // Mục tiêu của phương án ứng viên; phương án cũ không có thì lấy của job.
                .objective(Optional.ofNullable(rs.getString("plan_objective")).orElse(rs.getString("objective")))
                .candidateLabel(rs.getString("candidate_label"))
                // Thuật toán đã tạo ra phương án; phương án cũ không có thì lấy của job.
                .algorithmName(Optional.ofNullable(rs.getString("plan_algorithm")).orElse(rs.getString("algorithm_name")))
                .runAlgorithm(rs.getString("algorithm_name"))
                // Bản chỉnh tay không chạy bộ tối ưu: thời gian chạy của job không phải của nó.
                .computationMs(rs.getBoolean("manually_edited") ? null : nullableLong(rs, "computation_ms"))
                .planName(rs.getString("plan_name"))
                .version(nullableInt(rs, "version"))
                .parentPlanId(nullableLong(rs, "parent_plan_id"))
                .createdAt(vietnamInstant(rs, "plan_created_at"))
                .packedItemsCount(nullableInt(rs, "packed_items_count"))
                .volumeUtilization(rs.getBigDecimal("volume_utilization"))
                .weightUtilization(rs.getBigDecimal("weight_utilization"))
                .approved(rs.getBoolean("is_approved"))
                .approvedById(nullableLong(rs, "approved_by"))
                .approvedByName(rs.getString("approved_by_name"))
                .cogX(rs.getBigDecimal("cog_x"))
                .cogY(rs.getBigDecimal("cog_y"))
                .cogZ(rs.getBigDecimal("cog_z"))
                .frontAxleLoad(rs.getBigDecimal("front_axle_load"))
                .rearAxleLoad(rs.getBigDecimal("rear_axle_load"))
                .manuallyEdited(rs.getBoolean("manually_edited"))
                .stale(rs.getBoolean("is_stale"))
                .planType(indicators.planType())
                .complete(indicators.complete())
                .alternative(indicators.alternative())
                .planMetrics(indicators.planMetrics())
                .unfit(indicators.unfit())
                .build();
    }

    /** Cột thời gian lưu giờ Việt Nam, không múi giờ. */
    private static Instant vietnamInstant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column, Calendar.getInstance(VIETNAM));
        return value == null ? null : value.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    /** Mã của mục lớp 3 trong data_warnings: gợi ý xe, không phải cảnh báo dữ liệu nên không vào dataWarnings. */
    static final String SMALLER_VEHICLE_FITS = "SMALLER_VEHICLE_FITS";

    /** Cảnh báo dữ liệu do OptimizeService ghi: [{"code": "...", "package_ids": ["..."]}]. Trống / hỏng → []. */
    static List<DataWarningResponse> dataWarnings(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = JSON.readTree(raw);
            if (node == null || !node.isArray()) {
                return List.of();
            }
            List<DataWarningResponse> warnings = new ArrayList<>();
            for (JsonNode item : node) {
                if (item == null || !item.hasNonNull("code") || !item.get("code").isTextual()
                        || SMALLER_VEHICLE_FITS.equals(item.get("code").asText())) {
                    continue;
                }
                List<String> ids = new ArrayList<>();
                JsonNode idNodes = item.get("package_ids");
                if (idNodes != null && idNodes.isArray()) {
                    idNodes.forEach(id -> ids.add(id.asText()));
                }
                warnings.add(new DataWarningResponse(item.get("code").asText(), List.copyOf(ids)));
            }
            return List.copyOf(warnings);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    /**
     * Mục lớp 3 do OptimizeService ghi vào data_warnings: {"code": "SMALLER_VEHICLE_FITS", "vehicle_id": "12", "placed": 30,
     * "total": 30} (nhận cả vehicleId). Không có, hỏng hay mã xe không phải số → null; tên xe điền sau.
     */
    static SmallerVehicleResponse smallerVehicle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(raw);
            if (node == null || !node.isArray()) {
                return null;
            }
            for (JsonNode item : node) {
                if (item == null || !item.hasNonNull("code") || !SMALLER_VEHICLE_FITS.equals(item.get("code").asText())) {
                    continue;
                }
                JsonNode id = item.hasNonNull("vehicle_id") ? item.get("vehicle_id") : item.get("vehicleId");
                if (id == null || !id.asText().matches("[1-9][0-9]{0,17}")) {
                    return null;
                }
                return new SmallerVehicleResponse(id.asText(), null, null, count(item, "placed"), count(item, "total"));
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Integer count(JsonNode item, String key) {
        JsonNode value = item.get(key);
        return value != null && value.canConvertToInt() && value.isIntegralNumber() ? value.asInt() : null;
    }

    /** JSON array do OptimizeService ghi; cột trống hoặc JSON hỏng thì không bịa mã. */
    private static List<String> violatedConstraints(ResultSet rs) throws SQLException {
        String raw = rs.getString("violated_constraints");
        if (raw == null || raw.isBlank() || "null".equals(raw.trim()) || "[]".equals(raw.trim())) {
            return List.of();
        }
        try {
            JsonNode node = JSON.readTree(raw);
            if (node == null || !node.isArray()) {
                return List.of();
            }
            List<String> codes = new ArrayList<>();
            for (JsonNode item : node) {
                if (item != null && item.isTextual()) {
                    String code = item.asText().trim();
                    if (!code.isEmpty()) {
                        codes.add(code);
                    }
                }
            }
            return List.copyOf(codes);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }
}
