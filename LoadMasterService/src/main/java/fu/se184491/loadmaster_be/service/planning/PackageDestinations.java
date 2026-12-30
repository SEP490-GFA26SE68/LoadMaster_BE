package fu.se184491.loadmaster_be.service.planning;

import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination;
import fu.se184491.loadmaster_be.service.cargo.Impl.PackageServiceImpl;

import java.util.Objects;

/**
 * Điểm đến ({@code requirementDestination}) của kiện luôn thuộc yêu cầu giao đang giữ kiện. Điểm giao của kiện trên chuyến tìm bằng cách
 * so hai điểm đến đó: kiện còn mang điểm đến của yêu cầu cũ thì không ghép được với điểm nào.
 */
public final class PackageDestinations {

    private PackageDestinations() {
    }

    /** Kiện vừa vào yêu cầu: ghép lại điểm đến theo địa chỉ ghi trên kiện. */
    public static void join(DeliveryRequirement requirement, CargoPackage pkg) {
        pkg.setRequirementDestination(PackageServiceImpl.matchDestination(requirement, pkg.getDestination()));
    }

    /** Kiện vừa rời yêu cầu: không còn điểm đến nào. */
    public static void leave(CargoPackage pkg) {
        pkg.setRequirementDestination(null);
    }

    /**
     * Ghép lại những kiện đang mang điểm đến của một yêu cầu khác (dữ liệu có từ trước). Kiện mang điểm đến của chính yêu cầu này, hay
     * chưa có điểm đến, thì để nguyên.
     */
    public static void repair(DeliveryRequirement requirement) {
        for (CargoPackage pkg : requirement.getPackages()) {
            DeliveryRequirementDestination current = pkg.getRequirementDestination();
            if (current != null && !belongsTo(requirement, current)) {
                join(requirement, pkg);
            }
        }
    }

    private static boolean belongsTo(DeliveryRequirement requirement, DeliveryRequirementDestination destination) {
        return requirement.getDestinations() != null && requirement.getDestinations().stream()
                .anyMatch(own -> own == destination || (own.getId() != null && Objects.equals(own.getId(), destination.getId())));
    }
}
