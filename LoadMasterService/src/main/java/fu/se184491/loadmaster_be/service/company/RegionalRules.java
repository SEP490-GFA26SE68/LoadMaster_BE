package fu.se184491.loadmaster_be.service.company;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

import java.util.Comparator;
import java.util.List;

public final class RegionalRules {
    private RegionalRules() {}

    public static Region workRegion(User actor) {
        if (actor.getRegion() == null) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Tài khoản chưa có vùng làm việc");
        }
        return actor.getRegion();
    }

    /** Chỉ Manager có phạm vi đọc toàn công ty. */
    public static Region viewRegion(User actor) {
        return actor.getUserRoleType() == UserRole.MANAGER ? null : workRegion(actor);
    }

    /** Vùng nhận chuyến kế tiếp lấy từ kho đích đã khai báo, không phụ thuộc GPS giám sát. */
    public static Region claimRegion(List<Trip> companyTrips, User driver) {
        var assigned = companyTrips.stream().filter(t -> t.getDriver() != null
                && driver.getId().equals(t.getDriver().getId())).toList();
        if (assigned.stream().anyMatch(t -> t.getStatus() != TripStatus.DELIVERED
                && t.getStatus() != TripStatus.CANCELLED)) return null;
        return assigned.stream().filter(t -> t.getStatus() == TripStatus.DELIVERED && t.getCompletedAt() != null)
                .max(Comparator.comparing(Trip::getCompletedAt))
                .map(Trip::getDestinationWarehouse).filter(CompanyWarehouse::isActive)
                .map(CompanyWarehouse::getRegion).orElse(null);
    }
}
