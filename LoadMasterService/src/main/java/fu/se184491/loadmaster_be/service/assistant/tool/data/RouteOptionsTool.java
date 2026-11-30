package fu.se184491.loadmaster_be.service.assistant.tool.data;

import com.fasterxml.jackson.annotation.JsonInclude;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.dto.response.route.RoutePlanSummaryResponse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.route.RoutePlanService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Ba phương án tuyến A · B · C của lần tối ưu tuyến mới nhất của một chuyến, đọc qua đúng hàm của
 * {@code GET /api/trips/{id}/route-plans} ({@link RoutePlanService#getRoutePlans}, lọc theo công ty của người hỏi: chuyến công
 * ty khác là {@code TRIP_NOT_FOUND}). "Lần chạy mới nhất" là lần chạy của bản tuyến ứng viên (có nhãn A·B·C) mới lưu sau cùng:
 * bản chỉnh tay hay bản nhân từ gợi ý đường không thuộc lần chạy nào nên không được tính. Quãng đường đổi từ mét ra km (một
 * chữ số lẻ), thời gian từ giây ra phút; thời gian là thời gian chạy xe, chưa gồm thời gian dừng giao. Không trả mã số nội bộ
 * (mã lần chạy, mã bản tuyến, mã chuyến). Chỉ đọc: tối ưu hay duyệt tuyến là việc người dùng tự bấm.
 */
@Component
@RequiredArgsConstructor
public class RouteOptionsTool implements AssistantTool {

    /** Trạng thái khi chuyến chưa có lần tối ưu tuyến nào. */
    static final String NONE = "NONE";
    /**
     * Số bản tuyến gần nhất của chuyến đọc để tìm lần chạy mới nhất: một lần chạy ra ba bản, cộng vài bản chỉnh tay; dư để
     * bản duyệt của lần chạy trước cũng còn trong tầm.
     */
    static final int PLAN_WINDOW = 50;

    private final CurrentUserService currentUser;
    private final TripLookupHelper lookup;
    private final RoutePlanService routePlans;

    /** Một phương án: {@code lateStops} vắng khi hệ thống không có số điểm trễ hạn của bản đó (không phải 0). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Option(String option, String objective, Double distanceKm, Integer durationMinutes,
                         Integer lateStops, boolean approved) {
    }

    /**
     * Kết quả: {@code status} là {@value RouteOptionsTool#NONE} khi chưa có lần chạy nào (các trường khác vắng). {@code earlierRunApproved}
     * chỉ có khi một bản của lần chạy trước đã duyệt mà lần chạy mới nhất chưa duyệt bản nào.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RouteOptions(String status, List<Option> options, Boolean earlierRunApproved) {
    }

    @Override
    public Set<UserRole> roles() {
        return EnumSet.of(UserRole.DISPATCHER, UserRole.MANAGER);
    }

    @Tool(name = "get_route_options", description = """
            Ba phương án tuyến A, B, C của lần tối ưu tuyến mới nhất của một chuyến: mục tiêu (SHORTEST đường ngắn \
            nhất, AVOID_CONGESTION tránh kẹt xe, DEADLINE_FIRST ưu tiên hạn giao), quãng đường (km), thời gian chạy \
            xe (phút, chưa gồm thời gian dừng giao), số điểm trễ hạn (lateStops; vắng là hệ thống không có số) và đã \
            duyệt chưa (approved). Chuyến chưa tối ưu tuyến lần nào trả status NONE. earlierRunApproved là true khi \
            phương án đã duyệt thuộc một lần chạy trước và lần chạy mới nhất chưa duyệt bản nào. Bỏ trống mã chuyến \
            là chuyến người dùng đang xem. Chỉ đọc: bạn không tối ưu hay duyệt tuyến thay người dùng.""")
    public RouteOptions getRouteOptions(
            @ToolParam(required = false, description = "Mã chuyến, ví dụ TRIP-2026-0914; bỏ trống là chuyến đang xem")
            String tripCode,
            ToolContext context) {
        AssistantTurn turn = AssistantTurn.of(context);
        Long companyId = currentUser.getCurrentCompanyId();
        Trip trip = lookup.requireTrip(StringUtils.hasText(tripCode) ? tripCode.strip() : turn.currentTripCode(),
                companyId);
        List<RoutePlanSummaryResponse> plans = routePlans
                .getRoutePlans(companyId, trip.getId(), PageRequest.of(0, PLAN_WINDOW)).getContent();
        Optional<String> latestRun = plans.stream().filter(RouteOptionsTool::isCandidate)
                .max(Comparator.comparing(RoutePlanSummaryResponse::getId,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .map(RoutePlanSummaryResponse::getRunId);
        if (latestRun.isEmpty()) {
            return new RouteOptions(NONE, null, null);
        }
        List<RoutePlanSummaryResponse> latest = plans.stream()
                .filter(plan -> isCandidate(plan) && latestRun.get().equals(plan.getRunId()))
                .sorted(Comparator.comparing(RoutePlanSummaryResponse::getCandidateLabel))
                .toList();
        boolean latestApproved = latest.stream().anyMatch(RouteOptionsTool::isApproved);
        // Mỗi chuyến tối đa một bản đã duyệt: nằm ngoài lần chạy mới nhất nghĩa là của một lần chạy trước
        boolean earlierApproved = !latestApproved && plans.stream()
                .anyMatch(plan -> isApproved(plan) && !latestRun.get().equals(plan.getRunId()));
        return new RouteOptions(null, latest.stream().map(RouteOptionsTool::optionOf).toList(),
                earlierApproved ? Boolean.TRUE : null);
    }

    /** Bản tuyến ứng viên của một lần chạy: có mã lần chạy và nhãn A·B·C. */
    private static boolean isCandidate(RoutePlanSummaryResponse plan) {
        return plan.getRunId() != null && plan.getCandidateLabel() != null;
    }

    private static boolean isApproved(RoutePlanSummaryResponse plan) {
        return Boolean.TRUE.equals(plan.getApproved());
    }

    private static Option optionOf(RoutePlanSummaryResponse plan) {
        Integer meters = plan.getTotalDistanceMeters();
        Integer seconds = plan.getTotalDurationSeconds();
        return new Option(plan.getCandidateLabel(), plan.getObjective(),
                meters == null ? null : Math.round(meters / 100.0) / 10.0,
                seconds == null ? null : (int) Math.round(seconds / 60.0),
                plan.getDeadlineMissedCount(), isApproved(plan));
    }
}
