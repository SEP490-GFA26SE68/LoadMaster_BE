package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.COMPANY;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_CODE;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_ID;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.trip;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.turn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Thẻ duyệt phương án tuyến: chọn trong ba phương án của lần chạy mới nhất, đúng điều kiện của {@code approveRoutePlan}
 * (chuyến Nháp / Đã lập kế hoạch, chưa là bản đang duyệt). Chỉ đọc: không hàm ghi nào của kho bản tuyến được gọi.
 */
class ApproveRouteCardTest {

    private static final String RUN = "run-7";

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper trips = mock(TripLookupHelper.class);
    private final RoutePlanRepository routePlans = mock(RoutePlanRepository.class);
    private final ApproveRouteCard card = new ApproveRouteCard(currentUser, trips, routePlans);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    private Trip tripIn(TripStatus status) {
        Trip trip = trip(status);
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenReturn(trip);
        return trip;
    }

    private RoutePlan candidate(long id, String label, String objective, boolean approved, boolean active) {
        return RoutePlan.builder().id(id).runId(RUN).candidateLabel(label).objective(objective)
                .totalDistanceMeters(38_240).totalDurationSeconds(5_700).approved(approved).isActive(active)
                .proposalJson(Map.of("deadlineMissedStops", List.of(11L, 12L))).build();
    }

    /** Lần chạy mới nhất có ba phương án A · B · C chưa duyệt. */
    private void latestRunOfThree() {
        when(routePlans.findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any())).thenReturn(List.of(RUN));
        when(routePlans.findCandidatesOfRun(TRIP_ID, COMPANY, RUN)).thenReturn(List.of(
                candidate(54L, "A", "SHORTEST", false, false),
                candidate(55L, "B", "AVOID_CONGESTION", false, false),
                candidate(56L, "C", "DEADLINE_FIRST", false, false)));
    }

    private CardDraft draft(String option) {
        return card.draft(new CardRequest(null, option, null), turn());
    }

    /** Chỉ hai lần đọc hẹp (mã lần chạy mới nhất và các bản của nó); không lời gọi nào khác, nhất là hàm ghi. */
    private void assertOnlyTheTwoReads() {
        verify(routePlans).findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any());
        verify(routePlans).findCandidatesOfRun(TRIP_ID, COMPANY, RUN);
        verifyNoMoreInteractions(routePlans);
    }

    @Test
    void itIsADispatcherCardOfTypeApproveRoute() {
        assertThat(card.type()).isEqualTo("APPROVE_ROUTE");
        assertThat(card.roles()).containsExactly(UserRole.DISPATCHER);
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"DRAFT", "PLANNED"})
    void aCandidateOfTheLatestRunMakesACardThatWarnsItStalesThePlans(TripStatus status) {
        tripIn(status);
        latestRunOfThree();

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("PROPOSED");
        ActionProposal proposal = draft.proposal();
        assertThat(proposal.type()).isEqualTo("APPROVE_ROUTE");
        assertThat(proposal.tripId()).isEqualTo(TRIP_ID);
        assertThat(proposal.tripCode()).isEqualTo(TRIP_CODE);
        assertThat(proposal.warning()).isEqualTo("STALES_PLANS");
        assertThat(proposal.target()).isEqualTo(ActionProposal.Target.ofRoutePlan(55L));
        assertThat(proposal.details()).extracting(ActionProposal.Detail::code, ActionProposal.Detail::value)
                .containsExactly(tuple("OPTION", "B"), tuple("OBJECTIVE", "AVOID_CONGESTION"),
                        tuple("DISTANCE_KM", "38.2"), tuple("DURATION_MIN", "95"), tuple("LATE_STOPS", "2"));
        assertThat(proposal.items()).isEmpty();
        assertThat(proposal.creditCost()).isNull();
        assertOnlyTheTwoReads();
    }

    @Test
    void theOptionIsMatchedWhateverItsCaseAndPadding() {
        tripIn(TripStatus.DRAFT);
        latestRunOfThree();

        CardDraft draft = draft("  c ");

        assertThat(draft.status()).isEqualTo("PROPOSED");
        assertThat(draft.proposal().target().routePlanId()).isEqualTo(56L);
        assertThat(draft.proposal().detail("OPTION")).isEqualTo("C");
    }

    @Test
    void theJsonTargetHoldsOnlyTheRoutePlanId() {
        tripIn(TripStatus.DRAFT);
        latestRunOfThree();

        JsonNode json = CardTestSupport.node(draft("A").proposal());

        List<String> keys = new ArrayList<>();
        json.get("target").properties().forEach(entry -> keys.add(entry.getKey()));
        assertThat(keys).containsExactly("routePlanId");
        assertThat(json.get("warning").asString()).isEqualTo("STALES_PLANS");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "D", "AB", "1", "A\nB", "*"})
    void anOptionThatIsNotInTheLatestRunIsNoOption(String option) {
        tripIn(TripStatus.DRAFT);
        latestRunOfThree();

        CardDraft draft = draft(option);

        assertThat(draft.status()).isEqualTo("NO_OPTION");
        assertThat(draft.proposal()).isNull();
    }

    @Test
    void aTripWithNoRouteRunHasNoOption() {
        tripIn(TripStatus.DRAFT);
        when(routePlans.findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any())).thenReturn(List.of());

        assertThat(draft("A").status()).isEqualTo("NO_OPTION");
        verify(routePlans).findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any());
        verifyNoMoreInteractions(routePlans);
    }

    @Test
    void aRunThatVanishedBetweenTheTwoReadsHasNoOption() {
        tripIn(TripStatus.DRAFT);
        when(routePlans.findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any())).thenReturn(List.of(RUN));
        when(routePlans.findCandidatesOfRun(TRIP_ID, COMPANY, RUN)).thenReturn(List.of());

        assertThat(draft("A").status()).isEqualTo("NO_OPTION");
    }

    @Test
    void aCandidateThatIsTheApprovedActivePlanIsAlreadyApproved() {
        tripIn(TripStatus.PLANNED);
        when(routePlans.findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any())).thenReturn(List.of(RUN));
        when(routePlans.findCandidatesOfRun(TRIP_ID, COMPANY, RUN)).thenReturn(List.of(
                candidate(54L, "A", "SHORTEST", false, false), candidate(55L, "B", "AVOID_CONGESTION", true, true)));

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("ALREADY_APPROVED");
        assertThat(draft.proposal()).isNull();
        assertThat(draft("A").status()).isEqualTo("PROPOSED");
    }

    /** {@code approveRoutePlan} chỉ chặn bản vừa duyệt vừa đang hoạt động: bản duyệt mà đã bị gỡ hoạt động thì duyệt lại được. */
    @Test
    void anApprovedButInactivePlanCanBeApprovedAgainLikeTheEndpointAllows() {
        tripIn(TripStatus.PLANNED);
        when(routePlans.findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any())).thenReturn(List.of(RUN));
        when(routePlans.findCandidatesOfRun(TRIP_ID, COMPANY, RUN))
                .thenReturn(List.of(candidate(55L, "B", "AVOID_CONGESTION", true, false)));

        assertThat(draft("B").status()).isEqualTo("PROPOSED");
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, mode = EnumSource.Mode.EXCLUDE, names = {"DRAFT", "PLANNED"})
    void aTripPastPlanningCannotHaveARoutePlanApproved(TripStatus status) {
        tripIn(status);

        CardDraft draft = draft("A");

        assertThat(draft.status()).isEqualTo("TRIP_NOT_EDITABLE");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(routePlans);
    }

    @Test
    void aTripOfAnotherCompanyIsLikeNoTrip() {
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));

        CardDraft draft = draft("A");

        assertThat(draft.status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(routePlans);
    }

    @Test
    void numbersTheSystemDoesNotHaveAreLeftOutNotInvented() {
        tripIn(TripStatus.DRAFT);
        when(routePlans.findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any())).thenReturn(List.of(RUN));
        RoutePlan bare = RoutePlan.builder().id(55L).runId(RUN).candidateLabel("B").objective("SOMETHING_ELSE")
                .approved(false).isActive(false).build();
        when(routePlans.findCandidatesOfRun(TRIP_ID, COMPANY, RUN)).thenReturn(List.of(bare));

        ActionProposal proposal = draft("B").proposal();

        assertThat(proposal.details()).extracting(ActionProposal.Detail::code).containsExactly("OPTION");
    }
}
