package fu.se184491.loadmaster_be.service.notification.push;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Cấu hình thông báo đẩy. Mã truy cập Expo là tuỳ chọn (dự án Expo bật "enhanced push security" mới cần) và không bao giờ được
 * in ra.
 */
@Component
public record PushSettings(
        @Value("${app.push.enabled:false}") boolean enabled,
        @Value("${app.push.expo-access-token:}") String expoAccessToken) {

    @Override
    public String toString() {
        return "PushSettings[enabled=" + enabled + "]";
    }
}
