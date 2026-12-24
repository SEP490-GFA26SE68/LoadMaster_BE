package fu.se184491.loadmaster_be.service.optimization.capacity;

import fu.se184491.loadmaster_be.dto.response.optimization.TripCapacityCheckResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.service.cargo.PackingProfileRules;
import fu.se184491.loadmaster_be.service.optimization.manual.ManualLayoutValidator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hàng của chuyến có vào được xe không, thuần, chỉ trên tổng số. Mọi kiểm ở đây
 * là điều kiện <b>cần</b>: vượt thì
 * không cách xếp nào chở đủ; qua được vẫn có thể còn kiện chưa xếp khi tối ưu.
 *
 * <p>
 * Đọc kiện như bộ giải đọc ({@code build_problem_request_for_trip}): kích thước
 * của kiện, thiếu thì của loại kiện;
 * khối lượng trống là 0. Kiện tắt xếp chồng, dễ vỡ hay có tải trên tối đa 0 là
 * không chịu hàng đè; chưa khai gì là chồng được. Không kết quả nào ở đây chặn lần
 * chạy khi bộ xếp Review 3 bật — vượt sàn hay vượt tải là cảnh báo.
 * Lòng thùng và tải trọng lấy từ loại xe của xe đang gán, vật cản không trừ
 * (cận lỏng hơn, vẫn là điều kiện cần).
 * </p>
 *
 * <p>
 * Sàn: không gì được đặt lên kiện không chịu hàng đè, nên hình chiếu đứng của
 * hai kiện như vậy không chồng lên
 * nhau (trừ ca hiếm một kiện bắc cầu qua khe hở phía trên). Tổng diện tích đáy
 * nhỏ nhất của chúng (theo các hướng được
 * phép) không quá diện tích sàn là điều kiện cần, không đủ — kể cả khi một kiện
 * nằm trên kiện khác chứ không trên sàn.
 * </p>
 */
public final class TripCapacityCheck {

    private static final double EPSILON = 1e-9;

    private TripCapacityCheck() {
    }

    /** Một kiện như bộ giải thấy: cm³, kg, cm² đáy nhỏ nhất. */
    public record Item(double volumeCm3, double weightKg, boolean mustLoad, boolean nonStackable,
            double minFootprintCm2) {
    }

    public static Item itemOf(CargoPackage cargoPackage, CargoPackagePackingProfile profile) {
        PackageType type = cargoPackage.getPackageType();
        double length = dimension(cargoPackage.getActualLength(), type == null ? null : type.getLength());
        double width = dimension(cargoPackage.getActualWidth(), type == null ? null : type.getWidth());
        double height = dimension(cargoPackage.getActualHeight(), type == null ? null : type.getHeight());
        double weight = cargoPackage.getActualWeightKg() == null ? 0 : cargoPackage.getActualWeightKg().doubleValue();

        double footprint = Double.POSITIVE_INFINITY;
        double[] base = { length, width, height };
        for (int rotation : PackingProfileRules.rotations(type, profile)) {
            double[] size = ManualLayoutValidator.orientedSize(base, rotation);
            footprint = Math.min(footprint, size[0] * size[1]);
        }
        if (Double.isInfinite(footprint)) {
            footprint = 0; // không hướng nào được phép: bộ giải không đặt được kiện, không tính vào sàn
        }
        boolean mustLoad = false; // Review 3 bỏ cờ bắt buộc xếp: phương án thiếu kiện bị chặn lúc duyệt
        return new Item(length * width * height, weight, mustLoad, PackingProfileRules.nonStackable(type, profile),
                footprint);
    }

    public static TripCapacityCheckResponse evaluate(Long tripId, Vehicle vehicle, List<Item> items) {
        VehicleType type = vehicle == null ? null : vehicle.getVehicleType();
        boolean interiorKnown = type != null && type.getInnerLength() != null && type.getInnerWidth() != null
                && type.getInnerHeight() != null;
        Double volumeM3 = interiorKnown
                ? (double) type.getInnerLength() * type.getInnerWidth() * type.getInnerHeight() / 1e6
                : null;
        Double floorM2 = interiorKnown ? (double) type.getInnerLength() * type.getInnerWidth() / 1e4 : null;
        Double payloadKg = type == null || type.getMaxPayloadKg() == null ? null : type.getMaxPayloadKg().doubleValue();

        double cargoM3 = 0, cargoKg = 0, mustM3 = 0, mustKg = 0, stackFloorM2 = 0, mustStackFloorM2 = 0;
        int mustCount = 0, nonStackableCount = 0;
        for (Item item : items) {
            cargoM3 += item.volumeCm3() / 1e6;
            cargoKg += item.weightKg();
            if (item.mustLoad()) {
                mustCount++;
                mustM3 += item.volumeCm3() / 1e6;
                mustKg += item.weightKg();
            }
            if (item.nonStackable()) {
                nonStackableCount++;
                stackFloorM2 += item.minFootprintCm2() / 1e4;
                if (item.mustLoad()) {
                    mustStackFloorM2 += item.minFootprintCm2() / 1e4;
                }
            }
        }

        List<Map<String, Object>> blocking = new ArrayList<>();
        List<Map<String, Object>> warnings = new ArrayList<>();
        exceeds(blocking, "MUST_LOAD_VOLUME_EXCEEDS", TripCapacityCheckResponse.BLOCKING,
                "mustLoadVolumeM3", mustM3, "vehicleVolumeM3", volumeM3, "overM3");
        exceeds(blocking, "MUST_LOAD_WEIGHT_EXCEEDS", TripCapacityCheckResponse.BLOCKING,
                "mustLoadWeightKg", mustKg, "vehiclePayloadKg", payloadKg, "overKg");
        // Non-stackable footprint is a warning, not a proven
        // necessary condition for every feasible layout.
        exceeds(warnings, "MUST_LOAD_FLOOR_EXCEEDS",
                TripCapacityCheckResponse.WARNING,
                "mustLoadNonStackableFootprintM2",
                mustStackFloorM2, "floorAreaM2", floorM2, "overM2");
        exceeds(warnings, "CARGO_VOLUME_EXCEEDS", TripCapacityCheckResponse.WARNING,
                "cargoVolumeM3", cargoM3, "vehicleVolumeM3", volumeM3, "overM3");
        exceeds(warnings, "CARGO_WEIGHT_EXCEEDS", TripCapacityCheckResponse.WARNING,
                "cargoWeightKg", cargoKg, "vehiclePayloadKg", payloadKg, "overKg");
        exceeds(warnings, "NON_STACKABLE_FLOOR_EXCEEDS", TripCapacityCheckResponse.WARNING,
                "nonStackableFootprintM2", stackFloorM2, "floorAreaM2", floorM2, "overM2");
        List<Map<String, Object>> issues = new ArrayList<>(blocking);
        issues.addAll(warnings);

        return new TripCapacityCheckResponse(tripId,
                vehicle == null ? null : vehicle.getId(),
                vehicle == null ? null : vehicle.getName(),
                round(volumeM3), round(payloadKg), round(floorM2),
                items.size(), round(cargoM3), round(cargoKg),
                mustCount, round(mustM3), round(mustKg),
                nonStackableCount, round(stackFloorM2), round(mustStackFloorM2),
                List.copyOf(issues));
    }

    private static void exceeds(List<Map<String, Object>> into, String code, String severity, String cargoKey,
            double cargo, String limitKey, Double limit, String overKey) {
        if (limit == null || cargo <= limit + EPSILON) {
            return;
        }
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("code", code);
        issue.put("severity", severity);
        double shownCargo = round(cargo);
        double shownLimit = round(limit.doubleValue());
        issue.put(cargoKey, shownCargo);
        issue.put(limitKey, shownLimit);
        // Hiệu của hai số đã làm tròn, để ba số trên màn khớp nhau.
        issue.put(overKey, round(shownCargo - shownLimit));
        into.add(issue);
    }

    /**
     * Kích thước của kiện, thiếu thì của loại kiện, thiếu cả hai thì 0 (bộ giải từ
     * chối kiện đó).
     */
    private static double dimension(BigDecimal actual, Integer fromType) {
        if (actual != null) {
            return actual.doubleValue();
        }
        return fromType == null ? 0 : fromType;
    }

    private static Double round(Double value) {
        return value == null ? null : round(value.doubleValue());
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
