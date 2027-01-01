package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.TripLoadPlansResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.UnplacedPackageResponse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.COMPANY;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_CODE;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_ID;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.trip;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.turn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Thẻ duyệt phương án xếp hàng: phương án của lần chạy mới nhất, nhãn như {@code compare_plans}. Thứ tự kiểm: chuyến Đã lập
 * kế hoạch trước (không cần đọc phương án), rồi đã duyệt, rồi lỗi thời, rồi thiếu kiện ({@code approvePlan} kiểm phương án trước chuyến; chỉ
 * khác ở lý do được báo khi nhiều điều cùng sai). Chỉ đọc: {@code approvePlan} không bao giờ được gọi.
 */
class ApprovePlanCardTest {

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper trips = mock(TripLookupHelper.class);
    private final LoadPlanQueryService loadPlans = mock(LoadPlanQueryService.class);
    private final ApprovePlanCard card = new ApprovePlanCard(currentUser, trips, loadPlans);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    private Trip tripIn(TripStatus status) {
        Trip trip = trip(status);
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenReturn(trip);
        return trip;
    }

    private static LoadPlanDetailResponse plan(long id, long jobId, String label, boolean approved, boolean stale) {
        List<PlacementDetailResponse> placed = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            placed.add(PlacementDetailResponse.builder().build());
        }
        return LoadPlanDetailResponse.builder().id(id).tripId(TRIP_ID).jobId(jobId).candidateLabel(label)
                .approved(approved).stale(stale).volumeUtilization(new BigDecimal("0.7849"))
                .complete(true).placements(placed).unplaced(List.of()).build();
    }

    private void plansAre(LoadPlanDetailResponse... plans) {
        when(loadPlans.getTripLoadPlans(TRIP_ID)).thenReturn(TripLoadPlansResponse.builder().tripId(TRIP_ID)
                .plans(List.of(plans)).build());
    }

    private CardDraft draft(String option) {
        return card.draft(new CardRequest(null, option, null), turn());
    }

    private void assertOnlyReadThePlans() {
        verify(loadPlans).getTripLoadPlans(TRIP_ID);
        verify(loadPlans, never()).approvePlan(any());
        verifyNoMoreInteractions(loadPlans);
    }

    @Test
    void itIsADispatcherCardOfTypeApprovePlan() {
        assertThat(card.type()).isEqualTo("APPROVE_PLAN");
        assertThat(card.roles()).containsExactly(UserRole.DISPATCHER);
    }

    @Test
    void aFreshPlanOfAPlannedTripMakesACardThatWarnsItCannotBeUndone() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(21L, 10L, "A", false, false), plan(31L, 11L, "A", false, false),
                plan(32L, 11L, "B", false, false), plan(33L, 11L, "C", false, false));

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("PROPOSED");
        ActionProposal proposal = draft.proposal();
        assertThat(proposal.type()).isEqualTo("APPROVE_PLAN");
        assertThat(proposal.tripId()).isEqualTo(TRIP_ID);
        assertThat(proposal.tripCode()).isEqualTo(TRIP_CODE);
        assertThat(proposal.warning()).isEqualTo("NO_UNDO");
        assertThat(proposal.target()).isEqualTo(ActionProposal.Target.ofLoadPlan(32L));
        assertThat(proposal.details()).extracting(ActionProposal.Detail::code, ActionProposal.Detail::value)
                .containsExactly(tuple("OPTION", "B"), tuple("VOLUME_PERCENT", "78.5"), tuple("PLACED", "12"),
                        tuple("UNPLACED", "0"));
        assertThat(proposal.items()).isEmpty();
        assertThat(proposal.creditCost()).isNull();
        assertOnlyReadThePlans();
    }

    @Test
    void theOptionIsMatchedWhateverItsCaseAndPadding() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(32L, 11L, "B", false, false));

        assertThat(draft(" b\t").proposal().target().loadPlanId()).isEqualTo(32L);
    }

    @Test
    void theJsonTargetHoldsOnlyTheLoadPlanId() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(32L, 11L, "B", false, false));

        JsonNode json = CardTestSupport.node(draft("B").proposal());

        List<String> keys = new ArrayList<>();
        json.get("target").properties().forEach(entry -> keys.add(entry.getKey()));
        assertThat(keys).containsExactly("loadPlanId");
        assertThat(json.get("warning").asString()).isEqualTo("NO_UNDO");
    }

    /** Chỉ lần chạy mới nhất: phương án C của lần chạy cũ không được đề xuất. */
    @Test
    void aPlanOfAnOlderRunIsNotOffered() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(21L, 10L, "C", false, false), plan(31L, 11L, "A", false, false),
                plan(32L, 11L, "B", false, false));

        CardDraft draft = draft("C");

        assertThat(draft.status()).isEqualTo("NO_OPTION");
        assertThat(draft.proposal()).isNull();
    }

    /** Một lần chạy ra 1–3 phương án: nhãn không có trong lần chạy là không có lựa chọn, không phải lỗi. */
    @Test
    void aRunWithASinglePlanStillMakesACardAndHasNoOtherOption() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(31L, 11L, "A", false, false));

        assertThat(draft("A").status()).isEqualTo("PROPOSED");
        assertThat(draft("B").status()).isEqualTo("NO_OPTION");
        assertThat(draft("C").status()).isEqualTo("NO_OPTION");
    }

    /** Máy chủ từ chối duyệt phương án thiếu kiện ({@code PLAN_INCOMPLETE}) nên không soạn thẻ chắc chắn lỗi. */
    @Test
    void aPlanWithAPackageLeftOutIsNotOffered() {
        tripIn(TripStatus.PLANNED);
        LoadPlanDetailResponse leftOut = plan(32L, 11L, "B", false, false);
        leftOut.setComplete(null);
        leftOut.setUnplaced(List.of(UnplacedPackageResponse.builder().build()));
        LoadPlanDetailResponse incomplete = plan(33L, 11L, "C", false, false);
        incomplete.setComplete(false);
        plansAre(leftOut, incomplete);

        assertThat(draft("B").status()).isEqualTo("INCOMPLETE");
        assertThat(draft("C").status()).isEqualTo("INCOMPLETE");
        assertThat(draft("C").proposal()).isNull();
        assertThat(CardLabels.summary(draft("C"))).isNotEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "D", "AB", "1", "*"})
    void anOptionNotInTheLatestRunIsNoOption(String option) {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(31L, 11L, "A", false, false), plan(32L, 11L, "B", false, false));

        assertThat(draft(option).status()).isEqualTo("NO_OPTION");
    }

    @Test
    void aTripWithNoPlansHasNoOption() {
        tripIn(TripStatus.PLANNED);
        when(loadPlans.getTripLoadPlans(TRIP_ID)).thenReturn(TripLoadPlansResponse.builder().tripId(TRIP_ID).build());

        assertThat(draft("A").status()).isEqualTo("NO_OPTION");
    }

    /** Nhãn không phải một chữ cái (như bản chỉnh tay) vẫn chọn được theo chuỗi nhãn, nhưng thẻ không có dòng phương án. */
    @Test
    void aNonLetterLabelIsMatchedByItsStringAndLeavesOutTheOptionLine() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(34L, 11L, "MANUAL-1", false, false));

        CardDraft draft = draft("manual-1");

        assertThat(draft.status()).isEqualTo("PROPOSED");
        assertThat(draft.proposal().target().loadPlanId()).isEqualTo(34L);
        assertThat(draft.proposal().detail("OPTION")).isNull();
    }

    @Test
    void anApprovedPlanIsAlreadyApprovedEvenIfItIsAlsoStale() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(32L, 11L, "B", true, true));

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("ALREADY_APPROVED");
        assertThat(draft.proposal()).isNull();
    }

    /**
     * Duyệt phương án khác của cùng chuyến không bị chặn mà thay nó: bên engine
     * ({@code load_plan_service.py approve_plan} gọi {@code _unapprove_other_plans_of_trip}) gỡ duyệt mọi phương án đã duyệt
     * khác của chuyến. Từ vựng cảnh báo của ứng dụng đóng (không có chữ cho việc này) nên cảnh báo vẫn là NO_UNDO và điều đó
     * được nói ở câu tóm tắt cho mô hình.
     */
    @Test
    void anotherApprovedPlanOfTheTripIsReplacedNotBlockedAndTheDraftSaysSo() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(21L, 10L, "A", true, false), plan(32L, 11L, "B", false, false));

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("PROPOSED");
        assertThat(draft.notes()).containsExactly(CardDraft.REPLACES_APPROVED_PLAN);
        assertThat(draft.proposal().warning()).isEqualTo("NO_UNDO");
        assertThat(draft.proposal().target().loadPlanId()).isEqualTo(32L);
        assertThat(CardLabels.summary(draft)).contains("đang có một phương án xếp hàng đã duyệt");
        // Thẻ gửi ứng dụng không đổi hình: không khoá, không dòng nào mới
        assertThat(CardTestSupport.json(draft.proposal())).doesNotContain("REPLACES").doesNotContain("notes");
    }

    @Test
    void whenNoOtherPlanIsApprovedThereIsNoNote() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(21L, 10L, "A", false, false), plan(32L, 11L, "B", false, false));

        assertThat(draft("B").notes()).isEmpty();
    }

    @Test
    void thePlanBeingApprovedIsNotTheOtherApprovedPlan() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(32L, 11L, "B", true, false));

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("ALREADY_APPROVED");
        assertThat(draft.notes()).isEmpty();
    }

    @Test
    void aStalePlanIsStale() {
        tripIn(TripStatus.PLANNED);
        plansAre(plan(32L, 11L, "B", false, true));

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("STALE");
        assertThat(draft.proposal()).isNull();
        assertOnlyReadThePlans();
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "PLANNED")
    void aTripThatIsNotPlannedIsNotPlannedAndNoPlanIsRead(TripStatus status) {
        tripIn(status);

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("NOT_PLANNED");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(loadPlans);
    }

    @Test
    void aTripOfAnotherCompanyIsLikeNoTrip() {
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));

        CardDraft draft = draft("B");

        assertThat(draft.status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(loadPlans);
    }

    @Test
    void numbersTheSystemDoesNotHaveAreLeftOutAndPercentStaysWithinZeroToHundred() {
        tripIn(TripStatus.PLANNED);
        LoadPlanDetailResponse bare = LoadPlanDetailResponse.builder().id(32L).tripId(TRIP_ID).jobId(11L)
                .candidateLabel("B").approved(false).stale(false).volumeUtilization(new BigDecimal("1.2")).build();
        plansAre(bare);

        ActionProposal proposal = draft("B").proposal();

        assertThat(proposal.details()).extracting(ActionProposal.Detail::code, ActionProposal.Detail::value)
                .containsExactly(tuple("OPTION", "B"), tuple("VOLUME_PERCENT", "100.0"), tuple("PLACED", "0"),
                        tuple("UNPLACED", "0"));
    }

    @Test
    void aPlanWithoutAVolumeFigureHasNoVolumeLine() {
        tripIn(TripStatus.PLANNED);
        plansAre(LoadPlanDetailResponse.builder().id(32L).tripId(TRIP_ID).jobId(11L).candidateLabel("B").build());

        assertThat(draft("B").proposal().detail("VOLUME_PERCENT")).isNull();
    }
}
