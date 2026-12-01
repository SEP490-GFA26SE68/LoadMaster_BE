package fu.se184491.loadmaster_be.controller.driver;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.response.driver.DriverCapabilitiesResponse;
import fu.se184491.loadmaster_be.service.driver.proof.DeliveryProofService;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Việc máy chủ này đã bật cho app tài xế: app hỏi một lần rồi ẩn phần chưa có. */
@RestController
@RequestMapping("/api/driver/capabilities")
@RequiredArgsConstructor
@PreAuthorize("hasRole('DRIVER')")
@Tag(name = "Driver", description = "Features this server offers to the driver app")
public class DriverCapabilitiesController {

    private final DeliveryProofService deliveryProofService;
    private final DriverRequestKeyStore driverRequestKeyStore;

    @GetMapping
    @Operation(summary = "Features available to the driver app")
    public ResponseEntity<ApiResponse<DriverCapabilitiesResponse>> get() {
        return ResponseEntity.ok(ApiResponse.success("Lấy khả năng của máy chủ thành công",
                new DriverCapabilitiesResponse(deliveryProofService.available(), driverRequestKeyStore.available())));
    }
}
