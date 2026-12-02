package fu.se184491.loadmaster_be.controller.driver;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.response.driver.DeliveryProofResponse;
import fu.se184491.loadmaster_be.service.driver.proof.DeliveryProofService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** Tài xế gửi ảnh và chữ ký người nhận của điểm giao đang đứng. */
@RestController
@RequestMapping("/api/driver")
@RequiredArgsConstructor
@PreAuthorize("hasRole('DRIVER')")
@Tag(name = "Driver", description = "Driver delivery proof")
public class DriverProofController {

    private final DeliveryProofService deliveryProofService;

    @PostMapping(value = "/stops/{stopId}/proof", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Save the delivery proof of a stop",
            description = "Up to 3 photos and one signature (JPEG or PNG); sending again replaces the whole proof")
    public ResponseEntity<ApiResponse<DeliveryProofResponse>> save(
            @PathVariable("stopId") Long stopId,
            @RequestParam(value = "recipientName", required = false) String recipientName,
            @RequestPart(value = "photos", required = false) List<MultipartFile> photos,
            @RequestPart(value = "signature", required = false) MultipartFile signature) {
        return ResponseEntity.ok(ApiResponse.success("Đã lưu bằng chứng giao hàng",
                deliveryProofService.save(stopId, recipientName, photos, signature)));
    }
}
