package fu.se184491.loadmaster_be.controller.notification;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.request.notification.PushTokenRequest;
import fu.se184491.loadmaster_be.dto.request.notification.RevokePushTokenRequest;
import fu.se184491.loadmaster_be.dto.response.notification.PushStatusResponse;
import fu.se184491.loadmaster_be.service.notification.push.PushTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "Notification", description = "Thông báo đẩy của app di động")
public class PushController {

    private final PushTokenService pushTokens;

    @GetMapping("/api/notifications/push")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Máy chủ có gửi thông báo đẩy không")
    public ApiResponse<PushStatusResponse> status() {
        return ApiResponse.success("Lấy trạng thái thông báo đẩy thành công", new PushStatusResponse(pushTokens.enabled()));
    }

    /** Đăng ký máy của người đang đăng nhập; đăng ký lại chỉ đổi ngôn ngữ, và máy thuộc về người đăng nhập sau cùng. */
    @PostMapping("/api/notifications/push-tokens")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Đăng ký máy nhận thông báo đẩy")
    public ApiResponse<Void> register(@Valid @RequestBody PushTokenRequest request) {
        pushTokens.register(request.token(), request.platform(), request.locale());
        return ApiResponse.success("Đã đăng ký nhận thông báo đẩy", null);
    }

    @PostMapping("/api/notifications/push-tokens/revoke")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Bỏ máy nhận thông báo đẩy")
    public ApiResponse<Void> revoke(@Valid @RequestBody RevokePushTokenRequest request) {
        pushTokens.revoke(request.token());
        return ApiResponse.success("Đã bỏ nhận thông báo đẩy", null);
    }
}
