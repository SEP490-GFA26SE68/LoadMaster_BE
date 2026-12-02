package fu.se184491.loadmaster_be.service.assistant.tool.action;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolCallLog;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolResults;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Công cụ soạn thẻ đề xuất đưa yêu cầu giao vào chuyến: chỉ đọc, theo công ty của người hỏi, đủ kiện đúng như
 * {@code assignRequirementToTrip}. Mọi ca đều kiểm không hàm ghi nào của ba dịch vụ bị gọi.
 */
class ProposeAssignToolTest {

    private static final long COMPANY = 3L;
    private static final String TRIP_CODE = "TRIP-2026-0914";
    private static final long TRIP_ID = 77L;
    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 11, 30, 17, 0);
    /** Điều phối viên trên ứng dụng khai {@code supports: ["proposal"]}: người duy nhất được dùng công cụ này. */
    private static final ToolScope DISPATCHER_WITH_CARDS = ToolScope.of(UserRole.DISPATCHER).withProposals();

    /** Như ObjectMapper của ứng dụng: không đặt gì về trường {@code null} nên mọi khoá đều ra, giá trị {@code null}. */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper trips = mock(TripLookupHelper.class);
    private final DeliveryRequirementService requirements = mock(DeliveryRequirementService.class);
    private final ProposeAssignTool tool = new ProposeAssignTool(currentUser, trips, requirements);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    private static AssistantTurn turn() {
        return turn(TRIP_CODE);
    }

    private static AssistantTurn turn(String currentTripCode) {
        return new AssistantTurn(DISPATCHER_WITH_CARDS, "vi", null, false, null, List.of(), null, currentTripCode,
                null);
    }

    /** Lượt đã đưa ký hiệu R1, R2… cho các yêu cầu có mã số này (như {@code list_delivery_requirements}). */
    private static AssistantTurn turnListing(Long... requirementIds) {
        AssistantTurn turn = turn();
        for (Long id : requirementIds) {
            turn.refFor(id, null);
        }
        return turn;
    }

    private static ToolContext context(AssistantTurn turn) {
        return new ToolContext(Map.of(AssistantTurn.CONTEXT_KEY, turn));
    }

    private Trip tripIn(TripStatus status) {
        Trip trip = Trip.builder().id(TRIP_ID).tripCode(TRIP_CODE).status(status).build();
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenReturn(trip);
        return trip;
    }

    /** Yêu cầu chờ xếp chuyến, nhận {@code received} / {@code expected} kiện. */
    private DeliveryRequirementResponse waiting(long id, String customer, int expected, Integer received) {
        DeliveryRequirementResponse row = DeliveryRequirementResponse.builder().id(id).customerName(customer)
                .destination("Kho " + customer).deadline(DEADLINE).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(expected).receivedPackageCount(received).build();
        when(requirements.getById(COMPANY, id)).thenReturn(row);
        return row;
    }

    private void stored(DeliveryRequirementResponse row) {
        when(requirements.getById(COMPANY, row.getId())).thenReturn(row);
    }

    private ProposeAssignTool.Result propose(AssistantTurn turn, String... refs) {
        return tool.propose(Arrays.asList(refs), null, context(turn));
    }

    /** Công cụ chỉ đọc: không hàm ghi nào của dịch vụ yêu cầu giao được gọi (chuyến chỉ có hàm tra). */
    private void assertNothingWasWritten() {
        verify(requirements, never()).create(any(), any(), any());
        verify(requirements, never()).update(any(), any(), any());
        verify(requirements, never()).delete(any(), any());
        verify(requirements, never()).updateCoordinates(any(), any(), any());
        verify(requirements, never()).markAssigned(any(), any());
        verify(requirements, never()).markInTrip(any(), any());
        verify(requirements, never()).extendDeadline(any(), any(), any(), any());
    }

    /**
     * Chặt hơn {@link #assertNothingWasWritten()}: dịch vụ yêu cầu giao chỉ bị hỏi đúng các lần {@code getById} đã
     * kể (mã nào xuất hiện mấy lần thì đọc bấy nhiêu lần) và không có lời gọi nào khác, kể cả hàm ghi thêm về sau.
     */
    private void assertOnlyRead(Long... requirementIds) {
        assertNothingWasWritten();
        List<Long> read = Arrays.asList(requirementIds);
        for (Long id : new LinkedHashSet<>(read)) {
            verify(requirements, times(Collections.frequency(read, id))).getById(COMPANY, id);
        }
        verifyNoMoreInteractions(requirements);
    }

    @Test
    void twoWaitingRequirementsWithAllPackagesMakeACardOfTwoLinesForADraftTrip() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        waiting(90418L, "Điện máy Xanh", 4, 4);
        AssistantTurn turn = turnListing(90417L, 90418L);

        ProposeAssignTool.Result result = propose(turn, "R1", "R2");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("PROPOSED", List.of()));
        // Mã thẻ là chuỗi ngẫu nhiên do máy chủ cấp: so phần còn lại bằng chính mã đó
        assertThat(turn.proposal().id()).matches(ActionProposal.ID_FORMAT);
        assertThat(turn.proposal()).isEqualTo(new ActionProposal(turn.proposal().id(),
                ActionProposal.ASSIGN_REQUIREMENTS, TRIP_ID, TRIP_CODE, null, false, List.of(
                new ActionProposal.Item(90417L, "Thế Giới Di Động", "Kho Thế Giới Di Động", DEADLINE, 12),
                new ActionProposal.Item(90418L, "Điện máy Xanh", "Kho Điện máy Xanh", DEADLINE, 4))));
        verify(trips).requireTrip(TRIP_CODE, COMPANY);
        assertOnlyRead(90417L, 90418L);
    }

    @Test
    void everyCardGetsItsOwnId() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn first = turnListing(90417L);
        AssistantTurn second = turnListing(90417L);

        propose(first, "R1");
        propose(second, "R1");

        assertThat(first.proposal().id()).isNotEqualTo(second.proposal().id());
    }

    /** Ký hiệu nạp từ thẻ gần nhất của hội thoại dùng được ngay, không cần đọc lại danh sách; mọi tra cứu vẫn theo công ty. */
    @Test
    void aRefSeededFromTheLastCardCanBeProposedAgainWithoutListingFirst() {
        tripIn(TripStatus.DRAFT);
        waiting(90418L, "Điện máy Xanh", 4, 4);
        AssistantTurn turn = turn();
        turn.seedRef("R1", 90417L, "Thế Giới Di Động", null);
        turn.seedRef("R2", 90418L, "Điện máy Xanh", "Kho Điện máy Xanh");

        ProposeAssignTool.Result result = propose(turn, "R2");

        assertThat(result.status()).isEqualTo("PROPOSED");
        assertThat(turn.proposal().items()).extracting(ActionProposal.Item::requirementId).containsExactly(90418L);
        assertOnlyRead(90418L);
    }

    /** Ký hiệu không phải của thẻ cuối hay của lượt này vẫn là lạ: không tra gì. */
    @Test
    void aRefThatIsNeitherOnTheLastCardNorIssuedThisTurnIsStillUnknown() {
        AssistantTurn turn = turn();
        turn.seedRef("R1", 90417L, "Thế Giới Di Động", null);

        ProposeAssignTool.Result result = propose(turn, "R1", "R2");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("UNKNOWN_REF", List.of()));
        assertThat(turn.proposal()).isNull();
        verifyNoInteractions(requirements, trips);
    }

    /** Yêu cầu trên thẻ cũ đã vào chuyến: ký hiệu còn dùng được nhưng yêu cầu không còn chờ nên bị bỏ qua, không soạn lại. */
    @Test
    void aSeededRequirementThatIsNoLongerPendingIsSkippedNotProposedAgain() {
        tripIn(TripStatus.DRAFT);
        stored(DeliveryRequirementResponse.builder().id(90417L).customerName("Thế Giới Di Động")
                .status(DeliveryRequirementStatus.ASSIGNED).tripId(12L).tripCode("TRIP-OLD")
                .expectedPackageCount(12).receivedPackageCount(12).build());
        AssistantTurn turn = turn();
        turn.seedRef("R1", 90417L, "Thế Giới Di Động", null);

        ProposeAssignTool.Result result = propose(turn, "R1");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("NOTHING_TO_ASSIGN",
                List.of(new ProposeAssignTool.Skipped("R1", "NOT_PENDING"))));
        assertThat(turn.proposal()).isNull();
    }

    /** Tên chuyến là thứ màn danh sách chuyến hiển thị ({@code Trip.tripName}); thẻ mang nó để người dùng nhận ra chuyến. */
    @Test
    void theCardCarriesTheNameOfTheTripNotJustItsCode() {
        tripIn(TripStatus.DRAFT).setTripName("Chuyến Bình Dương sáng 30/11");
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = turnListing(90417L);

        ProposeAssignTool.Result result = propose(turn, "R1");

        assertThat(turn.proposal().tripName()).isEqualTo("Chuyến Bình Dương sáng 30/11");
        assertThat(turn.proposal().tripCode()).isEqualTo(TRIP_CODE);
        // Mô hình không nhận tên chuyến: kết quả vẫn chỉ có trạng thái và ký hiệu bị bỏ qua
        assertThat(ToolResults.json(result)).isEqualTo("{\"status\":\"PROPOSED\"}");
    }

    /** Chuyến chưa đặt tên (hay chỉ có khoảng trắng): {@code tripName} là null nhưng JSON vẫn giữ khoá. */
    @Test
    void aTripWithoutAnyNameKeepsTheKeyAsNull() {
        for (String name : new String[]{null, "", "   "}) {
            tripIn(TripStatus.DRAFT).setTripName(name);
            waiting(90417L, "Thế Giới Di Động", 12, 12);
            AssistantTurn turn = turnListing(90417L);

            assertThat(propose(turn, "R1").status()).isEqualTo("PROPOSED");

            assertThat(turn.proposal().tripName()).as("tên %s", name == null ? "null" : "'" + name + "'").isNull();
            JsonNode card = JSON.readTree(JSON.writeValueAsString(turn.proposal()));
            assertThat(card.has("tripName")).isTrue();
            assertThat(card.get("tripName").isNull()).isTrue();
            assertThat(card.get("tripCode").asString()).isEqualTo(TRIP_CODE);
        }
    }

    @Test
    void aPlannedTripGoesBackToDraftWhenConfirmed() {
        tripIn(TripStatus.PLANNED);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = turnListing(90417L);

        assertThat(propose(turn, "R1").status()).isEqualTo("PROPOSED");

        assertThat(turn.proposal().backToDraft()).isTrue();
        assertThat(turn.proposal().tripCode()).isEqualTo(TRIP_CODE);
        assertOnlyRead(90417L);
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"LOADING", "IN_TRANSIT", "DELIVERED", "CANCELLED"})
    void aTripPastPlanningCannotTakeMoreRequirementsAndNothingAboutThemIsRead(TripStatus status) {
        tripIn(status);
        AssistantTurn turn = turnListing(90417L);

        ProposeAssignTool.Result result = propose(turn, "R1");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("TRIP_NOT_EDITABLE", List.of()));
        assertThat(turn.proposal()).isNull();
        verifyNoInteractions(requirements);
    }

    @Test
    void aTripOfAnotherCompanyIsNotFoundAndLooksTheSameAsAMissingOne() {
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));
        AssistantTurn turn = turnListing(90417L);

        ProposeAssignTool.Result result = propose(turn, "R1");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("TRIP_NOT_FOUND", List.of()));
        assertThat(turn.proposal()).isNull();
        verify(trips).requireTrip(TRIP_CODE, COMPANY);
        verifyNoInteractions(requirements);
    }

    @Test
    void noTripCodeAndNoTripOnTheScreenIsTripNotFound() {
        when(trips.requireTrip(null, COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));
        AssistantTurn turn = turn(null);
        turn.refFor(90417L, null);

        assertThat(tool.propose(List.of("R1"), null, context(turn)).status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(tool.propose(List.of("R1"), "  ", context(turn)).status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(turn.proposal()).isNull();
        verifyNoInteractions(requirements);
    }

    @Test
    void anEmptyTripCodeMeansTheTripOnTheScreenAndACodeFromTheModelWinsOverIt() {
        tripIn(TripStatus.DRAFT);
        Trip other = Trip.builder().id(88L).tripCode("TRIP-2026-0001").status(TripStatus.PLANNED).build();
        when(trips.requireTrip("TRIP-2026-0001", COMPANY)).thenReturn(other);
        waiting(90417L, "Thế Giới Di Động", 12, 12);

        AssistantTurn onScreen = turnListing(90417L);
        assertThat(tool.propose(List.of("R1"), "  ", context(onScreen)).status()).isEqualTo("PROPOSED");
        assertThat(onScreen.proposal().tripCode()).isEqualTo(TRIP_CODE);

        AssistantTurn named = turnListing(90417L);
        assertThat(tool.propose(List.of("R1"), " TRIP-2026-0001 ", context(named)).status()).isEqualTo("PROPOSED");
        assertThat(named.proposal().tripId()).isEqualTo(88L);
        assertThat(named.proposal().backToDraft()).isTrue();
        assertOnlyRead(90417L, 90417L);
    }

    /** Mã chuyến do mô hình đưa phải đúng dạng TRIP-…: sai dạng là không có chuyến, không tra gì và không lùi về chuyến đang xem. */
    @Test
    void aTripCodeThatIsNotShapedLikeOneIsTripNotFoundWithoutAnyLookup() {
        AssistantTurn turn = turnListing(90417L);

        for (String bad : List.of("3", "42", "TRIP", "TRIP-", "trip", "2026-0914", "TRIP 2026", "TRIP-2026-0914;DROP",
                "../TRIP-1", "TRIP-" + "A".repeat(41))) {
            assertThat(tool.propose(List.of("R1"), bad, context(turn)).status()).as(bad).isEqualTo("TRIP_NOT_FOUND");
        }

        assertThat(turn.proposal()).isNull();
        verifyNoInteractions(currentUser, trips, requirements);
    }

    @Test
    void aTripCodeIsStrippedAndUpperCasedBeforeTheLookup() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = turnListing(90417L);

        ProposeAssignTool.Result result = tool.propose(List.of("R1"), "  trip-2026-0914 ", context(turn));

        assertThat(result.status()).isEqualTo("PROPOSED");
        assertThat(turn.proposal().tripCode()).isEqualTo(TRIP_CODE);
        verify(trips).requireTrip(TRIP_CODE, COMPANY);
        verifyNoMoreInteractions(trips);
    }

    @Test
    void anUnknownRefStillComesBeforeABadTripCode() {
        AssistantTurn turn = turnListing(90417L);

        assertThat(tool.propose(List.of("R9"), "3", context(turn)).status()).isEqualTo("UNKNOWN_REF");
        verifyNoInteractions(currentUser, trips, requirements);
    }

    /** Vào chuyến là số kiện đã nhận, nên dòng thẻ mang số đó (dự kiến chỉ để so đủ hay thiếu). */
    @Test
    void aLineCarriesTheReceivedPackageCountBecauseThatIsWhatGoesIntoTheTrip() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Nhận nhiều hơn dự kiến", 4, 6);
        waiting(90418L, "Nhận đúng dự kiến", 4, 4);
        AssistantTurn turn = turnListing(90417L, 90418L);

        assertThat(propose(turn, "R1", "R2").status()).isEqualTo("PROPOSED");

        assertThat(turn.proposal().items()).extracting(ActionProposal.Item::requirementId, ActionProposal.Item::packages)
                .containsExactly(tuple(90417L, 6), tuple(90418L, 4));
    }

    /** Tên khách, điểm đến hay hạn vắng thì dòng vẫn ra và JSON giữ khoá với giá trị null: kiểu của web là {@code string | null}. */
    @Test
    void aLineWithoutCustomerNameDestinationOrDeadlineKeepsTheKeysAsNull() {
        tripIn(TripStatus.DRAFT);
        stored(DeliveryRequirementResponse.builder().id(90417L).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(2).receivedPackageCount(2).build());
        AssistantTurn turn = turnListing(90417L);

        assertThat(propose(turn, "R1").status()).isEqualTo("PROPOSED");

        JsonNode line = JSON.readTree(JSON.writeValueAsString(turn.proposal())).get("items").get(0);
        assertThat(line.get("requirementId").asLong()).isEqualTo(90417L);
        for (String key : List.of("customerName", "destination", "deadline")) {
            assertThat(line.has(key)).as("khoá %s có mặt", key).isTrue();
            assertThat(line.get(key).isNull()).as("khoá %s là null", key).isTrue();
        }
        assertThat(line.get("packages").asInt()).isEqualTo(2);
    }

    @Test
    void oneAlreadyInATripOneWithThreeOfFivePackagesAndOneCompleteMakeAOneLineCard() {
        tripIn(TripStatus.DRAFT);
        stored(DeliveryRequirementResponse.builder().id(90417L).customerName("Đã có chuyến")
                .status(DeliveryRequirementStatus.ASSIGNED).tripId(12L).tripCode("TRIP-OLD")
                .expectedPackageCount(2).receivedPackageCount(2).build());
        waiting(90418L, "Nhận thiếu", 5, 3);
        waiting(90419L, "Đủ kiện", 6, 6);
        AssistantTurn turn = turnListing(90417L, 90418L, 90419L);

        ProposeAssignTool.Result result = propose(turn, "R1", "R2", "R3");

        assertThat(result.status()).isEqualTo("PROPOSED");
        assertThat(result.skipped()).containsExactly(new ProposeAssignTool.Skipped("R1", "NOT_PENDING"),
                new ProposeAssignTool.Skipped("R2", "PACKAGES_INCOMPLETE"));
        assertThat(turn.proposal().items()).extracting(ActionProposal.Item::requirementId).containsExactly(90419L);
        assertOnlyRead(90417L, 90418L, 90419L);
    }

    @Test
    void aWaitingRequirementThatAlreadyHasATripIsNotPendingWhateverItsStatusSays() {
        tripIn(TripStatus.DRAFT);
        stored(DeliveryRequirementResponse.builder().id(90417L).status(DeliveryRequirementStatus.PENDING)
                .tripId(12L).expectedPackageCount(2).receivedPackageCount(2).build());
        AssistantTurn turn = turnListing(90417L);

        ProposeAssignTool.Result result = propose(turn, "R1");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("NOTHING_TO_ASSIGN",
                List.of(new ProposeAssignTool.Skipped("R1", "NOT_PENDING"))));
    }

    @Test
    void nothingEligibleIsNothingToAssignWithTheReasonsAndNoCard() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Nhận thiếu", 5, 3);
        stored(DeliveryRequirementResponse.builder().id(90418L).status(DeliveryRequirementStatus.IN_TRIP)
                .expectedPackageCount(2).receivedPackageCount(2).build());
        AssistantTurn turn = turnListing(90417L, 90418L);

        ProposeAssignTool.Result result = propose(turn, "R1", "R2");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("NOTHING_TO_ASSIGN", List.of(
                new ProposeAssignTool.Skipped("R1", "PACKAGES_INCOMPLETE"),
                new ProposeAssignTool.Skipped("R2", "NOT_PENDING"))));
        assertThat(turn.proposal()).isNull();
        assertOnlyRead(90417L, 90418L);
    }

    @Test
    void anEmptyOrMissingListIsNothingToAssign() {
        tripIn(TripStatus.DRAFT);
        AssistantTurn turn = turnListing(90417L);

        assertThat(tool.propose(List.of(), null, context(turn)).status()).isEqualTo("NOTHING_TO_ASSIGN");
        assertThat(tool.propose(null, null, context(turn)).status()).isEqualTo("NOTHING_TO_ASSIGN");
        assertThat(turn.proposal()).isNull();
        verifyNoInteractions(requirements);
    }

    /** Đủ kiện là {@code expected >= 1} và {@code received >= expected}, như bước 5 của {@code assignRequirementToTrip}. */
    @Test
    void completeMeansAtLeastOneExpectedPackageAndNoFewerReceived() {
        tripIn(TripStatus.DRAFT);
        waiting(1L, "Đúng đủ", 4, 4);
        waiting(2L, "Nhiều hơn dự kiến", 4, 6);
        waiting(3L, "Thiếu một", 4, 3);
        waiting(4L, "Chưa nhận kiện nào", 4, 0);
        waiting(5L, "Không khai kiện nhận", 4, null);
        stored(DeliveryRequirementResponse.builder().id(6L).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(0).receivedPackageCount(0).build());
        stored(DeliveryRequirementResponse.builder().id(7L).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(null).receivedPackageCount(3).build());
        AssistantTurn turn = turnListing(1L, 2L, 3L, 4L, 5L);

        ProposeAssignTool.Result result = propose(turn, "R1", "R2", "R3", "R4", "R5");
        AssistantTurn rest = turnListing(6L, 7L);
        ProposeAssignTool.Result noPackagesExpected = propose(rest, "R1", "R2");

        assertThat(turn.proposal().items()).extracting(ActionProposal.Item::requirementId).containsExactly(1L, 2L);
        assertThat(result.skipped()).extracting(ProposeAssignTool.Skipped::ref).containsExactly("R3", "R4", "R5");
        assertThat(result.skipped()).extracting(ProposeAssignTool.Skipped::reason)
                .containsOnly("PACKAGES_INCOMPLETE");
        assertThat(noPackagesExpected.status()).isEqualTo("NOTHING_TO_ASSIGN");
        assertThat(noPackagesExpected.skipped()).extracting(ProposeAssignTool.Skipped::reason)
                .containsOnly("PACKAGES_INCOMPLETE");
    }

    @Test
    void aRequirementTheCompanyDoesNotHaveIsSkippedLikeOneThatIsNotPending() {
        tripIn(TripStatus.DRAFT);
        when(requirements.getById(COMPANY, 90417L)).thenThrow(new AppException(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
        waiting(90418L, "Đủ kiện", 6, 6);
        AssistantTurn turn = turnListing(90417L, 90418L);

        ProposeAssignTool.Result result = propose(turn, "R1", "R2");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("PROPOSED",
                List.of(new ProposeAssignTool.Skipped("R1", "NOT_PENDING"))));
        assertThat(turn.proposal().items()).extracting(ActionProposal.Item::requirementId).containsExactly(90418L);
        assertOnlyRead(90417L, 90418L);
    }

    @Test
    void aRefThatThisTurnNeverGaveIsUnknownAndNothingIsRead() {
        AssistantTurn turn = turnListing(90417L);

        assertThat(propose(turn, "R1", "R9")).isEqualTo(new ProposeAssignTool.Result("UNKNOWN_REF", List.of()));
        assertThat(propose(turn, "90417").status()).isEqualTo("UNKNOWN_REF");
        assertThat(propose(turn, "", "R1").status()).isEqualTo("UNKNOWN_REF");
        assertThat(tool.propose(Arrays.asList("R1", null), null, context(turn)).status())
                .isEqualTo("UNKNOWN_REF");
        assertThat(turn.proposal()).isNull();
        verifyNoInteractions(currentUser, trips, requirements);
    }

    @Test
    void sixRefsAreTooMany() {
        AssistantTurn turn = turnListing(1L, 2L, 3L, 4L, 5L, 6L);

        ProposeAssignTool.Result result = propose(turn, "R1", "R2", "R3", "R4", "R5", "R6");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("TOO_MANY", List.of()));
        assertThat(turn.proposal()).isNull();
        verifyNoInteractions(currentUser, trips, requirements);
    }

    @Test
    void tooManyComesBeforeUnknownRefAndUnknownRefBeforeTheTrip() {
        AssistantTurn turn = turnListing(1L);

        assertThat(propose(turn, "R1", "R2", "R3", "R4", "R5", "R6").status()).isEqualTo("TOO_MANY");
        assertThat(propose(turn, "R1", "R9").status()).isEqualTo("UNKNOWN_REF");
        verifyNoInteractions(currentUser, trips, requirements);
    }

    @Test
    void refsAreMatchedIgnoringCaseAndSpacesAndDuplicatesCountOnce() {
        tripIn(TripStatus.DRAFT);
        waiting(1L, "Một", 2, 2);
        waiting(2L, "Hai", 2, 2);
        waiting(3L, "Ba", 2, 2);
        waiting(4L, "Bốn", 2, 2);
        waiting(5L, "Năm", 2, 2);
        AssistantTurn turn = turnListing(1L, 2L, 3L, 4L, 5L);

        ProposeAssignTool.Result result = propose(turn, " r1 ", "R1", "r2", "R3", "R4", "r5", "R5 ", "R2");

        assertThat(result).isEqualTo(new ProposeAssignTool.Result("PROPOSED", List.of()));
        assertThat(turn.proposal().items()).extracting(ActionProposal.Item::requirementId)
                .containsExactly(1L, 2L, 3L, 4L, 5L);
        // Ký hiệu trùng chỉ đọc một lần
        assertOnlyRead(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    void theSecondCallInATurnIsRefusedAndTheFirstCardStays() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        waiting(90418L, "Điện máy Xanh", 4, 4);
        AssistantTurn turn = turnListing(90417L, 90418L);
        propose(turn, "R1");
        ActionProposal first = turn.proposal();

        ProposeAssignTool.Result second = propose(turn, "R2");

        assertThat(second).isEqualTo(new ProposeAssignTool.Result("LIMIT_REACHED", List.of()));
        assertThat(turn.proposal()).isSameAs(first);
        assertThat(first.items()).extracting(ActionProposal.Item::requirementId).containsExactly(90417L);
        // Lần hai không đọc gì thêm: một lần tra chuyến, một lần đọc yêu cầu
        verify(trips, times(1)).requireTrip(anyString(), anyLong());
        assertOnlyRead(90417L);
    }

    /**
     * Thẻ của lượt đã có thì lần gọi sau trả LIMIT_REACHED trước mọi kết quả khác, dù đối số lẽ ra cho TOO_MANY,
     * UNKNOWN_REF, TRIP_NOT_FOUND, TRIP_NOT_EDITABLE hay NOTHING_TO_ASSIGN: không đọc thêm gì, thẻ đầu giữ nguyên.
     */
    @Test
    void limitReachedOutranksEveryOtherAnswerOfASecondCall() {
        tripIn(TripStatus.DRAFT);
        when(trips.requireTrip("TRIP-GONE", COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));
        when(trips.requireTrip("TRIP-LOADING", COMPANY))
                .thenReturn(Trip.builder().id(88L).tripCode("TRIP-LOADING").status(TripStatus.LOADING).build());
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = turnListing(90417L, 2L, 3L, 4L, 5L, 6L);
        propose(turn, "R1");
        ActionProposal first = turn.proposal();
        assertThat(first).isNotNull();

        assertThat(propose(turn, "R1", "R2", "R3", "R4", "R5", "R6").status()).as("TOO_MANY")
                .isEqualTo("LIMIT_REACHED");
        assertThat(propose(turn, "R1", "R9").status()).as("UNKNOWN_REF").isEqualTo("LIMIT_REACHED");
        assertThat(tool.propose(List.of("R2"), "TRIP-GONE", context(turn)).status()).as("TRIP_NOT_FOUND")
                .isEqualTo("LIMIT_REACHED");
        assertThat(tool.propose(List.of("R2"), "TRIP-LOADING", context(turn)).status()).as("TRIP_NOT_EDITABLE")
                .isEqualTo("LIMIT_REACHED");
        assertThat(tool.propose(null, null, context(turn)).status()).as("NOTHING_TO_ASSIGN")
                .isEqualTo("LIMIT_REACHED");
        assertThat(ToolResults.json(propose(turn, "R9"))).isEqualTo("{\"status\":\"LIMIT_REACHED\"}");

        assertThat(turn.proposal()).isSameAs(first);
        // Chỉ lần gọi đầu đọc: một lần tra chuyến TRIP_CODE, một lần đọc yêu cầu 90417; không lần nào tra TRIP-GONE hay
        // TRIP-LOADING, không đọc yêu cầu nào khác
        verify(trips, times(1)).requireTrip(TRIP_CODE, COMPANY);
        verifyNoMoreInteractions(trips);
        verify(currentUser, times(1)).getCurrentCompanyId();
        assertOnlyRead(90417L);
    }

    @Test
    void aCallThatPreparedNoCardDoesNotUseUpTheTurnsOneCard() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Nhận thiếu", 5, 3);
        waiting(90418L, "Đủ kiện", 6, 6);
        AssistantTurn turn = turnListing(90417L, 90418L);

        assertThat(propose(turn, "R1").status()).isEqualTo("NOTHING_TO_ASSIGN");
        assertThat(propose(turn, "R2").status()).isEqualTo("PROPOSED");
        assertThat(propose(turn, "R2").status()).isEqualTo("LIMIT_REACHED");
    }

    @Test
    void theAnswerTheModelGetsCarriesStatusAndSkippedRefsButNoIds() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        waiting(90418L, "Nhận thiếu", 5, 3);
        AssistantTurn turn = turnListing(90417L, 90418L);

        String json = ToolResults.json(propose(turn, "R1", "R2"));

        assertThat(json).isEqualTo("{\"status\":\"PROPOSED\",\"skipped\":[{\"ref\":\"R2\",\"reason\":\"PACKAGES_INCOMPLETE\"}]}");
        assertThat(ToolResults.json(propose(turnListing(90417L), "R1", "R9")))
                .isEqualTo("{\"status\":\"UNKNOWN_REF\"}");
        assertThat(json).doesNotContain("90417").doesNotContain("77").doesNotContain(TRIP_CODE);
    }

    @Test
    void onlyDispatchersGetItAndOnlyOnClientsThatDrawCards() {
        assertThat(tool.roles()).containsExactly(UserRole.DISPATCHER);
        assertThat(tool.guest()).isFalse();
        assertThat(tool.needsProposal()).isTrue();

        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool),
                mock(AssistantToolCallRepository.class), Clock.systemUTC());

        assertThat(names(registry, DISPATCHER_WITH_CARDS)).containsExactly("propose_assign_requirements");
        assertThat(names(registry, ToolScope.of(UserRole.DISPATCHER))).isEmpty();
        assertThat(names(registry, ToolScope.of(UserRole.DISPATCHER).withOpenPages())).isEmpty();
        for (UserRole role : Set.of(UserRole.MANAGER, UserRole.DRIVER, UserRole.WAREHOUSE_WORKER, UserRole.ADMIN,
                UserRole.SYSTEM_ADMIN)) {
            assertThat(names(registry, ToolScope.of(role).withProposals())).as(role.name()).isEmpty();
        }
        assertThat(names(registry, ToolScope.ofGuest().withProposals())).isEmpty();
    }

    @Test
    void theModelSeesTheDescriptionAndOnlyRefsAndTheTripCodeNeverAnId() {
        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool),
                mock(AssistantToolCallRepository.class), Clock.systemUTC());

        ToolCallback callback = registry.toolsFor(DISPATCHER_WITH_CARDS, new ToolCallLog()).getFirst();

        assertThat(callback.getToolDefinition().name()).isEqualTo("propose_assign_requirements");
        assertThat(callback.getToolDefinition().description()).isEqualTo(
                "Soạn một thẻ đề xuất đưa yêu cầu giao vào chuyến; không ghi gì. Người dùng tự kiểm thẻ và bấm Xác nhận. "
                        + "refs lấy từ list_delivery_requirements (status PENDING) trong lượt này, hoặc từ dòng \"Yêu cầu "
                        + "trên thẻ\" của thẻ gần nhất trong ngữ cảnh, tối đa 5. Chuyến bỏ "
                        + "trống là chuyến đang xem. PROPOSED: thẻ đã soạn; skipped là các yêu cầu không đưa vào được "
                        + "(NOT_PENDING không còn chờ, PACKAGES_INCOMPLETE chưa nhận đủ kiện). TOO_MANY: quá 5, gọi lại "
                        + "với 5 yêu cầu có hạn gần nhất và nói còn bao nhiêu yêu cầu chưa vào thẻ. NOTHING_TO_ASSIGN: "
                        + "không yêu cầu nào đưa vào được, lý do ở skipped. TRIP_NOT_EDITABLE: chuyến không còn ở Nháp "
                        + "hay Đã lập kế hoạch. TRIP_NOT_FOUND, UNKNOWN_REF: không có thẻ. LIMIT_REACHED: lượt này đã có "
                        + "một thẻ và thẻ đó vẫn còn; yêu cầu còn lại để lượt sau.");
        String schema = callback.getToolDefinition().inputSchema();
        // Ký hiệu có thể lấy từ thẻ gần nhất trong ngữ cảnh (trí nhớ), không chỉ từ lần đọc danh sách trong lượt này
        assertThat(schema).contains("\"refs\"").contains("\"tripCode\"").contains("Yêu cầu trên thẻ")
                .doesNotContain("requirementId").doesNotContain("tripId").doesNotContain("ToolContext")
                .doesNotContain("\"context\"");
        assertThat(callback.getToolDefinition().description()).doesNotContain("requirementId");
    }

    @Test
    void calledThroughTheRegistryTheArgumentsAreBoundAndLoggedAndTheResultHasNoIds() {
        tripIn(TripStatus.PLANNED);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        waiting(90418L, "Nhận thiếu", 5, 3);
        AssistantTurn turn = turnListing(90417L, 90418L);
        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool),
                mock(AssistantToolCallRepository.class), Clock.systemUTC());
        ToolCallLog log = new ToolCallLog();
        ToolCallback callback = registry.toolsFor(turn, log).getFirst();

        String result = callback.call("{\"refs\":[\"R1\",\"r2\"],\"tripCode\":\"" + TRIP_CODE + "\"}");

        assertThat(result).isEqualTo("{\"status\":\"PROPOSED\",\"skipped\":[{\"ref\":\"R2\",\"reason\":\"PACKAGES_INCOMPLETE\"}]}");
        assertThat(turn.proposal().backToDraft()).isTrue();
        assertThat(log.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.toolName()).isEqualTo("propose_assign_requirements");
            assertThat(entry.arguments()).isEqualTo(Map.of("refs", List.of("R1", "r2"), "tripCode", TRIP_CODE));
            assertThat(entry.ok()).isTrue();
        });
        verify(trips).requireTrip(TRIP_CODE, COMPANY);
        verifyNoMoreInteractions(trips);
        assertOnlyRead(90417L, 90418L);
    }

    // ---- nextSteps: tên loại thẻ của kế hoạch nhiều bước, chỉ khi ứng dụng vẽ được thẻ điều phối ----

    private static AssistantTurn cardsTurnListing(Long requirementId) {
        AssistantTurn turn = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withCards(), "vi", null, false, null,
                List.of(), null, TRIP_CODE, null);
        turn.refFor(requirementId, null);
        return turn;
    }

    @Test
    void nextStepsAreKeptAsCardTypeNamesWithoutThisCardsOwnTypeWhenTheAppDrawsDispatchCards() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = cardsTurnListing(90417L);

        ProposeAssignTool.Result result = tool.propose(List.of("R1"), null,
                Arrays.asList("optimize_route", "TẠO FILE", "ASSIGN_REQUIREMENTS", "OPTIMIZE_ROUTE", "approve_route"),
                context(turn));

        assertThat(result.status()).isEqualTo("PROPOSED");
        assertThat(turn.proposal().nextSteps()).containsExactly("OPTIMIZE_ROUTE", "APPROVE_ROUTE");
        assertThat(ToolResults.json(result)).doesNotContain("OPTIMIZE_ROUTE");
    }

    @Test
    void nextStepsDoNotGoIntoTheCardWhenTheAppOnlyDrawsProposalCards() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = turnListing(90417L);

        tool.propose(List.of("R1"), null, List.of("OPTIMIZE_ROUTE"), context(turn));

        assertThat(turn.proposal().nextSteps()).isEmpty();
    }

    @Test
    void noNextStepsLeavesTheListEmptyAndTheOldCallStillWorks() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = cardsTurnListing(90417L);

        tool.propose(List.of("R1"), null, context(turn));

        assertThat(turn.proposal().nextSteps()).isEmpty();
    }

    // ---- Hai bản của công cụ: ứng dụng không có proposal_v2 thấy đúng bản cũ (không nextSteps), có thì thấy bản có nextSteps ----

    private static final ToolScope PROPOSAL_ONLY = ToolScope.of(UserRole.DISPATCHER).withProposals();
    private static final ToolScope PROPOSAL_V2 = ToolScope.of(UserRole.DISPATCHER).withCards();

    private AssistantToolRegistry bothVariants() {
        return new AssistantToolRegistry(List.of(tool, new ProposeAssignWithStepsTool(tool)),
                mock(AssistantToolCallRepository.class), Clock.systemUTC());
    }

    private static List<String> propertiesOf(ToolCallback callback) {
        List<String> keys = new ArrayList<>();
        JSON.readTree(callback.getToolDefinition().inputSchema()).get("properties").properties()
                .forEach(entry -> keys.add(entry.getKey()));
        return keys;
    }

    private static List<String> requiredOf(ToolCallback callback) {
        List<String> required = new ArrayList<>();
        JSON.readTree(callback.getToolDefinition().inputSchema()).get("required")
                .forEach(node -> required.add(node.asString()));
        return required;
    }

    @Test
    void theCardsVariantIsADispatcherToolOnlyForAppsThatDrawDispatchCards() {
        ProposeAssignWithStepsTool withSteps = new ProposeAssignWithStepsTool(tool);

        assertThat(withSteps.roles()).containsExactly(UserRole.DISPATCHER);
        assertThat(withSteps.guest()).isFalse();
        assertThat(withSteps.needsCards()).isTrue();
        assertThat(tool.needsCards()).isFalse();
        assertThat(tool.needsProposal()).isTrue();
    }

    @Test
    void anAppWithoutProposalV2SeesExactlyTheOldToolDefinitionWithNoNextSteps() {
        List<ToolCallback> tools = bothVariants().toolsFor(PROPOSAL_ONLY, new ToolCallLog());

        assertThat(tools).hasSize(1);
        ToolCallback callback = tools.getFirst();
        assertThat(callback.getToolDefinition().name()).isEqualTo("propose_assign_requirements");
        assertThat(propertiesOf(callback)).containsExactly("refs", "tripCode");
        assertThat(requiredOf(callback)).containsExactly("refs");
        assertThat(callback.getToolDefinition().inputSchema()).doesNotContain("nextSteps")
                .doesNotContain("OPTIMIZE_ROUTE");
        assertThat(callback.getToolDefinition().description()).startsWith("Soạn một thẻ đề xuất đưa yêu cầu giao vào chuyến; "
                        + "không ghi gì.")
                .endsWith("yêu cầu còn lại để lượt sau.").doesNotContain("nextSteps");
    }

    @Test
    void anAppWithProposalV2SeesTheSameToolWithAnOptionalNextStepsListAndTheSameDescription() {
        AssistantToolRegistry registry = bothVariants();
        ToolCallback older = registry.toolsFor(PROPOSAL_ONLY, new ToolCallLog()).getFirst();

        List<ToolCallback> tools = registry.toolsFor(PROPOSAL_V2, new ToolCallLog());

        assertThat(tools).hasSize(1);
        ToolCallback callback = tools.getFirst();
        assertThat(callback.getToolDefinition().name()).isEqualTo("propose_assign_requirements");
        assertThat(propertiesOf(callback)).containsExactly("refs", "tripCode", "nextSteps");
        assertThat(requiredOf(callback)).containsExactly("refs");
        assertThat(callback.getToolDefinition().description()).isEqualTo(older.getToolDefinition().description());
        assertThat(callback.getToolDefinition().inputSchema()).doesNotContain("ToolContext").doesNotContain("\"context\"");
        assertThat(names(registry, ToolScope.of(UserRole.DISPATCHER))).isEmpty();
        assertThat(names(registry, ToolScope.of(UserRole.MANAGER).withCards())).isEmpty();
    }

    @Test
    void calledThroughTheRegistryAnAppWithProposalV2SendsNextStepsIntoTheCard() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = cardsTurnListing(90417L);
        ToolCallLog log = new ToolCallLog();
        ToolCallback callback = bothVariants().toolsFor(turn, log).getFirst();

        String result = callback.call("{\"refs\":[\"R1\"],\"tripCode\":\"" + TRIP_CODE
                + "\",\"nextSteps\":[\"optimize_route\",\"APPROVE_ROUTE\"]}");

        assertThat(result).isEqualTo("{\"status\":\"PROPOSED\"}");
        assertThat(turn.proposal().nextSteps()).containsExactly("OPTIMIZE_ROUTE", "APPROVE_ROUTE");
        assertThat(log.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.toolName()).isEqualTo("propose_assign_requirements");
            assertThat(entry.ok()).isTrue();
        });
    }

    @Test
    void calledThroughTheRegistryAnAppWithoutProposalV2GetsACardWithNoNextSteps() {
        tripIn(TripStatus.DRAFT);
        waiting(90417L, "Thế Giới Di Động", 12, 12);
        AssistantTurn turn = turnListing(90417L);
        ToolCallback callback = bothVariants().toolsFor(turn, new ToolCallLog()).getFirst();

        String result = callback.call("{\"refs\":[\"R1\"],\"tripCode\":\"" + TRIP_CODE + "\"}");

        assertThat(result).isEqualTo("{\"status\":\"PROPOSED\"}");
        assertThat(turn.proposal().nextSteps()).isEmpty();
    }

    private static List<String> names(AssistantToolRegistry registry, ToolScope scope) {
        return registry.toolsFor(scope, new ToolCallLog()).stream().map(tool -> tool.getToolDefinition().name())
                .toList();
    }
}
