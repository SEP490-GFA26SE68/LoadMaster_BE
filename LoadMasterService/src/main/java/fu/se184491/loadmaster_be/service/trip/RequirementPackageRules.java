package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.exception.RequirementPackagesIncompleteException;

import java.util.List;
import java.util.function.LongSupplier;

/**
 * Luật "yêu cầu giao đã tiếp nhận đủ kiện" khi đưa vào chuyến, thuần trên dữ liệu đã đọc: dùng chung cho
 * {@code TripServiceImpl.assignRequirementToTrip} (kiện đã khoá) và gợi ý xe trước khi có chuyến (Review 3 giai đoạn 5,
 * đọc không khoá) — cùng mã lỗi, cùng thứ tự kiểm.
 */
public final class RequirementPackageRules {

    private RequirementPackageRules() {
    }

    /** Số kiện dự kiến phải ≥ 1 (kiểm trước khi đọc kiện). */
    public static int requireExpected(Integer expected) {
        if (expected == null || expected < 1) {
            throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_COUNT_INVALID);
        }
        return expected;
    }

    /**
     * Kiện của yêu cầu: cùng công ty, không cờ, chưa thuộc chuyến khác (kể cả qua yêu cầu khác — {@code otherAssignedLinks}
     * chỉ được hỏi khi có kiện), mọi kiện liên kết đều PENDING và đủ số dự kiến.
     */
    public static void requireComplete(Long companyId, int expected, List<Long> packageIds, List<CargoPackage> packages,
                                       LongSupplier otherAssignedLinks) {
        for (CargoPackage cargo : packages) {
            if (cargo.getCompany() == null || !companyId.equals(cargo.getCompany().getId())) {
                throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_COMPANY_MISMATCH);
            }
            if (cargo.getFlag() != null) throw new AppException(ErrorCode.PACKAGE_FLAGGED);
            if (cargo.getOrder() != null && cargo.getOrder().getDeliveryStop() != null
                    && cargo.getOrder().getDeliveryStop().getTrip() != null
                    && cargo.getOrder().getDeliveryStop().getTrip().getStatus() != TripStatus.CANCELLED) {
                throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_ALREADY_ASSIGNED);
            }
        }
        if (!packageIds.isEmpty() && otherAssignedLinks.getAsLong() > 0) {
            throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_ALREADY_ASSIGNED);
        }
        // PENDING is the persisted initial state used by import/manual intake; there is no RECEIVED enum.
        long received = packages.stream().filter(p -> p.getStatus() == PackageStatus.PENDING).count();
        // Invalid linked state is a different failure from genuinely missing received packages.
        if (packages.size() != packageIds.size() || received != packages.size()) {
            throw new AppException(ErrorCode.REQUIREMENT_PACKAGES_INELIGIBLE);
        }
        if (received < expected) {
            throw new RequirementPackagesIncompleteException(expected, (int) received);
        }
    }
}
