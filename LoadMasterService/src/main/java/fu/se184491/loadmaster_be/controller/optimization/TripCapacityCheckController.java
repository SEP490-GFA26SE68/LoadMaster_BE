package fu.se184491.loadmaster_be.controller.optimization;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.TripCapacityCheckResponse;
import fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheckService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Hàng của chuyến so với xe trên tổng số, chỉ đọc, trước khi chạy tối ưu. */
@RestController
@RequestMapping("/api/trips")
@RequiredArgsConstructor
public class TripCapacityCheckController {

    private final TripCapacityCheckService capacityCheck;

    @GetMapping("/{tripId}/capacity-check")
    @PreAuthorize("hasAnyRole('DISPATCHER', 'MANAGER')")
    public ResponseEntity<ApiResponse<TripCapacityCheckResponse>> capacityCheck(@PathVariable Long tripId) {
        return ResponseEntity.ok(ApiResponse.success("Đã kiểm sức chứa của xe cho chuyến", capacityCheck.forCurrentCompany(tripId)));
    }
}
