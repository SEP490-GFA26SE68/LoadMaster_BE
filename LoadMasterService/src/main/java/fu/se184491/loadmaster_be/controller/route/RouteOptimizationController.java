package fu.se184491.loadmaster_be.controller.route;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.request.trip.ConfirmStopOrderRequest;
import fu.se184491.loadmaster_be.dto.response.trip.ConfirmStopOrderResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationJobStatusResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationJobSubmitResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationResult;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.route.RouteOptimizationJobService;
import fu.se184491.loadmaster_be.service.route.RouteOptimizationService;
import fu.se184491.loadmaster_be.service.route.StopOrderConfirmationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RouteOptimizationController {

    private final RouteOptimizationService routeOptimizationService;
    private final RouteOptimizationJobService routeOptimizationJobService;
    private final StopOrderConfirmationService stopOrderConfirmationService;
    private final CurrentUserService currentUserService;

    /**
     * Nhận yêu cầu tối ưu tuyến: 202 jobUuid. Worker gọi Goong và ghi A · B · C khi xong.
     * Bấm lại khi job đang chờ trả cùng jobUuid ({@code ALREADY_ACCEPTED}).
     */
    @PostMapping("/trips/{tripId}/optimize-route")
    @PreAuthorize("hasRole('DISPATCHER')")
    public ResponseEntity<ApiResponse<RouteOptimizationJobSubmitResponse>> optimizeRoute(
            @PathVariable Long tripId
    ) {
        User currentUser = requireUser();
        RouteOptimizationJobSubmitResponse result = routeOptimizationJobService.submit(
                currentUser.getCompany().getId(),
                tripId,
                currentUser.getId()
        );
        String message = "ALREADY_ACCEPTED".equals(result.getMessageCode())
                ? "Yêu cầu tối ưu tuyến đang được xử lý"
                : "Đã nhận yêu cầu tối ưu tuyến";
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success(message, result));
    }

    @GetMapping("/trips/route-optimization-jobs/{jobUuid}")
    @PreAuthorize("hasAnyRole('DISPATCHER', 'MANAGER')")
    public ApiResponse<RouteOptimizationJobStatusResponse> getRouteOptimizationJob(
            @PathVariable String jobUuid
    ) {
        User currentUser = requireUser();
        return ApiResponse.success(
                "Trạng thái tối ưu tuyến",
                routeOptimizationJobService.getJob(currentUser.getCompany().getId(), jobUuid));
    }

    /** Duyệt một phương án A · B · C: áp thứ tự điểm (LIFO packing theo thứ tự đó), chuyến Nháp thành Đã lập kế hoạch. */
    @PostMapping("/route-plans/{planId}/approve")
    @PreAuthorize("hasRole('DISPATCHER')")
    public ApiResponse<RouteOptimizationResult> approveRoutePlan(
            @PathVariable Long planId
    ) {
        User currentUser = requireUser();
        RouteOptimizationResult result = routeOptimizationService.approveRoutePlan(
                currentUser.getCompany().getId(),
                planId,
                currentUser.getId()
        );
        return ApiResponse.success("Đã duyệt phương án tuyến", result);
    }

    /**
     * Chốt thứ tự điểm giao điều phối viên đã nhập hoặc tự sắp lại, không cần tối ưu tuyến: chuyến Nháp thành Đã lập kế hoạch.
     * Thiếu toạ độ hay bản đồ lỗi vẫn là 200, chỉ không có tuyến ({@code routeAvailable = false} kèm {@code warnings}).
     */
    @PostMapping("/trips/{id}/confirm-stop-order")
    @PreAuthorize("hasRole('DISPATCHER')")
    public ApiResponse<ConfirmStopOrderResponse> confirmStopOrder(
            @PathVariable Long id,
            @RequestBody(required = false) ConfirmStopOrderRequest request
    ) {
        ConfirmStopOrderResponse result = stopOrderConfirmationService.confirm(
                requireUser(), id, request == null ? null : request.stopIds());
        return ApiResponse.success("Đã chốt thứ tự điểm giao", result);
    }

    private User requireUser() {
        User currentUser = currentUserService.getCurrentUser();
        if (currentUser.getCompany() == null) {
            throw new AppException(ErrorCode.USER_COMPANY_NOT_FOUND);
        }
        return currentUser;
    }
}
