package fu.se184491.loadmaster_be.dto.request.notification;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** Máy nhận thông báo đẩy: mã Expo của máy, hệ điều hành và ngôn ngữ của app. */
public record PushTokenRequest(
        @NotNull @Pattern(regexp = PushTokenRequest.EXPO_TOKEN) String token,
        @NotNull @Pattern(regexp = "ANDROID|IOS") String platform,
        @NotNull @Pattern(regexp = "vi|en") String locale) {

    public static final String EXPO_TOKEN = "^(ExponentPushToken|ExpoPushToken)\\[[A-Za-z0-9_-]{10,100}\\]$";
}
