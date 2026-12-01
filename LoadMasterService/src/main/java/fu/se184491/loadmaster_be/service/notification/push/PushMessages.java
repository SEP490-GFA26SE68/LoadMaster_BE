package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.service.notification.NotificationRules.Event;
import fu.se184491.loadmaster_be.service.notification.NotificationRules.Viewer;

import java.util.List;
import java.util.Map;

import static java.util.Map.entry;

/**
 * Chữ của thông báo đẩy. Chỉ nói loại việc và mã chuyến — không tên khách, địa chỉ hay ghi chú, vì chữ này hiện trên màn khoá và
 * đi qua dịch vụ của Expo, Google, Apple. Chi tiết đọc trong app.
 */
final class PushMessages {

    /** Vai trò đăng nhập được ở app di động. */
    static final List<UserRole> APP_ROLES = List.of(
            UserRole.DRIVER, UserRole.WAREHOUSE_WORKER, UserRole.MANAGER, UserRole.DISPATCHER);

    private record Text(String vi, String en) {

        String in(String locale) {
            return "en".equals(locale) ? en : vi;
        }
    }

    private static final Text PAUSED = new Text("Chuyến tạm dừng, chờ lập lại phương án", "Trip paused, waiting for a new plan");
    private static final Text ASSIGNED = new Text("Bạn được giao một chuyến", "You have been assigned a trip");
    private static final Text UNASSIGNED = new Text("Chuyến đã đổi tài xế", "Your trip has a new driver");
    private static final Text DROPPED = new Text("Kiện bị bỏ khỏi chuyến", "Package removed from a trip");
    private static final Text FALLBACK = new Text("LoadMaster có thông báo mới", "New LoadMaster notification");

    private static final Map<String, Text> TITLES = Map.ofEntries(
            entry("TRIP_COMPLETED", new Text("Chuyến đã giao xong", "Trip delivered")),
            entry("DELIVERY_ISSUE_REPORTED", new Text("Sự cố khi giao hàng", "Delivery issue")),
            entry("TRIP_CANCELLED", new Text("Chuyến bị huỷ", "Trip cancelled")),
            entry("TRIP_EXCEPTION_REPORTED", new Text("Sự cố trên đường", "Incident on the road")),
            entry("TRIP_EXCEPTION_ESCALATED", new Text("Sự cố chuyển lên quản lý", "Incident escalated")),
            entry("DEADLINE_RENEGOTIATED", new Text("Quản lý đã nhập hạn giao mới", "New delivery deadline set")),
            entry("SUPPORT_TICKET_UPDATED", new Text("Yêu cầu hỗ trợ có cập nhật", "Support ticket updated")),
            entry("PLAN_APPROVED", new Text("Phương án đã được duyệt", "Plan approved")),
            entry("LOADING_COMPLETED", new Text("Kho đã xếp xong", "Loading finished")),
            entry("DELIVERY_ETA_RISK", new Text("Nguy cơ trễ hạn giao", "Delivery may be late")),
            entry("MANUAL_CONFIRM_REQUESTED", new Text("Xác nhận tay chờ duyệt", "Manual confirmation to review")),
            entry("MANUAL_CONFIRM_REJECTED", new Text("Xác nhận tay bị từ chối", "Manual confirmation rejected")),
            entry("STAGING_SHORTAGE_REPORTED", new Text("Kho báo thiếu kiện", "Warehouse reported a missing package")),
            entry("STAGING_SHORTAGE_RESOLVED", new Text("Điều phối đã quyết về kiện báo thiếu", "Decision on a missing package")),
            entry("LOADING_DAMAGE_REPORTED", new Text("Kho báo kiện hỏng", "Warehouse reported a damaged package")),
            entry("PACKAGE_FOUND", new Text("Kho tìm thấy kiện báo thiếu", "Missing package found")),
            entry("TRIP_STATUS_TRANSITION", new Text("Kho bắt đầu xếp hàng cho chuyến của bạn", "Loading started for your trip")),
            entry("TRIP_STOPS_REORDERED", new Text("Thứ tự điểm giao đã đổi", "Stop order changed")));

    private PushMessages() {
    }

    static String title(Event event, Viewer viewer, String locale) {
        return textOf(event, viewer).in(locale);
    }

    static String body(String tripCode, String locale) {
        boolean english = "en".equals(locale);
        if (tripCode == null) {
            return english ? "Open LoadMaster to see it" : "Mở LoadMaster để xem";
        }
        return (english ? "Trip " : "Chuyến ") + tripCode;
    }

    private static Text textOf(Event event, Viewer viewer) {
        boolean driver = viewer.role() == UserRole.DRIVER;
        return switch (event.action()) {
            case "TRIP_UPDATED" -> isNewDriver(event, viewer) ? ASSIGNED : UNASSIGNED;
            case "LOADING_DAMAGE_REPORTED" -> driver ? PAUSED : TITLES.get(event.action());
            case "STAGING_SHORTAGE_RESOLVED" -> driver ? PAUSED
                    : viewer.role() == UserRole.MANAGER ? DROPPED : TITLES.get(event.action());
            default -> TITLES.getOrDefault(event.action(), FALLBACK);
        };
    }

    private static boolean isNewDriver(Event event, Viewer viewer) {
        Object driver = event.newValues() == null ? null : event.newValues().get("driverId");
        return driver != null && driver.toString().trim().equals(String.valueOf(viewer.id()));
    }
}
