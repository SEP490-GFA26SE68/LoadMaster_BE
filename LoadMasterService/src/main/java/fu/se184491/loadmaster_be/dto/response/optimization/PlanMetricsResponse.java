package fu.se184491.loadmaster_be.dto.response.optimization;

import java.util.List;

/**
 * Chỉ số của một phương án xếp hàng, dịch vụ tối ưu tính trên đúng cách xếp đã lưu ({@code load_plans.plan_score}).
 * Độ dài: cm, khối lượng: kg, tỷ lệ: 0..1. Số nào dịch vụ tối ưu không có thì null — không đổi thành 0.
 */
public record PlanMetricsResponse(
        /** Chiều dài thùng đã dùng, đo từ vách trước tới mặt sau kiện xa nhất. */
        Double usedLengthCm,
        Double usedLengthRatio,
        Double volumeFill,
        Double weightFill,
        Integer packedCount,
        Integer totalCount,
        /** Tổng đoạn thùng mà hàng của hai điểm giao cùng chiếm; 0 khi các điểm giao tách hẳn. */
        Double stopOverlapCm,
        /** Tổng khối lượng × cao độ trọng tâm của các kiện: càng nhỏ thì hàng nặng càng nằm thấp. */
        Double weightHeightKgcm,
        Double minSupportRatio,
        List<Stop> stops,
        List<PackageType> packageTypes,
        /** Kiện cần chằng khi phanh / vào cua; null khi dịch vụ tối ưu không kiểm. */
        Restraint restraint,
        Reference reference) {

    /** Hàng của một điểm giao trên thùng. {@code unloadOrder}: mã kiện theo thứ tự dỡ, null khi không dựng được. */
    public record Stop(Long stopId, String stopName, Integer stopSequence, Integer packageCount, Double volumeCm3,
                       Double weightKg, Double startXCm, Double endXCm, Double farthestFromDoorCm, List<Long> unloadOrder) {
    }

    /** Hàng của một loại kiện. {@code topLoadLimitKg} null là không khai giới hạn tải đặt phía trên. */
    public record PackageType(Long packageTypeId, String packageTypeName, Integer packageCount, Integer onFloorCount,
                              Integer upperCount, Double maxTopLoadKg, Double topLoadLimitKg, Double maxLoadRatio,
                              Double minSupportRatio) {
    }

    /** {@code frictionAssumed}: hệ số ma sát là số giả định, chưa đo. */
    public record Restraint(Integer looseCount, Integer tipCount, Integer slideCount, List<RestraintPackage> packages,
                            Double brakingG, Double corneringG, Double friction, Double maxGapCm, Boolean frictionAssumed) {
    }

    public record RestraintPackage(Long packageId, List<String> tipsWhen, List<String> slidesWhen) {
    }

    /** Chỉ để tham khảo, không chặn gì. Xe chưa khai trục thì không có tải trục. */
    public record Reference(Double cogXCm, Double cogYCm, Double cogZCm, Double frontAxleKg, Double rearAxleKg) {
    }
}
