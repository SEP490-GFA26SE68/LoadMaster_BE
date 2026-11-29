package fu.se184491.loadmaster_be.service.assistant;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantCaller;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantPage;
import fu.se184491.loadmaster_be.service.assistant.model.ViewerContext;
import fu.se184491.loadmaster_be.service.assistant.output.LinkCatalog;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * "Chuyến này" là chuyến nào: số hay mã trên địa chỉ {@code /chuyen/…}, không có thì mã chuyến khung 3D gửi kèm. Chỉ tra
 * trong công ty của người hỏi và chỉ cho vai trò xem được chuyến; chuyến của công ty khác hay không tồn tại thì như không
 * có, để chữ trình duyệt gửi không đọc được chuyến của người khác.
 */
@Component
@RequiredArgsConstructor
public class CurrentTripResolver {

    private final TripLookupHelper tripLookup;

    /** Mã chuyến (TRIP-…) của chuyến đang mở, hoặc rỗng khi không có, không tra được hay người hỏi không được xem. */
    public Optional<String> tripCode(AssistantCaller caller, AssistantPage page, ViewerContext viewer) {
        if (caller == null || caller.companyId() == null || !mayViewTrips(caller.role())) {
            return Optional.empty();
        }
        // tripRef đã qua mẫu của AssistantPage; mã khung 3D là chữ trình duyệt gửi, phải đúng dạng TRIP-… mới được tra
        String ref = page.tripRef() != null ? page.tripRef()
                : viewer != null && LinkCatalog.isTripCode(viewer.tripCode()) ? viewer.tripCode() : null;
        if (ref == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(tripLookup.requireTrip(ref, caller.companyId()).getTripCode());
        } catch (AppException e) {
            return Optional.empty();
        }
    }

    private static boolean mayViewTrips(UserRole role) {
        return role == UserRole.DISPATCHER || role == UserRole.MANAGER;
    }
}
