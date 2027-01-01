package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;

import java.util.List;

/** Đọc lịch sau khi khóa tài xế trong giao dịch gán chuyến để hai chuyến khác nhau không cùng nhận một người. */
public record DriverAssignment(User driver, List<Trip> history) {
    /** Gán trực tiếp theo vùng làm việc. Phiếu xin chuyến xét riêng theo kho đích gần nhất. */
    public static User lockForDirectAssignment(UserRepository users, TripRepository trips,
                                               Long companyId, Long driverId, Region tripRegion) {
        User driver = lockAvailable(users, trips, companyId, driverId).driver();
        if (tripRegion == null || driver.getRegion() != tripRegion) {
            throw new AppException(ErrorCode.DRIVER_REGION_MISMATCH);
        }
        return driver;
    }

    public static DriverAssignment lockAvailable(UserRepository users, TripRepository trips,
                                                 Long companyId, Long driverId) {
        User driver = users.lockForAssignment(driverId, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (driver.getUserRoleType() != UserRole.DRIVER) {
            throw new AppException(ErrorCode.USER_IS_NOT_DRIVER);
        }
        if (driver.getStatus() != UserStatus.ACTIVE) {
            throw new AppException(ErrorCode.DRIVER_NOT_AVAILABLE);
        }
        List<Trip> history = trips.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(driverId, companyId);
        if (history.stream().anyMatch(t -> TripStatus.UNFINISHED.contains(t.getStatus()))) {
            throw new AppException(ErrorCode.DRIVER_TRIP_UNFINISHED);
        }
        return new DriverAssignment(driver, history);
    }
}
