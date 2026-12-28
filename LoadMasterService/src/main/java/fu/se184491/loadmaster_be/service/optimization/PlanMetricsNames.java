package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlanMetricsResponse;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Ghép tên điểm giao, thứ tự điểm và tên loại kiện vào bảng chỉ số. Dịch vụ tối ưu chỉ ghi mã; tên đọc lúc trả về nên
 * luôn là tên hiện tại. Không tìm được thì tên để null, không đoán.
 */
public final class PlanMetricsNames {

    private PlanMetricsNames() {
    }

    public static Set<Long> packageTypeIds(PlanMetricsResponse metrics) {
        return metrics == null ? Set.of() : metrics.packageTypes().stream()
                .map(PlanMetricsResponse.PackageType::packageTypeId).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    public static PlanMetricsResponse named(PlanMetricsResponse metrics, List<PlacementDetailResponse> placements,
                                            Map<Long, String> packageTypeNames) {
        if (metrics == null) {
            return null;
        }
        Map<Long, PlacementDetailResponse> byStop = new HashMap<>();
        Map<Long, PlacementDetailResponse> byPackage = new HashMap<>();
        for (PlacementDetailResponse placement : placements) {
            if (placement.getStopId() != null) {
                byStop.putIfAbsent(placement.getStopId(), placement);
            }
            if (placement.getPackageId() != null) {
                byPackage.putIfAbsent(placement.getPackageId(), placement);
            }
        }
        return new PlanMetricsResponse(metrics.usedLengthCm(), metrics.usedLengthRatio(), metrics.volumeFill(),
                metrics.weightFill(), metrics.packedCount(), metrics.totalCount(), metrics.stopOverlapCm(),
                metrics.weightHeightKgcm(), metrics.minSupportRatio(),
                metrics.stops().stream().map(stop -> named(stop, byStop, byPackage)).toList(),
                metrics.packageTypes().stream().map(type -> named(type, packageTypeNames)).toList(),
                metrics.restraint(), metrics.reference());
    }

    /** Điểm giao lấy từ chỗ xếp của chính phương án; chỉ số không mang mã điểm thì suy từ kiện dỡ ở điểm đó. */
    private static PlanMetricsResponse.Stop named(PlanMetricsResponse.Stop stop, Map<Long, PlacementDetailResponse> byStop,
                                                  Map<Long, PlacementDetailResponse> byPackage) {
        PlacementDetailResponse at = stop.stopId() != null ? byStop.get(stop.stopId())
                : stop.unloadOrder() == null ? null : stop.unloadOrder().stream().map(byPackage::get)
                .filter(placement -> placement != null && placement.getStopId() != null).findFirst().orElse(null);
        if (at == null) {
            return stop;
        }
        return new PlanMetricsResponse.Stop(at.getStopId(), at.getStopName(),
                at.getStopSequence() != null ? at.getStopSequence() : stop.stopSequence(), stop.packageCount(),
                stop.volumeCm3(), stop.weightKg(), stop.startXCm(), stop.endXCm(), stop.farthestFromDoorCm(),
                stop.unloadOrder());
    }

    private static PlanMetricsResponse.PackageType named(PlanMetricsResponse.PackageType type, Map<Long, String> names) {
        String name = type.packageTypeId() == null ? null : names.get(type.packageTypeId());
        return new PlanMetricsResponse.PackageType(type.packageTypeId(), name, type.packageCount(), type.onFloorCount(),
                type.upperCount(), type.maxTopLoadKg(), type.topLoadLimitKg(), type.maxLoadRatio(), type.minSupportRatio());
    }
}
