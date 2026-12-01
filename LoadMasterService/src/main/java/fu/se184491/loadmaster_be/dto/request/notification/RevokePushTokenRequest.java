package fu.se184491.loadmaster_be.dto.request.notification;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record RevokePushTokenRequest(@NotNull @Pattern(regexp = PushTokenRequest.EXPO_TOKEN) String token) {
}
