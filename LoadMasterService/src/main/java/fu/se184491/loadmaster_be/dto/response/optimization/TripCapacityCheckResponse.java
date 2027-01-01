package fu.se184491.loadmaster_be.dto.response.optimization;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * Hàng của chuyến so với xe, chỉ trên tổng số (không xếp thử): {@code GET /api/trips/{tripId}/capacity-check} và
 * {@code errors} của {@code MUST_LOAD_EXCEEDS_VEHICLE}. Thể tích m³, diện tích m², khối lượng kg, làm tròn 2 chữ số.
 *
 * <p>Mỗi phần tử của {@code issues} có {@code code}, {@code severity} ({@code BLOCKING} | {@code WARNING}) và các số
 * liên quan. Xe chưa có (hoặc chưa khai tải trọng) thì các ô của xe là {@code null} và không có issue nào cần số đó.</p>
 *
 * @param dataWarnings cảnh báo dữ liệu kiện, cùng dạng với {@code dataWarnings} của job tối ưu; chỉ báo, không chặn.
 *                     {@code GET} luôn có mảng (rỗng khi không có gì); {@code errors} của
 *                     {@code MUST_LOAD_EXCEEDS_VEHICLE} không có trường này ({@code null}, không lên JSON)
 */
public record TripCapacityCheckResponse(
        Long tripId,
        Long vehicleId,
        String vehicleName,
        Double vehicleVolumeM3,
        Double vehiclePayloadKg,
        Double floorAreaM2,
        int cargoCount,
        double cargoVolumeM3,
        double cargoWeightKg,
        int mustLoadCount,
        double mustLoadVolumeM3,
        double mustLoadWeightKg,
        int nonStackableCount,
        double nonStackableFootprintM2,
        double mustLoadNonStackableFootprintM2,
        List<Map<String, Object>> issues,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        List<DataWarningResponse> dataWarnings
) {
    public static final String BLOCKING = "BLOCKING";
    public static final String WARNING = "WARNING";

    /** Kết quả chỉ có số, không kèm cảnh báo dữ liệu. */
    public TripCapacityCheckResponse(Long tripId, Long vehicleId, String vehicleName, Double vehicleVolumeM3,
                                     Double vehiclePayloadKg, Double floorAreaM2, int cargoCount, double cargoVolumeM3,
                                     double cargoWeightKg, int mustLoadCount, double mustLoadVolumeM3,
                                     double mustLoadWeightKg, int nonStackableCount, double nonStackableFootprintM2,
                                     double mustLoadNonStackableFootprintM2, List<Map<String, Object>> issues) {
        this(tripId, vehicleId, vehicleName, vehicleVolumeM3, vehiclePayloadKg, floorAreaM2, cargoCount, cargoVolumeM3,
                cargoWeightKg, mustLoadCount, mustLoadVolumeM3, mustLoadWeightKg, nonStackableCount,
                nonStackableFootprintM2, mustLoadNonStackableFootprintM2, issues, null);
    }

    public TripCapacityCheckResponse withDataWarnings(List<DataWarningResponse> warnings) {
        return new TripCapacityCheckResponse(tripId, vehicleId, vehicleName, vehicleVolumeM3, vehiclePayloadKg,
                floorAreaM2, cargoCount, cargoVolumeM3, cargoWeightKg, mustLoadCount, mustLoadVolumeM3, mustLoadWeightKg,
                nonStackableCount, nonStackableFootprintM2, mustLoadNonStackableFootprintM2, issues, warnings);
    }

    /** Có issue chặn chạy tối ưu. Không theo mẫu getter nên không lên JSON. */
    public boolean hasBlockingIssue() {
        return issues.stream().anyMatch(issue -> BLOCKING.equals(issue.get("severity")));
    }
}
