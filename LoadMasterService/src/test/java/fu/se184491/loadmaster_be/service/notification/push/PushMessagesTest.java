package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.service.notification.NotificationRules;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PushMessagesTest {

    private static NotificationRules.Event event(String action, Map<String, Object> newValues) {
        return new NotificationRules.Event(action, 9L, null, newValues, null);
    }

    @Test
    void everyNotificationOfAnAppRoleHasATitleInBothLanguages() {
        for (UserRole role : PushMessages.APP_ROLES) {
            for (String action : NotificationRules.actionsFor(role)) {
                for (String locale : new String[]{"vi", "en"}) {
                    String title = PushMessages.title(event(action, Map.of("decision", "DROP")),
                            new NotificationRules.Viewer(1L, role), locale);
                    assertThat(title).as(role + " " + action + " " + locale).isNotBlank().hasSizeLessThanOrEqualTo(60);
                }
            }
        }
    }

    @Test
    void theDriverHearsWhatItMeansForTheirTrip() {
        NotificationRules.Viewer driver = new NotificationRules.Viewer(5L, UserRole.DRIVER);

        assertThat(PushMessages.title(event("TRIP_UPDATED", Map.of("driverId", 5)), driver, "vi")).isEqualTo("Bạn được giao một chuyến");
        assertThat(PushMessages.title(event("TRIP_UPDATED", Map.of("driverId", 6)), driver, "vi")).isEqualTo("Chuyến đã đổi tài xế");
        assertThat(PushMessages.title(event("LOADING_DAMAGE_REPORTED", Map.of("outcome", "REPLANNED")), driver, "vi"))
                .isEqualTo("Chuyến tạm dừng, chờ lập lại phương án");
        assertThat(PushMessages.title(event("LOADING_DAMAGE_REPORTED", Map.of()),
                new NotificationRules.Viewer(2L, UserRole.DISPATCHER), "vi")).isEqualTo("Kho báo kiện hỏng");
    }

    @Test
    void theBodyOnlyNamesTheTrip() {
        assertThat(PushMessages.body("TRIP-0007", "vi")).isEqualTo("Chuyến TRIP-0007");
        assertThat(PushMessages.body("TRIP-0007", "en")).isEqualTo("Trip TRIP-0007");
        assertThat(PushMessages.body(null, "vi")).isEqualTo("Mở LoadMaster để xem");
        assertThat(PushMessages.body(null, "en")).isEqualTo("Open LoadMaster to see it");
    }
}
