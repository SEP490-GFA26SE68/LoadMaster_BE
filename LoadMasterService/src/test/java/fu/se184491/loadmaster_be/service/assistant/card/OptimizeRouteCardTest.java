package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.COMPANY;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_CODE;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_ID;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.stops;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.trip;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.turn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Thẻ tối ưu tuyến: chỉ đọc, đúng điều kiện của {@code optimizeRoute} (chuyến Nháp / Đã lập kế hoạch, có điểm, đủ toạ độ). */
class OptimizeRouteCardTest {

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper trips = mock(TripLookupHelper.class);
    private final DeliveryStopRepository deliveryStops = mock(DeliveryStopRepository.class);
    private final OptimizeRouteCard card = new OptimizeRouteCard(currentUser, trips, deliveryStops);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    private Trip tripIn(TripStatus status) {
        Trip trip = trip(status);
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenReturn(trip);
        return trip;
    }

    private CardDraft draft(String tripCode) {
        return card.draft(new CardRequest(tripCode, null, null), turn());
    }

    /** Chỉ đúng một lần đọc điểm giao của chuyến; không có lời gọi nào khác (kể cả hàm ghi). */
    private void assertOnlyReadTheStops() {
        verify(deliveryStops).findByTripIdOrderByStopSequenceAsc(TRIP_ID);
        verifyNoMoreInteractions(deliveryStops);
    }

    @Test
    void itIsADispatcherCardOfTypeOptimizeRoute() {
        assertThat(card.type()).isEqualTo("OPTIMIZE_ROUTE");
        assertThat(card.roles()).containsExactly(UserRole.DISPATCHER);
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"DRAFT", "PLANNED"})
    void aDraftOrPlannedTripWithLocatedStopsMakesACard(TripStatus status) {
        tripIn(status);
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(stops(3));

        CardDraft draft = draft(null);

        assertThat(draft.status()).isEqualTo("PROPOSED");
        ActionProposal proposal = draft.proposal();
        assertThat(proposal.type()).isEqualTo("OPTIMIZE_ROUTE");
        assertThat(proposal.tripId()).isEqualTo(TRIP_ID);
        assertThat(proposal.tripCode()).isEqualTo(TRIP_CODE);
        assertThat(proposal.tripName()).isEqualTo("Chuyến sáng thứ Bảy");
        assertThat(proposal.backToDraft()).isFalse();
        assertThat(proposal.items()).isEmpty();
        assertThat(proposal.details()).extracting(ActionProposal.Detail::code, ActionProposal.Detail::value)
                .containsExactly(tuple("STOPS", "3"), tuple("DEPARTURE", "2026-11-28T07:30:00"));
        assertThat(proposal.warning()).isNull();
        assertThat(proposal.target()).isNull();
        assertThat(proposal.creditCost()).isNull();
        assertThat(proposal.nextSteps()).isEmpty();
        assertThat(ActionProposal.ID_FORMAT.matcher(proposal.id()).matches()).isTrue();
        assertOnlyReadTheStops();
    }

    @Test
    void theTripIsFoundInTheCallersCompanyByTheNamedCode() {
        Trip other = Trip.builder().id(88L).tripCode("TRIP-OTHER").status(TripStatus.DRAFT).build();
        when(trips.requireTrip("TRIP-OTHER", COMPANY)).thenReturn(other);
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(88L)).thenReturn(stops(1));

        CardDraft draft = card.draft(new CardRequest("TRIP-OTHER", null, null), turn());

        assertThat(draft.status()).isEqualTo("PROPOSED");
        assertThat(draft.proposal().tripCode()).isEqualTo("TRIP-OTHER");
        verify(trips).requireTrip("TRIP-OTHER", COMPANY);
    }

    @Test
    void aTripOfAnotherCompanyIsLikeNoTripAndNothingElseIsRead() {
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));

        CardDraft draft = draft(null);

        assertThat(draft.status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(draft.proposal()).isNull();
        verifyNoMoreInteractions(deliveryStops);
    }

    @Test
    void withNoTripNamedAndNoneOpenThereIsNoTrip() {
        AssistantTurn noTripOpen = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withCards(), "vi", null, false,
                null, List.of());

        CardDraft draft = card.draft(new CardRequest(null, null, null), noTripOpen);

        assertThat(draft.status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(draft.proposal()).isNull();
        verifyNoMoreInteractions(trips, deliveryStops);
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, mode = EnumSource.Mode.EXCLUDE, names = {"DRAFT", "PLANNED"})
    void aTripPastPlanningCannotBeOptimized(TripStatus status) {
        tripIn(status);

        CardDraft draft = draft(null);

        assertThat(draft.status()).isEqualTo("TRIP_NOT_EDITABLE");
        assertThat(draft.proposal()).isNull();
        verifyNoMoreInteractions(deliveryStops);
    }

    @Test
    void aTripWithoutStopsHasNoStops() {
        tripIn(TripStatus.DRAFT);
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(List.of());

        CardDraft draft = draft(null);

        assertThat(draft.status()).isEqualTo("NO_STOPS");
        assertThat(draft.proposal()).isNull();
        assertOnlyReadTheStops();
    }

    @Test
    void aStopWithoutCoordinatesBlocksTheCard() {
        tripIn(TripStatus.DRAFT);
        List<DeliveryStop> stops = new ArrayList<>(stops(2));
        stops.add(CardTestSupport.stop(950L, 3, false));
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(stops);

        assertThat(draft(null).status()).isEqualTo("MISSING_COORDINATES");
    }

    @Test
    void aStopMissingOnlyItsLongitudeBlocksTheCardToo() {
        tripIn(TripStatus.DRAFT);
        DeliveryStop half = CardTestSupport.stop(950L, 1, true);
        half.setLongitude(null);
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(List.of(half));

        assertThat(draft(null).status()).isEqualTo("MISSING_COORDINATES");
    }

    @Test
    void anUnnamedTripHasNoNameAndAnUnsetDepartureHasNoDepartureLine() {
        Trip trip = tripIn(TripStatus.DRAFT);
        trip.setTripName("   ");
        trip.setDepartureTime(null);
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(stops(1));

        ActionProposal proposal = draft(null).proposal();

        assertThat(proposal.tripName()).isNull();
        assertThat(proposal.details()).extracting(ActionProposal.Detail::code).containsExactly("STOPS");
    }

    @Test
    void theDepartureIsWrittenToTheSecondEvenWithFractions() {
        Trip trip = tripIn(TripStatus.PLANNED);
        trip.setDepartureTime(LocalDateTime.of(2026, 12, 1, 6, 0, 0, 123_000_000));
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(stops(1));

        assertThat(draft(null).proposal().detail("DEPARTURE")).isEqualTo("2026-12-01T06:00:00");
    }

    @Test
    void theJsonHasNoTargetAndNoOptionalKeysItDoesNotUse() {
        tripIn(TripStatus.DRAFT);
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(stops(2));

        String json = CardTestSupport.stableJson(draft(null).proposal());

        assertThat(json).doesNotContain("target").doesNotContain("warning").doesNotContain("credit")
                .doesNotContain("nextSteps");
    }
}
