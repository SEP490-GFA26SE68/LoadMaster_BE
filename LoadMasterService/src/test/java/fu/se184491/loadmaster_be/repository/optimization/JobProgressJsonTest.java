package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobProgressResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobProgressResponse.Search;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** Cột optimization_jobs.progress: khoá của bản cũ, khoá mới, khoá hỏng và giai đoạn lạ. */
class JobProgressJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String OLD = """
            "stage": "IMPROVING", "algorithm": "SA", "layouts_tried": 6, "total_packages": 97,
            "best_placed_count": 87, "best_volume_percent": 54.5, "updated_at": "2026-11-27T01:15:02Z\"""";
    private static final String SEARCH = """
            {"evaluations": 5120, "elapsed_sec": 3.2, "budget_sec": 8, "placed": 90, "volume_percent": 56.1,
             "used_length_cm": 498.5}""";
    private static final List<String> NEW_FIELDS =
            List.of("layoutsPlanned", "bestUsedLengthCm", "activity", "search", "trace", "layoutSeq");

    @Test
    void progressOfAnOlderServiceIsReadWithoutTheNewFields() {
        OptimizationJobProgressResponse progress = JobProgressJson.read("{" + OLD + "}");

        assertThat(progress).isEqualTo(new OptimizationJobProgressResponse("IMPROVING", "SA", 6, 97, 87, 54.5,
                Instant.parse("2026-11-27T01:15:02Z"), null, null, null, null, null, null));
        assertThat(names(progress)).containsExactlyInAnyOrder("stage", "algorithm", "layoutsTried", "totalPackages",
                "bestPlacedCount", "bestVolumePercent", "updatedAt");
    }

    @Test
    void newKeysAreReadAsWritten() {
        OptimizationJobProgressResponse progress = JobProgressJson.read("{" + OLD + """
                , "layouts_planned": 6, "best_used_length_cm": 512, "activity": "SMALLER_VEHICLE",
                "search": %s, "trace": [[1.2, 87, 54.5, 512], [9, 90, 56.1, 498.5]]}""".formatted(SEARCH));

        assertThat(progress.layoutsPlanned()).isEqualTo(6);
        assertThat(progress.bestUsedLengthCm()).isEqualTo(512.0);
        assertThat(progress.activity()).isEqualTo("SMALLER_VEHICLE");
        assertThat(progress.search()).isEqualTo(new Search(5120, 3.2, 8.0, 90, 56.1, 498.5));
        assertThat(progress.trace()).containsExactly(List.of(1.2, 87, 54.5, 512), List.of(9, 90, 56.1, 498.5));
        assertThat(JSON.writeValueAsString(progress)).contains("\"trace\":[[1.2,87,54.5,512],[9,90,56.1,498.5]]");
    }

    /** Gói cách xếp nặng tới 25 KB nên chỉ có ở đường best-layout; phản hồi trạng thái chỉ mang số thứ tự của nó. */
    @Test
    void theStatusCarriesTheNumberOfTheLayoutButNeverTheLayoutItself() {
        OptimizationJobProgressResponse progress = JobProgressJson.read("{" + OLD + """
                , "layout_seq": 2, "best_layout": [[0, 0, 0, 600, 470, 400, 4]]}""");

        assertThat(progress.layoutSeq()).isEqualTo(2);
        assertThat(JSON.writeValueAsString(progress)).contains("\"layoutSeq\":2").doesNotContain("600", "470");
        assertThat(names(progress)).containsExactlyInAnyOrder("stage", "algorithm", "layoutsTried", "totalPackages",
                "bestPlacedCount", "bestVolumePercent", "updatedAt", "layoutSeq");
    }

    @Test
    void aSearchWithoutAPlanYetLeavesItsThreeNumbersOut() {
        OptimizationJobProgressResponse progress = JobProgressJson.read("{" + OLD + """
                , "search": {"evaluations": 0, "elapsed_sec": 0, "budget_sec": 8, "placed": null, "volume_percent": null,
                "used_length_cm": null}}""");

        assertThat(progress.search()).isEqualTo(new Search(0, 0.0, 8.0, null, null, null));
        assertThat(JSON.valueToTree(progress).get("search").propertyNames())
                .containsExactlyInAnyOrder("evaluations", "elapsedSec", "budgetSec");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"layouts_planned\": \"6\"",
            "\"best_used_length_cm\": \"dài\"",
            "\"activity\": \"DANCING\"",
            "\"activity\": 7",
            "\"search\": [1, 2]",
            "\"search\": {\"evaluations\": \"nhiều\", \"elapsed_sec\": 1, \"budget_sec\": 8}",
            "\"search\": {\"evaluations\": 10, \"budget_sec\": 8}",
            "\"trace\": 5",
            "\"trace\": []",
            "\"trace\": [[1, 2, 3]]",
            "\"trace\": [[1, 87, 54.5, 512], [2, null, 54.5, 512]]",
            "\"trace\": [[1, 87, 54.5, 512], \"x\"]",
            "\"layout_seq\": \"2\"",
            "\"layout_seq\": 1.5",
    })
    void aBrokenKeyIsDroppedAloneAndNeverTakesTheRestDown(String broken) {
        OptimizationJobProgressResponse progress = JobProgressJson.read("{" + OLD + ", " + broken + "}");

        assertThat(progress.stage()).isEqualTo("IMPROVING");
        assertThat(progress.bestPlacedCount()).isEqualTo(87);
        assertThat(names(progress)).doesNotContainAnyElementsOf(NEW_FIELDS);
    }

    @Test
    void oneBrokenKeyKeepsTheOtherNewKeys() {
        OptimizationJobProgressResponse progress = JobProgressJson.read("{" + OLD
                + ", \"layouts_planned\": 6, \"trace\": \"hỏng\", \"search\": " + SEARCH + "}");

        assertThat(progress.layoutsPlanned()).isEqualTo(6);
        assertThat(progress.search().evaluations()).isEqualTo(5120);
        assertThat(progress.trace()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "null", "[1, 2]", "{not json", "{\"layouts_tried\": 1}",
            "{\"stage\": \"DANCING\", \"layouts_tried\": 1, \"layouts_planned\": 6}"})
    void withoutAKnownStageThereIsNoProgress(String raw) {
        assertThat(JobProgressJson.read(raw)).isNull();
    }

    /** Đầy đủ nhất dịch vụ tối ưu có thể ghi: 40 điểm của một chuyến 1.000 kiện. */
    @Test
    void theNewFieldsAddAtMostOneAndAHalfKilobytes() {
        List<String> points = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            points.add(String.format(Locale.ROOT, "[%.1f, %d, 61.3, 1234.5]", 1.3 + 1.7 * i, 960 + i));
        }
        String full = "{" + OLD + ", \"layouts_planned\": 6, \"best_used_length_cm\": 1234.5, "
                + "\"activity\": \"SMALLER_VEHICLE\", \"search\": {\"evaluations\": 123456, \"elapsed_sec\": 28.4, "
                + "\"budget_sec\": 29.7, \"placed\": 999, \"volume_percent\": 61.3, \"used_length_cm\": 1234.5}, "
                + "\"trace\": [" + String.join(", ", points) + "]}";

        int added = bytes(JobProgressJson.read(full)) - bytes(JobProgressJson.read("{" + OLD + "}"));
        System.out.println("JOB PROGRESS added bytes: " + added);
        assertThat(added).isBetween(900, 1500);
    }

    private static int bytes(OptimizationJobProgressResponse progress) {
        return JSON.writeValueAsString(progress).getBytes(StandardCharsets.UTF_8).length;
    }

    private static List<String> names(OptimizationJobProgressResponse progress) {
        JsonNode node = JSON.valueToTree(progress);
        return List.copyOf(node.propertyNames());
    }
}
