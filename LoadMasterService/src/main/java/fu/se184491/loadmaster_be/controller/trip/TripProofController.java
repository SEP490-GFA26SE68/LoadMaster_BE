package fu.se184491.loadmaster_be.controller.trip;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.response.driver.DeliveryProofResponse;
import fu.se184491.loadmaster_be.service.driver.proof.DeliveryProofService;
import fu.se184491.loadmaster_be.service.driver.proof.DeliveryProofStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

/** Bằng chứng giao hàng của một chuyến: điều phối viên, quản lý công ty xem chuyến của công ty; tài xế xem chuyến của mình. */
@RestController
@RequestMapping("/api/trips/{tripId}/proofs")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('DISPATCHER', 'MANAGER', 'DRIVER')")
@Tag(name = "Delivery proofs", description = "Photos and signatures drivers took at each stop")
public class TripProofController {

    private final DeliveryProofService deliveryProofService;

    @GetMapping
    @Operation(summary = "Delivery proofs of a trip, without file content")
    public ResponseEntity<ApiResponse<List<DeliveryProofResponse>>> list(@PathVariable("tripId") String tripId) {
        return ResponseEntity.ok(ApiResponse.success("Lấy bằng chứng giao hàng thành công", deliveryProofService.ofTrip(tripId)));
    }

    @GetMapping("/files/{fileId}")
    @Operation(summary = "One photo or signature")
    public ResponseEntity<byte[]> file(@PathVariable("tripId") String tripId, @PathVariable("fileId") Long fileId) {
        DeliveryProofStore.FileContent file = deliveryProofService.file(tripId, fileId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("X-Content-Type-Options", "nosniff")
                .body(file.content());
    }
}
