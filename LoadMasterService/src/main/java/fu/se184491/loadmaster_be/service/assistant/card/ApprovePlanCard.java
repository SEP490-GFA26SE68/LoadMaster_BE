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
 * nhất của chuyến (như {@code compare_plans}); một lần chạy ra 1 đến 3 phương án nên nhãn B hay C có thể không có.
 *
 * <p>Thứ tự kiểm: chuyến phải Đã lập kế hoạch trước, rồi mới đọc phương án và kiểm đã duyệt, lỗi thời, còn kiện chưa xếp.
 * {@code approvePlan} kiểm phương án trước rồi mới tới chuyến; thẻ đảo chỗ chuyến lên đầu vì kiểm chuyến không cần đọc
 * phương án. Chỉ khác ở lý do được báo khi có nhiều điều cùng sai; thẻ hay API đều từ chối cả hai.
 *
 * <p>Duyệt xong không hoàn tác được nên thẻ mang cảnh báo {@link ActionProposal#NO_UNDO}. Chuyến đang có một phương án khác
 * đã duyệt không chặn: engine gỡ duyệt phương án đó khi duyệt phương án mới ({@code load_plan_service.py approve_plan} gọi
 * {@code _unapprove_other_plans_of_trip}), nên thẻ vẫn ra và kèm ghi chú {@link CardDraft#REPLACES_APPROVED_PLAN} cho mô
 * hình (từ vựng cảnh báo của ứng dụng đóng, nên điều này không nằm trong thẻ gửi ứng dụng). Chỉ đọc danh sách phương án;
 * {@code approvePlan} không bao giờ được gọi.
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
        List<LoadPlanDetailResponse> all = plansOf(trip.getId());
        LoadPlanDetailResponse plan = latestRunPlan(all, option);
        if (plan == null) {
            return CardDraft.of(CardDraft.NO_OPTION);
        }
        if (Boolean.TRUE.equals(plan.getApproved())) {
            return CardDraft.of(CardDraft.ALREADY_APPROVED);
        }
        if (Boolean.TRUE.equals(plan.getStale())) {
            return CardDraft.of(CardDraft.STALE);
        }
        int unplaced = plan.getUnplaced() == null ? 0 : plan.getUnplaced().size();
        if (unplaced > 0 || Boolean.FALSE.equals(plan.getComplete())) {
            return CardDraft.of(CardDraft.INCOMPLETE);
        }
        List<ActionProposal.Detail> details = new ArrayList<>();
        String label = plan.getCandidateLabel();
        add(details, ActionProposal.Detail.OPTION, label != null && OPTION_LABEL.matcher(label).matches() ? label : null);
        add(details, ActionProposal.Detail.VOLUME_PERCENT, percent(plan.getVolumeUtilization()));
        add(details, ActionProposal.Detail.PLACED,
                whole(plan.getPlacements() == null ? 0 : plan.getPlacements().size()));
        add(details, ActionProposal.Detail.UNPLACED, whole(unplaced));
        // Engine chỉ giữ một phương án đã duyệt cho mỗi chuyến: phương án khác đang được duyệt sẽ bị thay
        boolean replacesApproved = all.stream().anyMatch(other -> Boolean.TRUE.equals(other.getApproved())
                && !Objects.equals(other.getId(), plan.getId()));
        return CardDraft.proposed(proposalOf(trip, type(), details, ActionProposal.NO_UNDO,
                        ActionProposal.Target.ofLoadPlan(plan.getId()), null, null),
                replacesApproved ? List.of(CardDraft.REPLACES_APPROVED_PLAN) : List.of());
    }

    private List<LoadPlanDetailResponse> plansOf(Long tripId) {
        TripLoadPlansResponse response = loadPlans.getTripLoadPlans(tripId);
        return response == null || response.getPlans() == null ? List.of() : response.getPlans();
    }

    /** Phương án nhãn {@code option} của lần chạy mới nhất (mã job lớn nhất); trùng nhãn thì phương án mã nhỏ nhất. */
    private static LoadPlanDetailResponse latestRunPlan(List<LoadPlanDetailResponse> all, String option) {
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
