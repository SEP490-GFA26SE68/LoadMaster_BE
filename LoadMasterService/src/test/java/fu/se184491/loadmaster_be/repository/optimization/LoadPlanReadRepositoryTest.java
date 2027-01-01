package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.DataWarningResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobLayoutResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobProgressResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobStatusResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoadPlanReadRepositoryTest {

    @Mock NamedParameterJdbcTemplate jdbc;

    @InjectMocks LoadPlanReadRepository repository;

    /** Chạy RowMapper mà repository truyền cho jdbc trên các dòng giả. */
    @SuppressWarnings("unchecked")
    private void rows(ResultSet... resultSets) {
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper<Object> mapper = invocation.getArgument(2);
            List<Object> mapped = new java.util.ArrayList<>();
            for (int i = 0; i < resultSets.length; i++) {
                mapped.add(mapper.mapRow(resultSets[i], i));
            }
            return mapped;
        });
    }

    private static ResultSet planRow(long id, String planObjective, String label, String jobObjective)
            throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(id);
        when(rs.getString("plan_objective")).thenReturn(planObjective);
        when(rs.getString("candidate_label")).thenReturn(label);
        when(rs.getString("objective")).thenReturn(jobObjective);
        return rs;
    }

    @Test
    void plansOfAJobCarryTheirOwnObjectiveAndLabel() throws SQLException {
        rows(planRow(1, "MAX_VOLUME", "A", "MAX_VOLUME"),
                planRow(2, "AXLE_BALANCE", "B", "MAX_VOLUME"),
                planRow(3, "MIN_REHANDLING", "C", "MAX_VOLUME"));

        List<LoadPlanDetailResponse> plans = repository.findPlansByJob(7L);

        assertThat(plans).extracting(LoadPlanDetailResponse::getCandidateLabel).containsExactly("A", "B", "C");
        assertThat(plans).extracting(LoadPlanDetailResponse::getObjective)
                .containsExactly("MAX_VOLUME", "AXLE_BALANCE", "MIN_REHANDLING");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), eq(Map.of("jobId", 7L)), any(RowMapper.class));
        assertThat(sql.getValue()).contains("lp.objective AS plan_objective", "lp.candidate_label", "ORDER BY lp.id");
    }

    @Test
    void oldPlanWithoutObjectiveFallsBackToTheJobObjective() throws SQLException {
        rows(planRow(1, null, null, "AXLE_BALANCE"));

        LoadPlanDetailResponse plan = repository.findPlansByTrip(10L).get(0);

        assertThat(plan.getObjective()).isEqualTo("AXLE_BALANCE");
        assertThat(plan.getCandidateLabel()).isNull();
    }

    @Test
    void planCarriesWhenItWasCreatedAndNullWhenUnknown() throws SQLException {
        ResultSet known = planRow(1, "MAX_VOLUME", "A", "MAX_VOLUME");
        when(known.getTimestamp(eq("plan_created_at"), any(Calendar.class)))
                .thenReturn(Timestamp.from(Instant.parse("2026-12-20T01:30:00Z")));
        rows(known, planRow(2, null, null, "MAX_VOLUME"));

        List<LoadPlanDetailResponse> plans = repository.findPlansByTrip(10L);

        assertThat(plans).extracting(LoadPlanDetailResponse::getCreatedAt)
                .containsExactly(Instant.parse("2026-12-20T01:30:00Z"), null);
        // Giờ của bản sao do duyệt đọc trong cùng câu lệnh, không thêm truy vấn theo từng phương án.
        verify(jdbc, times(1)).query(contains("audit_logs"), anyMap(), any(RowMapper.class));
    }

    @Test
    void planCarriesTheVehicleItsJobRanFor() throws SQLException {
        ResultSet rs = planRow(1, "MAX_VOLUME", "A", "MAX_VOLUME");
        when(rs.getLong("vehicle_id")).thenReturn(42L);
        rows(rs);

        LoadPlanDetailResponse plan = repository.findPlansByTrip(10L).get(0);

        assertThat(plan.getVehicleId()).isEqualTo(42L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("j.vehicle_id");
    }

    @Test
    void eachPlanCarriesTheAlgorithmThatMadeItAndTheRunTier() throws SQLException {
        ResultSet ga = planRow(1, "MAX_VOLUME", "A", "MAX_VOLUME");
        when(ga.getString("plan_algorithm")).thenReturn("GA");
        when(ga.getString("algorithm_name")).thenReturn("EP_DBLF_GA");
        ResultSet old = planRow(2, null, null, "MAX_VOLUME");
        when(old.getString("algorithm_name")).thenReturn("EP_DBLF");
        rows(ga, old);

        List<LoadPlanDetailResponse> plans = repository.findPlansByJob(7L);

        assertThat(plans).extracting(LoadPlanDetailResponse::getAlgorithmName).containsExactly("GA", "EP_DBLF");
        assertThat(plans).extracting(LoadPlanDetailResponse::getRunAlgorithm).containsExactly("EP_DBLF_GA", "EP_DBLF");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("lp.algorithm_name AS plan_algorithm", "j.algorithm_name");
    }

    @Test
    void jobStatusReadsRerunFromSeed() throws SQLException {
        ResultSet rerun = mock(ResultSet.class);
        when(rerun.getBoolean("rerun")).thenReturn(true);
        rows(rerun);
        assertThat(repository.findJobStatus(1L)).hasValueSatisfying(job -> assertThat(job.isRerun()).isTrue());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("(j.seed IS NOT NULL) AS rerun");
    }

    @Test
    void jobStatusReadsColumnsAndCountsPackedPlans() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(42L);
        when(rs.getString("job_uuid")).thenReturn("job-uuid");
        when(rs.getLong("trip_id")).thenReturn(10L);
        when(rs.getString("objective")).thenReturn("MAX_VOLUME");
        when(rs.getInt("time_limit_sec")).thenReturn(60);
        when(rs.getString("status")).thenReturn("NO_SOLUTION");
        when(rs.getLong("computation_ms")).thenReturn(120L);
        when(rs.getTimestamp(eq("created_at"), any(Calendar.class)))
                .thenReturn(Timestamp.from(Instant.parse("2026-11-05T03:15:00Z")));
        when(rs.getInt("packed_plans")).thenReturn(0);
        when(rs.getString("algorithm_name")).thenReturn("EP_DBLF_GA_AI");
        when(rs.getString("failure_code")).thenReturn("JOB_INTERRUPTED");
        rows(rs);

        Optional<OptimizationJobStatusResponse> status = repository.findJobStatus(42L);

        assertThat(status).hasValueSatisfying(job -> {
            assertThat(job.getJobId()).isEqualTo("job-uuid");
            assertThat(job.getTripId()).isEqualTo(10L);
            assertThat(job.getTimeLimitSec()).isEqualTo(60);
            assertThat(job.getStatus()).isEqualTo("NO_SOLUTION");
            assertThat(job.getComputationMs()).isEqualTo(120L);
            assertThat(job.getCreatedAt()).isEqualTo(Instant.parse("2026-11-05T03:15:00Z"));
            assertThat(job.getPackedPlanCount()).isZero();
            assertThat(job.getRunAlgorithm()).isEqualTo("EP_DBLF_GA_AI");
            assertThat(job.getFailureCode()).isEqualTo("JOB_INTERRUPTED");
        });
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), eq(Map.of("id", 42L)), any(RowMapper.class));
        assertThat(sql.getValue()).contains("COALESCE(lp.packed_items_count, 0) > 0");
        // created_at không múi giờ là giờ Việt Nam (hai dịch vụ ghi cùng cách)
        ArgumentCaptor<Calendar> calendar = ArgumentCaptor.forClass(Calendar.class);
        verify(rs).getTimestamp(eq("created_at"), calendar.capture());
        assertThat(calendar.getValue().getTimeZone().getID()).isEqualTo("Asia/Ho_Chi_Minh");
    }

    /** Dòng kiện đã xếp giả: số đọc theo tên cột; loại kiện vắng thì cột package_type_id là NULL. */
    private static ResultSet placementRow(Long typeId, boolean rotationAllowed, boolean x, boolean y, boolean z, int rotation)
            throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        String[] last = {""};
        when(rs.getLong(anyString())).thenAnswer(call -> {
            last[0] = call.getArgument(0);
            return "package_type_id".equals(last[0]) ? (typeId == null ? 0L : typeId) : 1L;
        });
        when(rs.getInt(anyString())).thenAnswer(call -> {
            last[0] = call.getArgument(0);
            return "rotation_type".equals(last[0]) ? rotation : 1;
        });
        when(rs.wasNull()).thenAnswer(call -> typeId == null && "package_type_id".equals(last[0]));
        when(rs.getBoolean("rotation_allowed")).thenReturn(rotationAllowed);
        when(rs.getBoolean("allow_rotate_x")).thenReturn(x);
        when(rs.getBoolean("allow_rotate_y")).thenReturn(y);
        when(rs.getBoolean("allow_rotate_z")).thenReturn(z);
        return rs;
    }

    @Test
    void jobStatusCarriesDataWarningsWrittenByTheOptimizer() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(42L);
        when(rs.getString("data_warnings")).thenReturn(
                "[{\"code\": \"TOP_LOAD_CAPACITY_MISSING\", \"package_ids\": [\"3\", \"4\"]},"
                        + " {\"code\": \"PACKAGE_TYPE_MISSING\", \"package_ids\": [\"4\"]}, {\"no_code\": true}]");
        rows(rs);

        assertThat(repository.findJobStatus(42L)).hasValueSatisfying(job -> assertThat(job.getDataWarnings())
                .containsExactly(new DataWarningResponse("TOP_LOAD_CAPACITY_MISSING", List.of("3", "4")),
                        new DataWarningResponse("PACKAGE_TYPE_MISSING", List.of("4"))));
    }

    @Test
    void jobStatusWithoutWarningsOrBrokenJsonHasAnEmptyList() throws SQLException {
        ResultSet empty = mock(ResultSet.class);
        when(empty.getString("data_warnings")).thenReturn("[]");
        rows(empty);
        assertThat(repository.findJobStatus(1L)).hasValueSatisfying(job -> assertThat(job.getDataWarnings()).isEmpty());
    }

    @Test
    void jobStatusWithBrokenWarningJsonHasAnEmptyList() throws SQLException {
        ResultSet broken = mock(ResultSet.class);
        when(broken.getString("data_warnings")).thenReturn("{not json");
        rows(broken);
        assertThat(repository.findJobStatus(1L)).hasValueSatisfying(job -> assertThat(job.getDataWarnings()).isEmpty());
    }

    @Test
    void runningJobCarriesLiveProgressAndElapsedTimeFromThePostgresClock() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("status")).thenReturn("RUNNING");
        when(rs.getLong("elapsed_ms")).thenReturn(23150L);
        when(rs.getString("progress")).thenReturn("""
                {"stage": "BUILDING", "algorithm": "EP_DBLF", "layouts_tried": 3, "total_packages": 97,
                 "best_placed_count": 87, "best_volume_percent": 54.5, "updated_at": "2026-11-27T01:15:02Z"}""");
        rows(rs);

        assertThat(repository.findJobStatus(42L)).hasValueSatisfying(job -> {
            assertThat(job.getElapsedMs()).isEqualTo(23150L);
            assertThat(job.getProgress()).isEqualTo(new OptimizationJobProgressResponse("BUILDING", "EP_DBLF", 3, 97, 87,
                    54.5, Instant.parse("2026-11-27T01:15:02Z"), null, null, null, null, null, null));
        });
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), eq(Map.of("id", 42L)), any(RowMapper.class));
        assertThat(sql.getValue()).contains("j.progress - 'best_layout' AS progress")
                .contains("CASE WHEN j.status = 'RUNNING' AND j.execution_started_at IS NOT NULL")
                .contains("clock_timestamp() - j.execution_started_at");
    }

    @Test
    void progressBeforeTheFirstLayoutHasNoBestNumbersAndSelectingHasNoAlgorithm() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("progress")).thenReturn("""
                {"stage": "SELECTING", "algorithm": null, "layouts_tried": 0, "total_packages": 4,
                 "best_placed_count": null, "best_volume_percent": null, "updated_at": "not a time"}""");
        rows(rs);
        assertThat(repository.findJobStatus(1L)).hasValueSatisfying(job -> assertThat(job.getProgress())
                .isEqualTo(new OptimizationJobProgressResponse("SELECTING", null, 0, 4, null, null, null, null, null, null,
                        null, null, null)));
    }

    @Test
    void bestLayoutIsReadOnlyWhileTheJobRuns() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("layout_seq")).thenReturn("2");
        when(rs.getString("best_layout")).thenReturn("[[0, 0, 0, 600, 470, 400, 4], [0, 470, 0, 600, 470, 400, 3]]");
        rows(rs);

        assertThat(repository.findBestLayout(42L)).contains(new OptimizationJobLayoutResponse(2,
                List.of(List.of(0, 0, 0, 600, 470, 400, 4), List.of(0, 470, 0, 600, 470, 400, 3))));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), eq(Map.of("id", 42L)), any(RowMapper.class));
        assertThat(sql.getValue()).contains("j.id = :id AND j.status = 'RUNNING'");
    }

    @Test
    void jobWithoutALayoutHasNoLayout() throws SQLException {
        rows(mock(ResultSet.class));   // hàng có nhưng hai khoá đều chưa ghi
        assertThat(repository.findBestLayout(42L)).isEmpty();

        org.mockito.Mockito.reset(jdbc);
        rows();                        // job không còn chạy
        assertThat(repository.findBestLayout(42L)).isEmpty();
    }

    @Test
    void jobWithoutProgressOrBrokenProgressHasNoProgressAndNoElapsedTime() throws SQLException {
        ResultSet none = mock(ResultSet.class);
        when(none.getString("progress")).thenReturn(null);
        when(none.wasNull()).thenReturn(true);   // elapsed_ms NULL: chưa bắt đầu / đã kết thúc
        ResultSet broken = mock(ResultSet.class);
        when(broken.getString("progress")).thenReturn("{not json");
        ResultSet unknownStage = mock(ResultSet.class);
        when(unknownStage.getString("progress")).thenReturn("{\"stage\": \"DANCING\", \"layouts_tried\": 1}");
        ResultSet array = mock(ResultSet.class);
        when(array.getString("progress")).thenReturn("[1, 2]");
        rows(none);
        assertThat(repository.findJobStatus(1L)).hasValueSatisfying(job -> {
            assertThat(job.getProgress()).isNull();
            assertThat(job.getElapsedMs()).isNull();
        });
        for (ResultSet rs : List.of(broken, unknownStage, array)) {
            org.mockito.Mockito.reset(jdbc);
            rows(rs);
            assertThat(repository.findJobStatus(1L)).hasValueSatisfying(job -> assertThat(job.getProgress()).isNull());
        }
    }

    @Test
    void placementsCarryTheRotationsTheirPackageTypeAllows() throws SQLException {
        rows(placementRow(3L, true, false, false, true, 0), placementRow(4L, false, true, true, true, 0),
                placementRow(5L, true, true, true, true, 0));

        List<LoadPlanReadRepository.PlacementRow> placements = repository.findPlacements(List.of(5L));

        assertThat(placements.get(0).placement().getAllowedRotations()).containsExactly(0, 1);
        assertThat(placements.get(1).placement().getAllowedRotations()).containsExactly(0);
        assertThat(placements.get(2).placement().getAllowedRotations()).containsExactly(0, 1, 2, 3, 4, 5);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("LEFT JOIN package_types pt ON pt.id = p.package_type_id");
    }

    @Test
    void placementWithoutPackageTypeOnlyKeepsItsCurrentRotation() throws SQLException {
        rows(placementRow(null, true, true, true, true, 1));

        List<LoadPlanReadRepository.PlacementRow> placements = repository.findPlacements(List.of(5L));

        assertThat(placements.get(0).placement().getAllowedRotations()).containsExactly(0, 1);
    }

    /** Một phương án của bản tối ưu mới: đọc tên phương án, đủ kiện chưa, chỉ số, lý do thiếu kiện từ cột plan_score. */
    @Test
    void planCarriesItsTypeCompletenessMetricsAndUnfitReasons() throws SQLException {
        ResultSet rs = planRow(2, "GOM_DIEM_GIAO", "B", "MAX_VOLUME");
        when(rs.getString("plan_score")).thenReturn(PlanIndicatorsJsonTest.R3);
        rows(rs);

        LoadPlanDetailResponse plan = repository.findPlansByJob(7L).get(0);

        assertThat(plan.getPlanType()).isEqualTo("GOM_DIEM_GIAO");
        assertThat(plan.getComplete()).isFalse();
        assertThat(plan.getPlanMetrics().usedLengthCm()).isEqualTo(459.0);
        assertThat(plan.getPlanMetrics().restraint().looseCount()).isEqualTo(31);
        assertThat(plan.getUnfit().kind()).isEqualTo("CANNOT_FIT");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        // Các cột của bản tối ưu cũ còn trong CSDL nhưng không ai đọc nữa.
        assertThat(sql.getValue()).contains("lp.plan_score")
                .doesNotContain("candidate_profile", "duplicate_of", "rehandling_count");
    }

    @Test
    void planOfTheOldOptimizerOrWithBrokenJsonHasNoTypeAndNoMetrics() throws SQLException {
        ResultSet noJson = planRow(1, null, null, "MAX_VOLUME");
        ResultSet broken = planRow(2, null, null, "MAX_VOLUME");
        when(broken.getString("plan_score")).thenReturn("{not json");
        ResultSet notAnObject = planRow(3, null, null, "MAX_VOLUME");
        when(notAnObject.getString("plan_score")).thenReturn("[1, 2]");
        ResultSet oldScore = planRow(4, "AXLE_BALANCE", "B", "MAX_VOLUME");
        when(oldScore.getString("plan_score")).thenReturn("{\"profile\": \"B\", \"j\": 61.25, \"u_vol\": 0.42}");
        rows(noJson, broken, notAnObject, oldScore);

        assertThat(repository.findPlansByJob(7L)).hasSize(4).allSatisfy(plan -> {
            assertThat(plan.getPlanType()).isNull();
            assertThat(plan.getComplete()).isNull();
            assertThat(plan.getPlanMetrics()).isNull();
            assertThat(plan.getUnfit()).isNull();
        });
    }

    @Test
    void packageTypeNamesAreReadInOneQueryAndNotAtAllWithoutIds() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(3L);
        when(rs.getString(anyString())).thenReturn("Thùng carton 5 lớp");
        rows(rs);

        assertThat(repository.findPackageTypeNames(List.of())).isEmpty();
        verify(jdbc, org.mockito.Mockito.never()).query(anyString(), anyMap(), any(RowMapper.class));
        assertThat(repository.findPackageTypeNames(List.of(3L))).isEqualTo(Map.of(3L, "Thùng carton 5 lớp"));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("package_types");
    }

    @Test
    void placementsCarryTheReasonsAndFactsOfTheirPlace() throws SQLException {
        ResultSet placed = placementRow(3L, true, false, false, true, 0);
        when(placed.getString("reason_codes")).thenReturn("[\"PINNED\", \" \", \"HEAVY_LOW\", 7]");
        when(placed.getBigDecimal("stack_pressure_kg_m2")).thenReturn(new BigDecimal("412.500"));
        when(placed.getBigDecimal("top_load_capacity_kg_m2")).thenReturn(new BigDecimal("5000.000"));
        when(placed.getBigDecimal("support_ratio")).thenReturn(new BigDecimal("0.8125"));
        when(placed.getBigDecimal("distance_to_door_cm")).thenReturn(new BigDecimal("120.000"));
        ResultSet old = placementRow(3L, true, false, false, true, 0);
        ResultSet noReasons = placementRow(3L, true, false, false, true, 0);
        when(noReasons.getString("reason_codes")).thenReturn("[]");
        rows(placed, old, noReasons);

        List<LoadPlanReadRepository.PlacementRow> placements = repository.findPlacements(List.of(5L));

        PlacementDetailResponse first = placements.get(0).placement();
        assertThat(first.getReasonCodes()).containsExactly("PINNED", "HEAVY_LOW");
        assertThat(first.getStackPressureKgM2()).isEqualByComparingTo("412.5");
        assertThat(first.getTopLoadCapacityKgM2()).isEqualByComparingTo("5000");
        assertThat(first.getSupportRatio()).isEqualByComparingTo("0.8125");
        assertThat(first.getDistanceToDoorCm()).isEqualByComparingTo("120");
        PlacementDetailResponse second = placements.get(1).placement();
        assertThat(second.getReasonCodes()).isNull();
        assertThat(second.getStackPressureKgM2()).isNull();
        assertThat(second.getTopLoadCapacityKgM2()).isNull();
        assertThat(second.getSupportRatio()).isNull();
        assertThat(second.getDistanceToDoorCm()).isNull();
        assertThat(placements.get(2).placement().getReasonCodes()).isEmpty();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("pp.reason_codes", "pp.stack_pressure_kg_m2", "pp.top_load_capacity_kg_m2",
                "pp.support_ratio", "pp.distance_to_door_cm");
    }

    /** Dấu hàng của kiện đi ngay trong câu đọc chỗ xếp, không thêm bảng nào ngoài bốn bảng đã nối sẵn. */
    @Test
    void placementsCarryTheMarksOfTheirPackage() throws SQLException {
        ResultSet byLevel = placementRow(3L, true, false, false, true, 0);
        when(byLevel.getString("handling_class")).thenReturn("HAZARDOUS");
        when(byLevel.getInt("fragility_level")).thenReturn(3);
        when(byLevel.getBoolean("upright_only")).thenReturn(true);
        when(byLevel.getString("packaging_kind")).thenReturn("WOOD_CRATE");
        ResultSet byType = placementRow(3L, true, false, false, true, 0);
        when(byType.getString("handling_class")).thenReturn("STANDARD");
        when(byType.getBoolean("is_fragile")).thenReturn(true);
        ResultSet plain = placementRow(3L, true, false, false, true, 0);
        when(plain.getString("handling_class")).thenReturn("STANDARD");
        ResultSet withoutPackage = placementRow(null, false, false, false, false, 0);
        rows(byLevel, byType, plain, withoutPackage);

        List<LoadPlanReadRepository.PlacementRow> placements = repository.findPlacements(List.of(5L));

        assertThat(placements).extracting(row -> row.placement().getHandlingClass())
                .containsExactly("HAZARDOUS", "STANDARD", "STANDARD", null);
        assertThat(placements).extracting(row -> row.placement().getFragile()).containsExactly(true, true, null, null);
        assertThat(placements).extracting(row -> row.placement().getKeepUpright())
                .containsExactly(true, null, null, null);
        assertThat(placements).extracting(row -> row.placement().getPackagingKind())
                .containsExactly("WOOD_CRATE", null, null, null);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("p.handling_class", "p.packaging_kind", "pt.is_fragile", "cpp.fragility_level");
        assertThat(sql.getValue().split("LEFT JOIN", -1)).hasSize(5);
    }

    /** Dấu không có thì bỏ hẳn khoá: chuyến 1.000 kiện không chở theo hàng nghìn chữ "false". */
    @Test
    void marksThatDoNotApplyAreLeftOutOfTheJson() {
        JsonMapper mapper = JsonMapper.builder().build();

        JsonNode marked = mapper.readTree(mapper.writeValueAsString(PlacementDetailResponse.builder()
                .handlingClass("FRAGILE").fragile(true).keepUpright(true).packagingKind("PALLET").build()));
        JsonNode plain = mapper.readTree(mapper.writeValueAsString(PlacementDetailResponse.builder()
                .handlingClass("STANDARD").build()));
        JsonNode undeclared = mapper.readTree(mapper.writeValueAsString(PlacementDetailResponse.builder().build()));

        assertThat(marked.get("handlingClass").asString()).isEqualTo("FRAGILE");
        assertThat(marked.get("fragile").asBoolean()).isTrue();
        assertThat(marked.get("keepUpright").asBoolean()).isTrue();
        assertThat(marked.get("packagingKind").asString()).isEqualTo("PALLET");
        assertThat(plain.get("handlingClass").asString()).isEqualTo("STANDARD");
        assertThat(fieldNames(plain)).doesNotContain("fragile", "keepUpright", "packagingKind");
        assertThat(fieldNames(undeclared)).doesNotContain("handlingClass", "fragile", "keepUpright", "packagingKind");
    }

    /** Web đọc đúng các tên này: đổi tên là vỡ hợp đồng. */
    @Test
    void indicatorAndReasonFieldsKeepTheirJsonNames() {
        JsonMapper mapper = JsonMapper.builder().build();
        PlanIndicatorsJson.Indicators read = PlanIndicatorsJson.indicators(PlanIndicatorsJsonTest.R3);
        PlacementDetailResponse placement = PlacementDetailResponse.builder()
                .stopId(70L).stopName("Kho Biên Hoà").stopSequence(1)
                .reasonCodes(List.of("PINNED")).stackPressureKgM2(BigDecimal.ZERO).supportRatio(BigDecimal.ONE)
                .build();
        LoadPlanDetailResponse plan = LoadPlanDetailResponse.builder()
                .planType(read.planType()).complete(read.complete()).planMetrics(read.planMetrics()).unfit(read.unfit())
                .placements(List.of(placement))
                .build();

        JsonNode json = mapper.readTree(mapper.writeValueAsString(plan));

        assertThat(json.get("planType").asString()).isEqualTo("GOM_DIEM_GIAO");
        assertThat(json.get("complete").asBoolean()).isFalse();
        JsonNode metrics = json.get("planMetrics");
        assertThat(fieldNames(metrics)).containsExactlyInAnyOrder("usedLengthCm", "usedLengthRatio", "volumeFill",
                "weightFill", "packedCount", "totalCount", "stopOverlapCm", "weightHeightKgcm", "minSupportRatio",
                "stops", "packageTypes", "restraint", "reference");
        assertThat(fieldNames(metrics.get("stops").get(0))).containsExactlyInAnyOrder("stopId", "stopName",
                "stopSequence", "packageCount", "volumeCm3", "weightKg", "startXCm", "endXCm", "farthestFromDoorCm",
                "unloadOrder");
        assertThat(metrics.get("stops").get(0).get("unloadOrder").get(0).isNumber()).isTrue();
        assertThat(metrics.get("stops").get(1).get("unloadOrder").isNull()).isTrue();
        assertThat(fieldNames(metrics.get("packageTypes").get(0))).containsExactlyInAnyOrder("packageTypeId",
                "packageTypeName", "packageCount", "onFloorCount", "upperCount", "maxTopLoadKg", "topLoadLimitKg",
                "maxLoadRatio", "minSupportRatio");
        // Không giới hạn tải trên: gửi null, không phải 0.
        assertThat(metrics.get("packageTypes").get(1).get("topLoadLimitKg").isNull()).isTrue();
        assertThat(fieldNames(metrics.get("restraint"))).containsExactlyInAnyOrder("looseCount", "tipCount",
                "slideCount", "packages", "brakingG", "corneringG", "friction", "maxGapCm", "frictionAssumed");
        assertThat(fieldNames(metrics.get("restraint").get("packages").get(0)))
                .containsExactlyInAnyOrder("packageId", "tipsWhen", "slidesWhen");
        assertThat(fieldNames(metrics.get("reference"))).containsExactlyInAnyOrder("cogXCm", "cogYCm", "cogZCm",
                "frontAxleKg", "rearAxleKg");
        assertThat(fieldNames(json.get("unfit"))).containsExactlyInAnyOrder("kind", "reasons", "unplacedPackageIds");
        assertThat(fieldNames(json.get("unfit").get("reasons").get(0)))
                .containsExactlyInAnyOrder("code", "packageIds");
        JsonNode first = json.get("placements").get(0);
        assertThat(first.get("reasonCodes").get(0).asString()).isEqualTo("PINNED");
        assertThat(fieldNames(first)).contains("stopId", "stopName", "stopSequence", "reasonCodes",
                "stackPressureKgM2", "topLoadCapacityKgM2", "supportRatio", "distanceToDoorCm")
                .doesNotContain("stopZoneId", "stopZoneName");
        // Trống thì vẫn gửi null, không bỏ trường.
        assertThat(first.get("topLoadCapacityKgM2").isNull()).isTrue();
        JsonNode empty = mapper.readTree(mapper.writeValueAsString(LoadPlanDetailResponse.builder().build()));
        for (String field : List.of("planType", "complete", "planMetrics", "unfit")) {
            assertThat(empty.get(field).isNull()).as(field).isTrue();
        }
        assertThat(fieldNames(empty)).contains("planName", "objective", "candidateLabel")
                .doesNotContain("planScore", "candidateProfile", "duplicateOf", "rehandlingCount", "stopZones");
    }

    private static List<String> fieldNames(JsonNode node) {
        return List.copyOf(node.propertyNames());
    }
    // ---- Review 3 giai đoạn 5, lớp 3: xe nhỏ hơn cũng chở hết hàng ------------------------------------------------------

    private static final String SMALLER = "{\"code\": \"SMALLER_VEHICLE_FITS\", \"package_ids\": [], \"vehicle_id\": \"12\","
            + " \"placed\": 30, \"total\": 30}";

    /** Dòng job cho truy vấn trạng thái, dòng xe (hoặc không có) cho truy vấn tên xe nhỏ hơn. */
    @SuppressWarnings("unchecked")
    private void jobAndVehicle(ResultSet job, ResultSet vehicle, ResultSet... otherTrips) {
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<Object> mapper = invocation.getArgument(2);
            if (sql.contains("FROM vehicles v")) {
                Map<String, Object> params = invocation.getArgument(1);
                assertThat(params).containsEntry("jobId", 42L).containsEntry("vehicleId", 12L);
                return vehicle == null ? List.of() : List.of(mapper.mapRow(vehicle, 0));
            }
            if (sql.contains("JOIN trips other")) {
                List<Object> rows = new java.util.ArrayList<>();
                for (ResultSet other : otherTrips) {
                    rows.add(mapper.mapRow(other, rows.size()));
                }
                return rows;
            }
            return List.of(mapper.mapRow(job, 0));
        });
    }

    @Test
    void smallerVehicleEntryIsItsOwnFieldAndNeverADataWarning() throws SQLException {
        ResultSet job = mock(ResultSet.class);
        when(job.getLong("id")).thenReturn(42L);
        when(job.getString("data_warnings")).thenReturn(
                "[{\"code\": \"PACKAGE_TYPE_MISSING\", \"package_ids\": [\"4\"]}, " + SMALLER + "]");
        ResultSet vehicle = mock(ResultSet.class);
        when(vehicle.getString("name")).thenReturn("Xe 2 tấn");
        when(vehicle.getString("license_plate")).thenReturn("51C-012.34");
        jobAndVehicle(job, vehicle);

        assertThat(repository.findJobStatus(42L)).hasValueSatisfying(status -> {
            assertThat(status.getDataWarnings())
                    .containsExactly(new DataWarningResponse("PACKAGE_TYPE_MISSING", List.of("4")));
            assertThat(status.getSmallerVehicle()).isEqualTo(new fu.se184491.loadmaster_be.dto.response.optimization
                    .SmallerVehicleResponse("12", "Xe 2 tấn", "51C-012.34", 30, 30));
        });
    }

    @Test
    void smallerVehicleOfAnotherCompanyOrDeletedIsDropped() throws SQLException {
        ResultSet job = mock(ResultSet.class);
        when(job.getLong("id")).thenReturn(42L);
        when(job.getString("data_warnings")).thenReturn("[" + SMALLER + "]");
        jobAndVehicle(job, null);

        assertThat(repository.findJobStatus(42L)).hasValueSatisfying(status -> {
            assertThat(status.getSmallerVehicle()).isNull();
            assertThat(status.getDataWarnings()).isEmpty();
        });
    }

    @Test
    void smallerVehicleEntryParsing() {
        assertThat(LoadPlanReadRepository.smallerVehicle(
                "[{\"code\": \"SMALLER_VEHICLE_FITS\", \"vehicleId\": 7, \"placed\": 5, \"total\": 5}]"))
                .isEqualTo(new fu.se184491.loadmaster_be.dto.response.optimization
                        .SmallerVehicleResponse("7", null, null, 5, 5));
        assertThat(LoadPlanReadRepository.smallerVehicle(
                "[{\"code\": \"SMALLER_VEHICLE_FITS\", \"vehicle_id\": \"x1\"}]")).isNull();
        assertThat(LoadPlanReadRepository.smallerVehicle("[{\"code\": \"PACKAGE_TYPE_MISSING\"}]")).isNull();
        assertThat(LoadPlanReadRepository.smallerVehicle("{not json")).isNull();
        assertThat(LoadPlanReadRepository.smallerVehicle(null)).isNull();
    }

    private static ResultSet otherTrip(String code, String departure) throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getTimestamp("own_departure")).thenReturn(java.sql.Timestamp.valueOf("2027-01-05 08:00:00"));
        when(row.getString("trip_code")).thenReturn(code);
        when(row.getTimestamp("departure_time"))
                .thenReturn(departure == null ? null : java.sql.Timestamp.valueOf(departure));
        return row;
    }

    @Test
    void smallerVehicleCarriesItsOtherTripsOfTheDay() throws SQLException {
        ResultSet job = mock(ResultSet.class);
        when(job.getLong("id")).thenReturn(42L);
        when(job.getString("data_warnings")).thenReturn("[" + SMALLER + "]");
        ResultSet vehicle = mock(ResultSet.class);
        when(vehicle.getString("name")).thenReturn("Xe 2 tấn");
        ResultSet sameDay = otherTrip("TRIP-A", "2027-01-05 14:00:00");
        ResultSet nextDay = otherTrip("TRIP-B", "2027-01-06 00:00:00");
        ResultSet noTime = otherTrip("TRIP-C", null);
        jobAndVehicle(job, vehicle, sameDay, nextDay, noTime);

        assertThat(repository.findJobStatus(42L)).hasValueSatisfying(status -> {
            assertThat(status.getSmallerVehicle().scheduleConflicts())
                    .containsExactly(new fu.se184491.loadmaster_be.dto.response.trip.ScheduleConflict("TRIP-A",
                            java.time.LocalDateTime.of(2027, 1, 5, 14, 0)));
            assertThat(status.getSmallerVehicle().scheduleUnknown()).containsExactly("TRIP-C");
        });
    }
}
