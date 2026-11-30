package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.TripLoadPlansResponse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Thẻ duyệt một phương án xếp hàng ({@code POST /api/load-plans/{loadPlanId}/approve}). Phương án thuộc lần chạy tối ưu mới
 * nhất của chuyến (như {@code compare_plans}, nhãn A · B · C); kiểm đúng thứ tự của {@code approvePlan}: đã duyệt, rồi lỗi
 * thời, rồi chuyến phải Đã lập kế hoạch (kiểm chuyến làm trước vì không cần đọc phương án). Duyệt xong không hoàn tác được nên
 * thẻ mang cảnh báo {@link ActionProposal#NO_UNDO}. Chỉ đọc danh sách phương án; {@code approvePlan} không bao giờ được gọi.
 */
@Component
public class ApprovePlanCard extends TripCard {

    private static final Pattern OPTION_LABEL = Pattern.compile("^[A-Z]$");

    private final LoadPlanQueryService loadPlans;

    public ApprovePlanCard(CurrentUserService currentUser, TripLookupHelper trips, LoadPlanQueryService loadPlans) {
        super(currentUser, trips);
        this.loadPlans = loadPlans;
    }

    @Override
    public String type() {
        return ActionProposal.APPROVE_PLAN;
    }

    @Override
    public CardDraft draft(CardRequest request, AssistantTurn turn) {
        Trip trip = findTrip(tripCodeOf(request, turn.currentTripCode()));
        if (trip == null) {
            return CardDraft.of(CardDraft.TRIP_NOT_FOUND);
        }
        if (trip.getStatus() != TripStatus.PLANNED) {
            return CardDraft.of(CardDraft.NOT_PLANNED);
        }
        if (!StringUtils.hasText(request.option())) {
            return CardDraft.of(CardDraft.NO_OPTION);
        }
        String option = request.option().strip().toUpperCase(Locale.ROOT);
        LoadPlanDetailResponse plan = latestRunPlan(trip.getId(), option);
        if (plan == null) {
            return CardDraft.of(CardDraft.NO_OPTION);
        }
        if (Boolean.TRUE.equals(plan.getApproved())) {
            return CardDraft.of(CardDraft.ALREADY_APPROVED);
        }
        if (Boolean.TRUE.equals(plan.getStale())) {
            return CardDraft.of(CardDraft.STALE);
        }
        List<ActionProposal.Detail> details = new ArrayList<>();
        String label = plan.getCandidateLabel();
        add(details, ActionProposal.Detail.OPTION, label != null && OPTION_LABEL.matcher(label).matches() ? label : null);
        add(details, ActionProposal.Detail.VOLUME_PERCENT, percent(plan.getVolumeUtilization()));
        add(details, ActionProposal.Detail.PLACED,
                whole(plan.getPlacements() == null ? 0 : plan.getPlacements().size()));
        add(details, ActionProposal.Detail.UNPLACED,
                whole(plan.getUnplaced() == null ? 0 : plan.getUnplaced().size()));
        add(details, ActionProposal.Detail.REHANDLING,
                plan.getRehandlingCount() == null ? null : whole(plan.getRehandlingCount()));
        return CardDraft.proposed(proposalOf(trip, type(), details, ActionProposal.NO_UNDO,
                ActionProposal.Target.ofLoadPlan(plan.getId()), null, null));
    }

    /** Phương án nhãn {@code option} của lần chạy mới nhất (mã job lớn nhất); trùng nhãn thì phương án mã nhỏ nhất. */
    private LoadPlanDetailResponse latestRunPlan(Long tripId, String option) {
        TripLoadPlansResponse response = loadPlans.getTripLoadPlans(tripId);
        List<LoadPlanDetailResponse> all = response == null || response.getPlans() == null
                ? List.of() : response.getPlans();
        Long latestJob = all.stream().map(LoadPlanDetailResponse::getJobId).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        if (latestJob == null) {
            return null;
        }
        return all.stream()
                .filter(plan -> latestJob.equals(plan.getJobId()))
                .filter(plan -> plan.getCandidateLabel() != null
                        && option.equals(plan.getCandidateLabel().strip().toUpperCase(Locale.ROOT)))
                .min(Comparator.comparing(LoadPlanDetailResponse::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .orElse(null);
    }

    /** Tỷ lệ 0…1 của dịch vụ tối ưu thành phần trăm, một chữ số lẻ, trong 0…100; không có số thì {@code null}. */
    private static String percent(BigDecimal ratio) {
        if (ratio == null) {
            return null;
        }
        double percent = Math.round(ratio.doubleValue() * 1000) / 10.0;
        return tenth(Math.max(0.0, Math.min(100.0, percent)));
    }
}
