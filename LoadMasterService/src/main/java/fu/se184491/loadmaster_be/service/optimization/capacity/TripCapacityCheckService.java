package fu.se184491.loadmaster_be.service.optimization.capacity;

import fu.se184491.loadmaster_be.constant.optimization.PackingReview3;
import fu.se184491.loadmaster_be.dto.response.optimization.TripCapacityCheckResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Đọc chuyến, kiện và hồ sơ kiện rồi gọi {@link TripCapacityCheck}. Kiện là đúng tập bộ giải nhận (kiện của các yêu
 * cầu giao thuộc chuyến, như {@code OptimizationOrientationPreflight}); xe là xe đang gán cho chuyến.
 */
@Service
@RequiredArgsConstructor
public class TripCapacityCheckService {

    private final TripRepository trips;
    private final CargoPackageRepository packages;
    private final CargoPackagePackingProfileRepository profiles;
    private final CurrentUserService currentUser;

    /** Cờ Review 3: luật "bắt buộc xếp" bị bỏ, kiểm sức chở chỉ còn trả số, không chặn lần chạy. */
    @Value(PackingReview3.FLAG)
    private boolean packingReview3;

    /** {@code GET /api/trips/{tripId}/capacity-check}: chuyến phải thuộc công ty của phiên. */
    @Transactional(readOnly = true)
    public TripCapacityCheckResponse forCurrentCompany(Long tripId) {
        Trip trip = trips.findByIdAndCompanyId(tripId, currentUser.getCurrentCompanyId())
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
        return check(trip);
    }

    public TripCapacityCheckResponse check(Trip trip) {
        Map<Long, CargoPackage> byId = new LinkedHashMap<>();
        for (CargoPackage cargoPackage : packages.findByRequirementTripId(trip.getId())) {
            byId.putIfAbsent(cargoPackage.getId(), cargoPackage);
        }
        Map<Long, CargoPackagePackingProfile> profileOf = new HashMap<>();
        if (!byId.isEmpty()) {
            for (CargoPackagePackingProfile profile : profiles.findByCargoPackageIdIn(byId.keySet())) {
                if (profile.getCargoPackage() != null) {
                    profileOf.put(profile.getCargoPackage().getId(), profile);
                }
            }
        }
        List<TripCapacityCheck.Item> items = byId.values().stream()
                .map(cargoPackage -> TripCapacityCheck.itemOf(cargoPackage, profileOf.get(cargoPackage.getId())))
                .toList();
        return TripCapacityCheck.evaluate(trip.getId(), trip.getVehicle(), items);
    }

    /**
     * Trước khi giữ job hay trừ credit: hàng bắt buộc xếp vượt xe thì ném {@link ErrorCode#MUST_LOAD_EXCEEDS_VEHICLE},
     * {@code errors} là toàn bộ kết quả kiểm. Cảnh báo không chặn. Cờ Review 3 bật thì không chặn gì: số vẫn đọc được ở
     * {@link #check(Trip)} và {@code GET /api/trips/{tripId}/capacity-check}.
     */
    public void requireNoBlocking(Trip trip) {
        if (packingReview3) {
            return;
        }
        TripCapacityCheckResponse result = check(trip);
        if (result.hasBlockingIssue()) {
            throw new AppException(ErrorCode.MUST_LOAD_EXCEEDS_VEHICLE, result);
        }
    }
}
