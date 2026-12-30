package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Chuyến đang chờ xếp (Nháp, Đã lập kế hoạch) giữ kiện sắp sửa hay xoá. Kiện đổi thì phương án của chuyến không còn đúng và lần chạy chưa
 * xong đang tính trên số cũ. Nơi sửa kiện khoá chuyến trước, khoá kiện sau — cùng thứ tự với nơi đưa hàng vào chuyến và nơi nhận lần
 * chạy — rồi mới nạp và ghi kiện, ghi xong mới gọi {@link #changed}. Mọi hàm phải gọi trong giao dịch đang có.
 */
@Component
@RequiredArgsConstructor
public class PackedCargoTrips {

    private static final List<TripStatus> PLANNING = List.of(TripStatus.DRAFT, TripStatus.PLANNED);
    /** Kiện đã xong việc: không vào chuyến chờ xếp nào nữa nên không cần khoá. */
    private static final List<PackageStatus> FINISHED =
            List.of(PackageStatus.DELIVERED, PackageStatus.RETURNED, PackageStatus.CANCELLED);

    private final TripRepository tripRepository;
    private final CargoPackageRepository packageRepository;
    private final LoadPlanRepository loadPlanRepository;
    private final SupersededLoadJobs supersededLoadJobs;

    /**
     * Khoá một kiện và các chuyến liên quan. Gọi trước khi nạp kiện; kiện không có hay của công ty khác thì không khoá gì.
     *
     * @param orderId đơn hàng kiện sắp vào, có thể null
     * @return mã các chuyến đang chờ xếp giữ kiện, cộng chuyến của đơn hàng kiện sắp vào
     * @throws AppException {@code REQUEST_IN_PROGRESS} khi kiện vừa sang chuyến chưa khoá
     */
    public Set<Long> lock(Long companyId, Long packageId, Long orderId) {
        List<Long> packageIds = packageRepository.findIdsByCompany(companyId, packageId);
        List<Long> ordered = orderId == null || packageIds.isEmpty()
                ? List.of() : tripRepository.findIdsByOrder(companyId, orderId, PLANNING);
        Set<Long> tripIds = new TreeSet<>(ordered);
        lockAll(companyId, packageIds, ordered).values().forEach(tripIds::addAll);
        return tripIds;
    }

    /** Như {@link #lock} cho mọi kiện cùng mã nguồn; trả các chuyến đang chờ xếp theo mã kiện (kiện ngoài chuyến không có mục). */
    public Map<Long, Set<Long>> lockSourceGroup(Long companyId, String sourcePackageCode) {
        return lockAll(companyId, packageRepository.findIdsBySourceCode(companyId, sourcePackageCode), List.of());
    }

    /**
     * Trước khi xoá kiện: lần chạy đang ghi kết quả giữ dòng job rồi mới tham chiếu tới kiện, nên xoá kiện trước khi khoá job là khoá
     * chéo với nó.
     */
    public void lockRuns(Collection<Long> tripIds) {
        tripIds.forEach(supersededLoadJobs::lockFenced);
    }

    /** Sau khi ghi: kiện của các chuyến đã khoá vừa đổi, nên lần chạy chưa xong dừng và phương án đã có thành lỗi thời. */
    public void changed(Collection<Long> tripIds) {
        if (!tripIds.isEmpty()) {
            // Chuyến đã rời khâu chờ xếp trong lúc chờ khoá thì phương án đang được dùng, không đụng tới.
            stopRunsOf(tripRepository.findAllById(tripIds).stream()
                    .filter(trip -> PLANNING.contains(trip.getStatus())).toList());
        }
    }

    /**
     * Thông số xếp của loại kiện vừa đổi: như {@link #changed} cho mọi chuyến đang chờ xếp có kiện thuộc loại đó.
     *
     * @throws AppException {@code REQUEST_IN_PROGRESS} khi một kiện của loại vừa vào chuyến chưa khoá
     */
    public void packageTypeChanged(Long companyId, Long packageTypeId) {
        List<Trip> locked = tripRepository.findByPackageTypeIdForUpdate(companyId, packageTypeId, PLANNING);
        packageRepository.findByPackageTypeIdForUpdate(companyId, packageTypeId, FINISHED);
        Set<Long> ids = locked.stream().map(Trip::getId).collect(Collectors.toSet());
        if (!ids.containsAll(tripRepository.findIdsByPackageType(companyId, packageTypeId, PLANNING))) {
            throw new AppException(ErrorCode.REQUEST_IN_PROGRESS);
        }
        stopRunsOf(locked);
    }

    private Map<Long, Set<Long>> lockAll(Long companyId, List<Long> packageIds, List<Long> alsoTripIds) {
        if (packageIds.isEmpty()) {
            return Map.of();
        }
        Set<Long> tripIds = new TreeSet<>(alsoTripIds);
        tripsByPackage(companyId, packageIds).values().forEach(tripIds::addAll);
        if (!tripIds.isEmpty()) {
            tripRepository.findAllByIdForUpdate(tripIds);
        }
        packageRepository.findAllByIdForUpdate(packageIds);
        // Đọc lại khi đã giữ khoá: trong lúc chờ, kiện có thể đã sang chuyến khác, hoặc chuyến đã rời kho.
        Map<Long, Set<Long>> current = tripsByPackage(companyId, packageIds);
        if (!current.values().stream().allMatch(tripIds::containsAll)) {
            throw new AppException(ErrorCode.REQUEST_IN_PROGRESS);
        }
        return current;
    }

    /** Kiện vào chuyến theo hai đường: yêu cầu giao của chuyến, và đơn hàng của điểm giao. */
    private Map<Long, Set<Long>> tripsByPackage(Long companyId, List<Long> packageIds) {
        Map<Long, Set<Long>> trips = new HashMap<>();
        for (CargoPackageRepository.PackageTripRow row
                : packageRepository.findTripsByRequirement(companyId, packageIds, PLANNING)) {
            trips.computeIfAbsent(row.getPackageId(), id -> new TreeSet<>()).add(row.getTripId());
        }
        for (CargoPackageRepository.PackageTripRow row
                : packageRepository.findTripsByOrder(companyId, packageIds, PLANNING)) {
            trips.computeIfAbsent(row.getPackageId(), id -> new TreeSet<>()).add(row.getTripId());
        }
        return trips;
    }

    private void stopRunsOf(List<Trip> trips) {
        List<Trip> ordered = trips.stream().sorted(Comparator.comparing(Trip::getId)).toList();
        supersededLoadJobs.end(ordered, SupersededLoadJobs.TRIP_INPUT_CHANGED);
        ordered.forEach(trip -> loadPlanRepository.markStaleByTripId(trip.getId()));
    }
}
