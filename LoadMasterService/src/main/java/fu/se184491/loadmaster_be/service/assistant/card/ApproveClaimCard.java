package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.trip.TripClaimStatus;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.trip.TripClaim;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripClaimRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Thẻ duyệt đơn nhận chuyến của tài xế ({@code POST /api/trips/{tripId}/claims/{claimId}/approve}). Đơn do ký hiệu {@code DN…}
 * mà lượt này đã cấp cho mô hình chỉ tới ({@link AssistantTurn#claimOf}); ký hiệu lạ thì không đọc gì. Kiểm đúng điều kiện
 * của API: chuyến Nháp, Đã lập kế hoạch hoặc Đang xếp hàng, chưa có tài xế, đơn còn chờ duyệt và thuộc đúng chuyến đó. Đơn đã mất, đã được
 * xử lý hay của chuyến khác đều là "ký hiệu không còn đúng" ({@code UNKNOWN_REF}). Tên tài xế trên thẻ là tên đã đưa cho mô
 * hình (một dòng), không đọc lại tài khoản tài xế. Chỉ đọc một đơn; không hàm ghi nào của kho đơn được gọi.
 */
@Component
public class ApproveClaimCard extends TripCard {

    private final TripClaimRepository claims;
    private final DeliveryStopRepository deliveryStops;

    public ApproveClaimCard(CurrentUserService currentUser, TripLookupHelper trips, TripClaimRepository claims,
                            DeliveryStopRepository deliveryStops) {
        super(currentUser, trips);
        this.claims = claims;
        this.deliveryStops = deliveryStops;
    }

    @Override
    public String type() {
        return ActionProposal.APPROVE_CLAIM;
    }

    @Override
    public CardDraft draft(CardRequest request, AssistantTurn turn) {
        String ref = StringUtils.hasText(request.claimRef()) ? request.claimRef().strip().toUpperCase(Locale.ROOT) : null;
        Optional<AssistantTurn.ClaimRef> issued = turn.claimOf(ref);
        if (issued.isEmpty()) {
            return CardDraft.of(CardDraft.UNKNOWN_REF);
        }
        // Chuyến của đơn là chuyến mà ký hiệu đã gắn khi đưa đơn cho mô hình; thiếu thì chuyến mô hình nêu hay đang xem
        String tripCode = issued.get().tripCode() != null ? issued.get().tripCode()
                : tripCodeOf(request, turn.currentTripCode());
        Trip trip = findTrip(tripCode);
        if (trip == null) {
            return CardDraft.of(CardDraft.TRIP_NOT_FOUND);
        }
        if (trip.getStatus() == null || !trip.getStatus().isClaimable()) {
            return CardDraft.of(CardDraft.TRIP_NOT_EDITABLE);
        }
        if (trip.getDriver() != null) {
            return CardDraft.of(CardDraft.TRIP_HAS_DRIVER);
        }
        TripClaim claim = claims.findByIdAndCompanyId(issued.get().claimId(), companyId()).orElse(null);
        if (claim == null || claim.getStatus() != TripClaimStatus.PENDING || claim.getTrip() == null
                || !trip.getId().equals(claim.getTrip().getId())) {
            return CardDraft.of(CardDraft.UNKNOWN_REF);
        }
        List<ActionProposal.Detail> details = new ArrayList<>();
        add(details, ActionProposal.Detail.DRIVER, shown(issued.get().driverName()));
        add(details, ActionProposal.Detail.STOPS, whole(deliveryStops.countByTripId(trip.getId())));
        add(details, ActionProposal.Detail.DEPARTURE, departureOf(trip));
        return CardDraft.proposed(proposalOf(trip, type(), details, null,
                ActionProposal.Target.ofClaim(claim.getId()), null, null));
    }
}
