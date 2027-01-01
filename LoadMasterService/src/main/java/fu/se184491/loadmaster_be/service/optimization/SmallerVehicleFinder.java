package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.constant.optimization.OptimizationAlgorithm;
import fu.se184491.loadmaster_be.constant.optimization.PackingReview3;
import fu.se184491.loadmaster_be.dto.response.trip.TripVehicleConfigResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.VehicleCargoFit;
import fu.se184491.loadmaster_be.service.trip.VehicleScheduleConflicts;
import fu.se184491.loadmaster_be.service.trip.VehicleSuggestionService;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * Lớp 3 của gợi ý xe (Review 3 giai đoạn 5, _fix/r3/gd5/thiet-ke.md G9): xe nhỏ hơn liền trước để job Ultimate thử thêm
 * sau phần chính — xe LỚN NHẤT trong các xe nhỏ hơn xe của chuyến (thứ tự G12: thể tích lòng thùng, tải trọng, tên),
 * rảnh ở kho xuất phát và qua lớp 1 với hàng của chuyến. Chỉ khi cờ PACKING_REVIEW3 bật, job hạng Ultimate
 * ({@code EP_DBLF_GA_AI}) và không giữ kiện ghim. Không có xe, hay lỗi khi đọc → {@code null}: job chạy như trước.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SmallerVehicleFinder {

    private final TripRepository tripRepository;
    private final VehicleRepository vehicleRepository;
    private final TripPackageResolver tripPackageResolver;
    private final VehicleDepartureEligibility vehicleEligibility;

    @Value(PackingReview3.FLAG)
    private boolean packingReview3;

    /** Mã xe nhỏ hơn cho job, hoặc null. Không bao giờ ném. */
    @Transactional(readOnly = true)
    public Long forJob(OptimizationJob job) {
        try {
            if (!packingReview3 || job == null || job.getAlgorithmName() != OptimizationAlgorithm.EP_DBLF_GA_AI
                    || job.getParentPlanId() != null || job.getTrip() == null) {
                return null;
            }
            Trip trip = tripRepository.findById(job.getTrip().getId()).orElse(null);
            if (trip == null || trip.getCompany() == null || trip.getVehicle() == null
                    || trip.getVehicle().getVehicleType() == null) {
                return null;
            }
            Long warehouseId = trip.getOriginWarehouse() == null ? null : trip.getOriginWarehouse().getId();
            TripVehicleConfigResponse current = TripVehicleConfigResponse.of(trip.getVehicle());
            List<CargoPackage> cargo = tripPackageResolver.packagesOfTrip(trip.getId());
            VehicleScheduleConflicts schedules = VehicleScheduleConflicts.load(tripRepository, trip.getCompany().getId(),
                    trip.getDepartureTime(), trip.getId());
            boolean bestConflicts = false;
            Vehicle best = null;
            TripVehicleConfigResponse bestConfig = null;
            for (Vehicle vehicle : vehicleRepository.findByCompanyId(trip.getCompany().getId(), Pageable.unpaged())
                    .getContent()) {
                if (vehicle.getVehicleType() == null || vehicle.getRegion() != trip.getRegion()
                        || Objects.equals(vehicle.getId(), trip.getVehicle().getId())) {
                    continue;
                }
                TripVehicleConfigResponse config = TripVehicleConfigResponse.of(vehicle);
                // "Nhỏ hơn" là nhỏ hơn hẳn về sức chứa (thể tích, rồi tải trọng): xe cùng cỡ cho cùng kết quả, không thử.
                if (VehicleSuggestionService.CAPACITY.compare(config, current) >= 0) {
                    continue;
                }
                // Xe rảnh lịch luôn thắng xe trùng lịch; cùng tình trạng lịch thì lấy xe lớn hơn (liền trước xe của chuyến).
                boolean conflicts = schedules.forVehicle(vehicle.getId()).conflicting();
                if (bestConfig != null && (conflicts == bestConflicts
                        ? VehicleSuggestionService.SMALLER_FIRST.compare(config, bestConfig) <= 0 : conflicts)) {
                    continue;
                }
                if (!VehicleCargoFit.issues(vehicle.getVehicleType(), cargo, false).isEmpty()
                        || !vehicleEligibility.eligible(vehicle, warehouseId, trip.getId())) {
                    continue;
                }
                best = vehicle;
                bestConfig = config;
                bestConflicts = conflicts;
            }
            return best == null ? null : best.getId();
        } catch (RuntimeException ex) {
            log.warn("smaller_vehicle job_uuid={} stage=skipped exception_type={}", job == null ? null : job.getJobUuid(),
                    ex.getClass().getSimpleName());
            return null;
        }
    }
}
