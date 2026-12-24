package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlanMetricsResponse;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Tên điểm giao, thứ tự điểm và tên loại kiện ghép ở chỗ đọc; không tìm được thì để null, không đoán. */
class PlanMetricsNamesTest {

    private static final List<PlacementDetailResponse> PLACED = List.of(
            placed(101L, 70L, "Kho Tân Vạn", 1), placed(102L, 71L, "Siêu thị Thủ Đức", 2));

    private static PlacementDetailResponse placed(Long packageId, Long stopId, String stopName, int sequence) {
        return PlacementDetailResponse.builder().packageId(packageId).stopId(stopId).stopName(stopName)
                .stopSequence(sequence).build();
    }

    private static PlanMetricsResponse.Stop stop(Long stopId, int index, List<Long> unloadOrder) {
        return new PlanMetricsResponse.Stop(stopId, null, index, 1, 48000.0, 30.0, 0.0, 60.0, 520.0, unloadOrder);
    }

    private static PlanMetricsResponse metrics(PlanMetricsResponse.Stop stop, Long... typeIds) {
        return new PlanMetricsResponse(60.0, 0.1, 0.1, null, 2, 2, 0.0, 1.0, 1.0, List.of(stop),
                Arrays.stream(typeIds).map(id -> new PlanMetricsResponse.PackageType(id, null, 1, 1, 0, 0.0, null, null,
                        1.0)).toList(), null, new PlanMetricsResponse.Reference(null, null, null, null, null));
    }

    private static PlanMetricsResponse.Stop namedStop(PlanMetricsResponse.Stop stop) {
        return PlanMetricsNames.named(metrics(stop), PLACED, Map.of()).stops().getFirst();
    }

    @Test
    void aStopTakesTheNameAndTheSequenceOfTheTrip() {
        PlanMetricsResponse.Stop named = namedStop(stop(71L, 1, null));

        assertThat(named.stopName()).isEqualTo("Siêu thị Thủ Đức");
        assertThat(named.stopSequence()).isEqualTo(2);
        assertThat(named.unloadOrder()).isNull();
    }

    @Test
    void aStopWithoutAnIdIsFoundThroughThePackagesUnloadedThere() {
        PlanMetricsResponse.Stop named = namedStop(stop(null, 1, List.of(999L, 102L)));

        assertThat(named.stopId()).isEqualTo(71L);
        assertThat(named.stopName()).isEqualTo("Siêu thị Thủ Đức");
    }

    @Test
    void anUnknownStopKeepsItsNumbersAndHasNoName() {
        assertThat(namedStop(stop(99L, 3, null))).isEqualTo(stop(99L, 3, null));
        assertThat(namedStop(stop(null, 3, null))).isEqualTo(stop(null, 3, null));
    }

    @Test
    void packageTypesTakeTheirNamesAndAnUnknownTypeHasNone() {
        PlanMetricsResponse metrics = metrics(stop(70L, 1, null), 3L, 4L, null);

        assertThat(PlanMetricsNames.packageTypeIds(metrics)).containsExactlyInAnyOrder(3L, 4L);
        assertThat(PlanMetricsNames.named(metrics, PLACED, Map.of(3L, "Thùng carton 5 lớp")).packageTypes())
                .extracting(PlanMetricsResponse.PackageType::packageTypeName)
                .containsExactly("Thùng carton 5 lớp", null, null);
    }

    @Test
    void aPlanWithoutMetricsStaysWithout() {
        assertThat(PlanMetricsNames.named(null, PLACED, Map.of())).isNull();
        assertThat(PlanMetricsNames.packageTypeIds(null)).isEmpty();
    }
}
