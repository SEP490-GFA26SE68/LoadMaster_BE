package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Đăng ký, bỏ đăng ký máy nhận thông báo đẩy của người đang đăng nhập. */
@Service
@RequiredArgsConstructor
public class PushTokenService {

    private final CurrentUserService currentUserService;
    private final PushTokenStore store;
    private final PushSettings settings;

    public boolean enabled() {
        return settings.enabled() && store.available();
    }

    public void register(String token, String platform, String locale) {
        if (!enabled()) {
            throw new AppException(ErrorCode.PUSH_UNAVAILABLE);
        }
        store.save(currentUserService.getCurrentUser().getId(), token, platform, locale);
    }

    /** Tắt thông báo hay đăng xuất luôn làm được, kể cả khi máy chủ đã tắt thông báo đẩy. */
    public void revoke(String token) {
        if (store.available()) {
            store.remove(currentUserService.getCurrentUser().getId(), token);
        }
    }
}
