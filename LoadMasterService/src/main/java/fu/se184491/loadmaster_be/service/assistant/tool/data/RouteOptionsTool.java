package fu.se184491.loadmaster_be.service.assistant.tool.data;

import com.fasterxml.jackson.annotation.JsonInclude;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Ba phương án tuyến A · B · C của lần tối ưu tuyến mới nhất của một chuyến, cùng dữ liệu với
 * {@code GET /api/trips/{id}/route-plans} (bảng {@code route_plans}, lọc theo công ty của người hỏi: chuyến công ty khác là
 * {@code TRIP_NOT_FOUND}). "Lần chạy mới nhất" là lần chạy của bản tuyến ứng viên (có nhãn A·B·C) mới lưu sau cùng (mã bản
 * ghi lớn nhất, không phải số phiên bản): bản chỉnh tay hay bản nhân từ gợi ý đường không thuộc lần chạy nào nên không được
 * tính. Chỉ ba truy vấn hẹp (mã lần chạy mới nhất, các bản của lần chạy đó, đếm bản đã duyệt ngoài lần chạy đó): không nạp
 * cả lịch sử bản tuyến của chuyến. Quãng đường đổi từ mét ra km (một chữ số lẻ), thời gian từ giây ra phút; thời gian là thời
 * gian chạy xe, chưa gồm thời gian dừng giao. Không trả mã số nội bộ (mã lần chạy, mã bản tuyến, mã chuyến). Chỉ đọc: tối ưu
 * hay duyệt tuyến là việc người dùng tự bấm.
 */
@Component
@RequiredArgsConstructor
public class RouteOptionsTool implements AssistantTool {

    /** Trạng thái khi chuyến chưa có lần tối ưu tuyến nào. */
    static final String NONE = "NONE";

    private final CurrentUserService currentUser;
    private final TripLookupHelper lookup;
    private final RoutePlanRepository routePlans;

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
        Long tripId = trip.getId();
        // Một dòng: mã lần chạy của bản ứng viên lưu sau cùng, không nạp bản tuyến nào
        List<String> latestRun = routePlans.findLatestCandidateRunIds(tripId, companyId, PageRequest.of(0, 1));
        if (latestRun.isEmpty()) {
            return new RouteOptions(NONE, null, null);
        }
        String runId = latestRun.get(0);
        // Tối đa ba bản (A · B · C) của lần chạy đó
        List<RoutePlan> latest = routePlans.findCandidatesOfRun(tripId, companyId, runId);
        if (latest.isEmpty()) {
            // Lần chạy vừa bị xoá giữa hai truy vấn: như chưa có lần chạy nào
            return new RouteOptions(NONE, null, null);
        }
        boolean latestApproved = latest.stream().anyMatch(RouteOptionsTool::isApproved);
        // Mỗi chuyến tối đa một bản đã duyệt: nằm ngoài lần chạy mới nhất nghĩa là của một lần chạy trước. Chỉ đếm, không nạp
        boolean earlierApproved = !latestApproved && routePlans.countApprovedOutsideRun(tripId, companyId, runId) > 0;
        return new RouteOptions(null, latest.stream().map(RouteOptionsTool::optionOf).toList(),
                earlierApproved ? Boolean.TRUE : null);
    }

    private static boolean isApproved(RoutePlan plan) {
        return Boolean.TRUE.equals(plan.getApproved());
    }

    /** Một bản tuyến như {@code get_route_options} kể (km một chữ số lẻ, phút, số điểm trễ hạn); thẻ duyệt tuyến dùng lại đúng số này. */
    public static Option optionOf(RoutePlan plan) {
        Integer meters = plan.getTotalDistanceMeters();
        Integer seconds = plan.getTotalDurationSeconds();
        return new Option(plan.getCandidateLabel(), plan.getObjective(),
                meters == null ? null : Math.round(meters / 100.0) / 10.0,
                seconds == null ? null : (int) Math.round(seconds / 60.0),
                lateStops(plan), isApproved(plan));
    }

    /**
     * Số điểm trễ hạn của bản tuyến: số mã điểm trong {@code deadlineMissedStops} của {@code proposal_json}, tính như cột
     * {@code deadlineMissedCount} của API danh sách tuyến; {@code null} khi bản không có số đó.
     */
    private static Integer lateStops(RoutePlan plan) {
        if (plan.getProposalJson() == null || !(plan.getProposalJson().get("deadlineMissedStops") instanceof List<?> list)) {
            return null;
        }
        return (int) list.stream().filter(Number.class::isInstance).count();
    }
}
