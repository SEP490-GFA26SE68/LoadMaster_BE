package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.dto.response.optimization.PlanMetricsResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlanUnfitResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** JSON của cột {@code load_plans.plan_score} do dịch vụ tối ưu ghi (schema r3) → chỉ số của phương án. */
class PlanIndicatorsJsonTest {

    static final String R3 = """
            {"schema": "r3", "plan_name": "GOM_DIEM_GIAO", "complete": false,
             "plan_metrics": {
               "used_length_cm": 459.0, "used_length_ratio": 0.74, "volume_fill": 0.61, "weight_fill": 0.4,
               "packed_count": 79, "total_count": 80, "stop_overlap_cm": 12.5, "weight_height_kgcm": 123456.0,
               "min_support_ratio": 0.82,
               "stops": [{"stop_index": 1, "stop_id": "70", "package_count": 2, "volume_cm3": 48000.0, "weight_kg": 30.0,
                          "x_start_cm": 300.0, "x_end_cm": 459.0, "farthest_from_door_cm": 220.0,
                          "unload_order": ["102", "101"]},
                         {"stop_index": 2, "stop_id": null, "package_count": 1, "volume_cm3": 24000.0, "weight_kg": 9.5,
                          "x_start_cm": 0.0, "x_end_cm": 40.0, "farthest_from_door_cm": 520.0, "unload_order": null}],
               "package_types": [{"package_type_id": "3", "package_count": 40, "on_floor_count": 10, "upper_count": 30,
                                  "max_top_load_kg": 35.0, "top_load_limit_kg": 60.0, "max_load_ratio": 0.58,
                                  "min_support_ratio": 0.9},
                                 {"package_type_id": null, "package_count": 1, "on_floor_count": 1, "upper_count": 0,
                                  "max_top_load_kg": 0.0, "top_load_limit_kg": null, "max_load_ratio": null,
                                  "min_support_ratio": 1.0}],
               "restraint": {"loose_count": 31, "tip_count": 4, "slide_count": 30,
                             "packages": [{"package_id": "101", "tips_when": ["BRAKING", "CORNERING"],
                                           "slides_when": ["BRAKING"]}],
                             "braking_g": 0.8, "cornering_g": 0.5, "friction": 0.3, "max_gap_cm": 15.0,
                             "friction_assumed": true},
               "reference": {"cog_x_cm": 210.0, "cog_y_cm": 101.0, "cog_z_cm": 64.0, "front_axle_kg": null,
                             "rear_axle_kg": null}},
             "unfit": {"kind": "CANNOT_FIT", "reasons": [{"code": "PACKAGE_CANNOT_PASS_DOOR", "package_ids": ["107"]}],
                       "unplaced_package_ids": ["107"]}}
            """;

    @Test
    void readsEveryIndicatorWrittenByTheOptimizerWithNumericIds() {
        PlanIndicatorsJson.Indicators read = PlanIndicatorsJson.indicators(R3);

        assertThat(read.planType()).isEqualTo("GOM_DIEM_GIAO");
        assertThat(read.complete()).isFalse();
        // Điểm giao chưa có tên; số thứ tự tạm là stop_index (đếm từ 1), chỗ ghép tên thay bằng số thật của chuyến.
        assertThat(read.planMetrics()).isEqualTo(new PlanMetricsResponse(459.0, 0.74, 0.61, 0.4, 79, 80, 12.5, 123456.0,
                0.82,
                List.of(new PlanMetricsResponse.Stop(70L, null, 1, 2, 48000.0, 30.0, 300.0, 459.0, 220.0, List.of(102L, 101L)),
                        new PlanMetricsResponse.Stop(null, null, 2, 1, 24000.0, 9.5, 0.0, 40.0, 520.0, null)),
                List.of(new PlanMetricsResponse.PackageType(3L, null, 40, 10, 30, 35.0, 60.0, 0.58, 0.9),
                        new PlanMetricsResponse.PackageType(null, null, 1, 1, 0, 0.0, null, null, 1.0)),
                new PlanMetricsResponse.Restraint(31, 4, 30,
                        List.of(new PlanMetricsResponse.RestraintPackage(101L, List.of("BRAKING", "CORNERING"),
                                List.of("BRAKING"))),
                        0.8, 0.5, 0.3, 15.0, true),
                new PlanMetricsResponse.Reference(210.0, 101.0, 64.0, null, null)));
        assertThat(read.unfit()).isEqualTo(new PlanUnfitResponse("CANNOT_FIT",
                List.of(new PlanUnfitResponse.Reason("PACKAGE_CANNOT_PASS_DOOR", List.of(107L))), List.of(107L)));
    }

    /** Điểm J của phương án cũ, cột trống, JSON hỏng: không có gì, không bịa số. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "{not json", "[1, 2]", "null", "\"r3\"",
            "{\"profile\": \"B\", \"j\": 61.25, \"u_vol\": 0.42, \"components\": []}",
            "{\"schema\": \"r2\", \"plan_name\": \"GON_NHAT\", \"complete\": true}"})
    void oldOrBrokenJsonHasNoIndicators(String raw) {
        assertThat(PlanIndicatorsJson.indicators(raw)).isEqualTo(new PlanIndicatorsJson.Indicators(null, null, null, null, null));
    }

    @Test
    void manuallyEditedPlanKeepsItsNameButHasNoMetrics() {
        assertThat(PlanIndicatorsJson.indicators(PlanIndicatorsJson.withoutMetrics("VUNG_NHAT", true)))
                .isEqualTo(new PlanIndicatorsJson.Indicators("VUNG_NHAT", true, null, null, null));
        assertThat(PlanIndicatorsJson.indicators(PlanIndicatorsJson.withoutMetrics(null, true)))
                .isEqualTo(new PlanIndicatorsJson.Indicators(null, true, null, null, null));
    }

    @Test
    void nextBestPackingIsReadFromItsFlag() {
        assertThat(PlanIndicatorsJson.indicators("""
                {"schema": "r3", "plan_name": "GOM_DIEM_GIAO", "complete": true, "alternative": true}
                """).alternative()).isTrue();
        assertThat(PlanIndicatorsJson.indicators(R3).alternative()).isNull();
    }

    @Test
    void unknownPlanNameAndMissingOrMistypedFieldsStayNull() {
        PlanIndicatorsJson.Indicators read = PlanIndicatorsJson.indicators("""
                {"schema": "r3", "plan_name": "NHANH_NHAT", "complete": "yes",
                 "plan_metrics": {"used_length_cm": "459", "packed_count": 3, "stops": "x",
                                  "package_types": [7, {"package_type_id": "abc", "package_count": 1}]},
                 "unfit": []}
                """);

        assertThat(read.planType()).isNull();
        assertThat(read.complete()).isNull();
        assertThat(read.unfit()).isNull();
        PlanMetricsResponse metrics = read.planMetrics();
        assertThat(metrics.usedLengthCm()).isNull();
        assertThat(metrics.packedCount()).isEqualTo(3);
        assertThat(metrics.stops()).isEmpty();
        assertThat(metrics.packageTypes()).containsExactly(
                new PlanMetricsResponse.PackageType(null, null, 1, null, null, null, null, null, null));
        assertThat(metrics.restraint()).isNull();
        assertThat(metrics.reference()).isEqualTo(new PlanMetricsResponse.Reference(null, null, null, null, null));
    }

    @Test
    void reasonCodesKeepTheirOrderAndDropBlanks() {
        assertThat(PlanIndicatorsJson.reasonCodes("[\"GROUP_STOP\", \" \", 7, \"HEAVY_LOW\"]"))
                .containsExactly("GROUP_STOP", "HEAVY_LOW");
        assertThat(PlanIndicatorsJson.reasonCodes("[]")).isEmpty();
        assertThat(PlanIndicatorsJson.reasonCodes(null)).isNull();
        assertThat(PlanIndicatorsJson.reasonCodes("{oops")).isNull();
    }
}
