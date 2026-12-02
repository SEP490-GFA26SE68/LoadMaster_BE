package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Thẻ tối ưu tuyến ({@code POST /api/trips/{tripId}/optimize-route}). Kiểm đúng điều kiện của API đó: chuyến Nháp hay Đã
 * lập kế hoạch, có ít nhất một điểm giao và mọi điểm giao đã có toạ độ. Chỉ đọc điểm giao của chuyến; không tối ưu gì.
 */
@Component
public class OptimizeRouteCard extends TripCard {

    private final DeliveryStopRepository deliveryStops;

    public OptimizeRouteCard(CurrentUserService currentUser, TripLookupHelper trips,
                             DeliveryStopRepository deliveryStops) {
        super(currentUser, trips);
        this.deliveryStops = deliveryStops;
    }

    @Override
    public String type() {
        return ActionProposal.OPTIMIZE_ROUTE;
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
        List<DeliveryStop> stops = deliveryStops.findByTripIdOrderByStopSequenceAsc(trip.getId());
        if (stops.isEmpty()) {
            return CardDraft.of(CardDraft.NO_STOPS);
        }
        if (stops.stream().anyMatch(stop -> stop.getLatitude() == null || stop.getLongitude() == null)) {
            return CardDraft.of(CardDraft.MISSING_COORDINATES);
        }
        List<ActionProposal.Detail> details = new ArrayList<>();
        add(details, ActionProposal.Detail.STOPS, whole(stops.size()));
        add(details, ActionProposal.Detail.DEPARTURE, departureOf(trip));
        return CardDraft.proposed(proposalOf(trip, type(), details, null, null, null, null));
    }
}
