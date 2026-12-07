package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.service.cargo.PackageOrientation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.SortedSet;
import java.util.TreeSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Kiểm hướng đặt của mọi kiện trong chuyến trước khi giữ job hay trừ credit.
 *
 * <p>Đọc đúng tập kiện mà {@code validate_trip_profile_orientations} của OptimizeService đọc (kiện của các yêu cầu
 * giao thuộc chuyến) và dùng cùng luật định dạng ({@link PackageOrientation}). Có kiện sai thì ném
 * {@link ErrorCode#PACKAGE_ORIENTATION_INVALID} kèm {@code errors}: {@code tripId}, {@code packageIds} (tối đa
 * {@value #MAX_LISTED}, tăng dần), {@code packageCodes} (cùng thứ tự; kiện không mã thì là mã số) và
 * {@code invalidCount} (tổng số kiện sai, có thể lớn hơn {@value #MAX_LISTED}).</p>
 */
@Component
@RequiredArgsConstructor
public class OptimizationOrientationPreflight {

    static final int MAX_LISTED = 50;

    private final CargoPackageRepository packages;
    private final CargoPackagePackingProfileRepository profiles;

    public void check(Long tripId) {
        List<CargoPackage> tripPackages = packages.findByRequirementTripId(tripId);
        if (tripPackages.isEmpty()) {
            return;
        }
        Map<Long, CargoPackage> byId = new LinkedHashMap<>();
        for (CargoPackage cargoPackage : tripPackages) {
            byId.putIfAbsent(cargoPackage.getId(), cargoPackage);
        }
        SortedSet<Long> invalidIds = new TreeSet<>();
        for (CargoPackagePackingProfile profile : profiles.findByCargoPackageIdIn(byId.keySet())) {
            Long packageId = profile.getCargoPackage() == null ? null : profile.getCargoPackage().getId();
            if (packageId != null && byId.containsKey(packageId)
                    && !PackageOrientation.isValid(profile.getOrientation())) {
                invalidIds.add(packageId);
            }
        }
        if (invalidIds.isEmpty()) {
            return;
        }
        List<Long> listed = invalidIds.stream().limit(MAX_LISTED).toList();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("tripId", tripId);
        details.put("packageIds", listed);
        details.put("packageCodes", listed.stream().map(id -> codeOf(byId.get(id))).toList());
        details.put("invalidCount", invalidIds.size());
        throw new AppException(ErrorCode.PACKAGE_ORIENTATION_INVALID, details);
    }

    private static String codeOf(CargoPackage cargoPackage) {
        String code = cargoPackage.getPackageCode();
        return code == null || code.isBlank() ? String.valueOf(cargoPackage.getId()) : code;
    }
}
