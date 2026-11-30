package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.data.RouteOptionsTool;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Thẻ duyệt một phương án tuyến A · B · C ({@code POST /api/route-plans/{routePlanId}/approve}). Phương án phải thuộc lần tối
 * ưu tuyến mới nhất của chuyến (cùng cách chọn và cùng số liệu với {@code get_route_options}); chuyến Nháp hay Đã lập kế
 * hoạch; bản vừa duyệt vừa đang hoạt động thì đã duyệt rồi, đúng điều kiện của API. Duyệt tuyến làm các phương án xếp hàng
 * của chuyến thành lỗi thời nên thẻ mang cảnh báo {@link ActionProposal#STALES_PLANS}. Chỉ đọc hai truy vấn hẹp của kho bản tuyến.
 */
@Component
public class ApproveRouteCard extends TripCard {

    private static final Pattern OPTION_LABEL = Pattern.compile("^[A-Z]$");
    /** Ba mục tiêu của bản tuyến mà ứng dụng biết; mục tiêu lạ thì không có dòng. */
    private static final Set<String> OBJECTIVES = Set.of("SHORTEST", "AVOID_CONGESTION", "DEADLINE_FIRST");

    private final RoutePlanRepository routePlans;

    public ApproveRouteCard(CurrentUserService currentUser, TripLookupHelper trips, RoutePlanRepository routePlans) {
        super(currentUser, trips);
        this.routePlans = routePlans;
    }

    @Override
    public String type() {
        return ActionProposal.APPROVE_ROUTE;
    }

    @Override
    public CardDraft draft(CardRequest request, AssistantTurn turn) {
        Trip trip = findTrip(tripCodeOf(request, turn.currentTripCode()));
        if (trip == null) {
            return CardDraft.of(CardDraft.TRIP_NOT_FOUND);
        }
        if (!isOpen(trip)) {
            return CardDraft.of(CardDraft.TRIP_NOT_EDITABLE);
        }
        String option = StringUtils.hasText(request.option()) ? request.option().strip().toUpperCase(Locale.ROOT) : "";
        if (!OPTION_LABEL.matcher(option).matches()) {
            return CardDraft.of(CardDraft.NO_OPTION);
        }
        Long companyId = companyId();
        List<String> latestRun = routePlans.findLatestCandidateRunIds(trip.getId(), companyId, PageRequest.of(0, 1));
        if (latestRun.isEmpty()) {
            return CardDraft.of(CardDraft.NO_OPTION);
        }
        RoutePlan plan = routePlans.findCandidatesOfRun(trip.getId(), companyId, latestRun.get(0)).stream()
                .filter(candidate -> option.equals(candidate.getCandidateLabel())).findFirst().orElse(null);
        if (plan == null) {
            return CardDraft.of(CardDraft.NO_OPTION);
        }
        // Như approveRoutePlan: chỉ bản vừa duyệt vừa đang hoạt động mới bị chặn
        if (Boolean.TRUE.equals(plan.getApproved()) && Boolean.TRUE.equals(plan.getIsActive())) {
            return CardDraft.of(CardDraft.ALREADY_APPROVED);
        }
        RouteOptionsTool.Option facts = RouteOptionsTool.optionOf(plan);
        List<ActionProposal.Detail> details = new ArrayList<>();
        add(details, ActionProposal.Detail.OPTION, matching(OPTION_LABEL, facts.option()));
        add(details, ActionProposal.Detail.OBJECTIVE, facts.objective() != null && OBJECTIVES.contains(facts.objective())
                ? facts.objective() : null);
        add(details, ActionProposal.Detail.DISTANCE_KM, facts.distanceKm() == null ? null : tenth(facts.distanceKm()));
        add(details, ActionProposal.Detail.DURATION_MIN,
                facts.durationMinutes() == null ? null : whole(facts.durationMinutes()));
        add(details, ActionProposal.Detail.LATE_STOPS, facts.lateStops() == null ? null : whole(facts.lateStops()));
        return CardDraft.proposed(proposalOf(trip, type(), details, ActionProposal.STALES_PLANS,
                ActionProposal.Target.ofRoutePlan(plan.getId()), null, null));
    }

    private static String matching(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches() ? value : null;
    }
}
