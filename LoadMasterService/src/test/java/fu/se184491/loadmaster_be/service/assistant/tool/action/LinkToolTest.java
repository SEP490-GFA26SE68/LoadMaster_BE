package fu.se184491.loadmaster_be.service.assistant.tool.action;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.output.LinkTarget;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolCallLog;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Hai công cụ liên kết: gắn liên kết dưới câu trả lời và mở màn, theo quyền của người hỏi và màn họ đang ở. */
class LinkToolTest {

    private static final ToolScope PLANNER_USER = ToolScope.of(UserRole.DISPATCHER);
    private static final LinkTarget PLANNER = LinkTarget.PLANNER;
    private static final LinkTarget TRIPS = LinkTarget.TRIPS;
    private static final LinkTarget FLEET = LinkTarget.FLEET;

    private static final long COMPANY = 3L;

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper trips = mock(TripLookupHelper.class);
    private final LinkTool tool = new LinkTool(currentUser, trips);
    private final OpenPageTool openTool = new OpenPageTool(tool);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    /** Chuyến {@code code} có thật trong công ty của người hỏi. */
    private void tripExists(String code) {
        when(trips.requireTrip(code, COMPANY)).thenReturn(Trip.builder().tripCode(code).build());
    }

    /** Không có chuyến mang mã {@code code} (hay có nhưng của công ty khác: bộ tra thật cũng ném lỗi này). */
    private void tripMissing(String code) {
        when(trips.requireTrip(code, COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));
    }

    private static AssistantTurn turnAt(String path, String currentTripCode) {
        return turn(PLANNER_USER, path, currentTripCode);
    }

    private static AssistantTurn turn(ToolScope scope, String path, String currentTripCode) {
        return new AssistantTurn(scope, "vi", null, false, null, List.of(), null, currentTripCode, path);
    }

    private static AssistantTurn turnWithOpenPages(ToolScope scope, String path, String currentTripCode) {
        return turn(scope.withOpenPages(), path, currentTripCode);
    }

    private static ToolContext context(AssistantTurn turn) {
        return new ToolContext(Map.of(AssistantTurn.CONTEXT_KEY, turn));
    }

    private LinkTool.Result suggest(AssistantTurn turn, LinkTarget target, String tripCode) {
        return tool.suggestLink(target, tripCode, context(turn));
    }

    private LinkTool.Result open(AssistantTurn turn, LinkTarget target, String tripCode) {
        return openTool.openPage(target, tripCode, context(turn));
    }

    @Test
    void missingTripCodeMeansTheTripOnScreen() {
        AssistantTurn turn = turnAt("/chuyen/TRIP-1/toi-uu", "TRIP-1");

        assertThat(suggest(turn, PLANNER, null).status()).isEqualTo("ADDED");

        assertThat(turn.links())
                .containsExactly(new AssistantLink("Phương án xếp hàng chuyến TRIP-1", "/chuyen/TRIP-1/phuong-an"));
    }

    @Test
    void blankTripCodeMeansTheTripOnScreenToo() {
        for (String blank : new String[]{"", "   "}) {
            AssistantTurn turn = turnAt("/chuyen/TRIP-1/toi-uu", "TRIP-1");

            assertThat(suggest(turn, PLANNER, blank).status()).as("suggest '" + blank + "'").isEqualTo("ADDED");
            assertThat(open(turn, PLANNER, blank).status()).as("open '" + blank + "'").isEqualTo("OPENING");
            assertThat(turn.navigate()).isEqualTo(
                    new AssistantLink("Phương án xếp hàng chuyến TRIP-1", "/chuyen/TRIP-1/phuong-an"));
        }
    }

    @Test
    void aTripCodeFromTheModelWinsOverTheOneOnScreen() {
        AssistantTurn turn = turnAt("/chuyen/TRIP-1/toi-uu", "TRIP-1");

        tripExists("TRIP-2");
        assertThat(suggest(turn, PLANNER, "TRIP-2").status()).isEqualTo("ADDED");

        assertThat(turn.links())
                .containsExactly(new AssistantLink("Phương án xếp hàng chuyến TRIP-2", "/chuyen/TRIP-2/phuong-an"));
    }


    /** Mã mô hình nêu khác chuyến đang xem phải là chuyến có thật của công ty người hỏi; cả hai công cụ cùng một luật. */
    @Test
    void aNamedTripOfTheCallersCompanyIsLookedUpInThatCompanyAndLinked() {
        tripExists("TRIP-2");
        AssistantTurn suggested = turnAt("/chuyen", "TRIP-1");
        AssistantTurn opened = turnWithOpenPages(PLANNER_USER, "/chuyen", "TRIP-1");

        assertThat(suggest(suggested, PLANNER, "TRIP-2").status()).isEqualTo("ADDED");
        assertThat(open(opened, PLANNER, "TRIP-2")).isEqualTo(
                new LinkTool.Result("OPENING", "Phương án xếp hàng chuyến TRIP-2"));

        assertThat(suggested.links()).extracting(AssistantLink::to).containsExactly("/chuyen/TRIP-2/phuong-an");
        assertThat(opened.navigate().to()).isEqualTo("/chuyen/TRIP-2/phuong-an");
        verify(trips, times(2)).requireTrip("TRIP-2", COMPANY);
        verifyNoMoreInteractions(trips);
    }

    @Test
    void aTripCodeOfAnotherCompanyOrOfNoTripIsNotAvailableForBothTools() {
        // TRIP-9 có, nhưng ở công ty khác: tra theo công ty người hỏi thì như không có
        when(trips.requireTrip("TRIP-9", COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));
        when(trips.requireTrip("TRIP-9", COMPANY + 1)).thenReturn(Trip.builder().tripCode("TRIP-9").build());
        tripMissing("TRIP-GOO-2026");
        for (String code : List.of("TRIP-9", "TRIP-GOO-2026")) {
            AssistantTurn suggested = turnAt("/chuyen", "TRIP-1");
            AssistantTurn opened = turnWithOpenPages(PLANNER_USER, "/chuyen", "TRIP-1");

            assertThat(suggest(suggested, PLANNER, code)).as("suggest " + code)
                    .isEqualTo(new LinkTool.Result("NOT_AVAILABLE", null));
            assertThat(open(opened, LinkTarget.TRIP_DETAIL, code)).as("open " + code)
                    .isEqualTo(new LinkTool.Result("NOT_AVAILABLE", null));
            assertThat(suggested.links()).isEmpty();
            assertThat(opened.links()).isEmpty();
            assertThat(opened.navigate()).isNull();
        }
        verify(trips, never()).requireTrip(anyString(), eq(COMPANY + 1));
    }

    /** Mã trống hay đúng chuyến đang xem (đã tra lúc dựng lượt) thì không tra thêm lần nào. */
    @Test
    void anEmptyCodeOrTheTripOnScreenIsNotLookedUpAgain() {
        for (String same : new String[]{null, "", "  ", "TRIP-1", " trip-1 ", "Trip-1"}) {
            AssistantTurn turn = turnAt("/chuyen/TRIP-1/toi-uu", "TRIP-1");

            assertThat(suggest(turn, PLANNER, same).status()).as("suggest '" + same + "'").isEqualTo("ADDED");
            assertThat(open(turn, PLANNER, same).status()).as("open '" + same + "'").isEqualTo("OPENING");
            assertThat(turn.links()).extracting(AssistantLink::to).containsExactly("/chuyen/TRIP-1/phuong-an");
        }
        verifyNoInteractions(trips, currentUser);
    }

    @Test
    void guestsAndRolesWithoutTheScreenNeverTouchTheDatabaseWhateverCodeTheModelNames() {
        ToolScope guest = ToolScope.ofGuest();
        ToolScope platform = ToolScope.of(UserRole.SYSTEM_ADMIN);
        ToolScope driver = ToolScope.of(UserRole.DRIVER);
        ToolScope manager = ToolScope.of(UserRole.MANAGER);
        for (ToolScope scope : List.of(guest, platform, driver)) {
            for (LinkTarget target : List.of(LinkTarget.TRIP_DETAIL, PLANNER, LinkTarget.COMPARE)) {
                assertThat(suggest(turn(scope, "/gioi-thieu", null), target, "TRIP-2").status())
                        .as(scope + " suggest " + target).isEqualTo("NOT_AVAILABLE");
                assertThat(open(turn(scope.withOpenPages(), "/gioi-thieu", null), target, "TRIP-2").status())
                        .as(scope + " open " + target).isEqualTo("NOT_AVAILABLE");
            }
        }
        // Quản lý không có màn Thiết lập tối ưu (chỉ điều phối viên): quyền chặn trước, chưa tra gì
        assertThat(suggest(turn(manager, "/chuyen", null), LinkTarget.OPTIMIZATION_SETUP, "TRIP-2").status())
                .isEqualTo("NOT_AVAILABLE");
        verifyNoInteractions(trips, currentUser);
    }

    @Test
    void aMalformedCodeIsNotAvailableAndNeverLookedUp() {
        for (String code : new String[]{"abc", "2026-0914", "TRIP-", "TRIP-1/../../admin", "TRIP-1?x=1", "42"}) {
            assertThat(suggest(turnAt("/chuyen", "TRIP-1"), PLANNER, code).status()).as(code)
                    .isEqualTo("NOT_AVAILABLE");
            assertThat(open(turnAt("/chuyen", "TRIP-1"), PLANNER, code).status()).as(code).isEqualTo("NOT_AVAILABLE");
        }
        verifyNoInteractions(trips, currentUser);
    }

    /** Màn không cần mã chuyến (danh sách chuyến, đội xe…) thì mã mô hình nêu không liên quan: không tra gì. */
    @Test
    void screensWithoutATripNeverLookTheNamedCodeUp() {
        AssistantTurn suggested = turnAt("/giam-sat", null);
        AssistantTurn opened = turnWithOpenPages(PLANNER_USER, "/giam-sat", null);

        assertThat(suggest(suggested, TRIPS, "TRIP-NOT-MINE").status()).isEqualTo("ADDED");
        assertThat(open(opened, FLEET, "TRIP-NOT-MINE").status()).isEqualTo("OPENING");
        assertThat(suggested.links()).containsExactly(new AssistantLink("Chuyến hàng", "/chuyen"));
        assertThat(opened.navigate()).isEqualTo(new AssistantLink("Đội xe", "/doi-xe"));
        verifyNoInteractions(trips, currentUser);
    }

    /** Đường dẫn dựng từ mã của chuyến tra được, không từ chữ mô hình gõ (hoa thường, khoảng trắng). */
    @Test
    void theLinkCarriesTheCodeOfTheTripFoundNotTheTextTheModelTyped() {
        when(trips.requireTrip("TRIP-2", COMPANY)).thenReturn(Trip.builder().tripCode("TRIP-2-CANON").build());
        AssistantTurn turn = turnAt("/chuyen", "TRIP-1");

        assertThat(suggest(turn, PLANNER, "  trip-2 ").status()).isEqualTo("ADDED");

        assertThat(turn.links()).containsExactly(
                new AssistantLink("Phương án xếp hàng chuyến TRIP-2-CANON", "/chuyen/TRIP-2-CANON/phuong-an"));
        verify(trips).requireTrip("TRIP-2", COMPANY);
    }

    /** Tra ra mà chuyến không có mã đúng dạng thì không dựng được đường dẫn: như không có. */
    @Test
    void aTripWhoseStoredCodeCannotMakeALinkIsNotAvailable() {
        when(trips.requireTrip("TRIP-2", COMPANY)).thenReturn(Trip.builder().tripCode(null).build());
        when(trips.requireTrip("TRIP-3", COMPANY)).thenReturn(null);

        assertThat(suggest(turnAt("/chuyen", "TRIP-1"), PLANNER, "TRIP-2").status()).isEqualTo("NOT_AVAILABLE");
        assertThat(suggest(turnAt("/chuyen", "TRIP-1"), PLANNER, "TRIP-3").status()).isEqualTo("NOT_AVAILABLE");
    }

    @Test
    void aCallerWithoutACompanyGetsNoLinkToANamedTrip() {
        when(currentUser.getCurrentCompanyId()).thenThrow(new AppException(ErrorCode.USER_COMPANY_NOT_FOUND));

        assertThat(suggest(turnAt("/chuyen", "TRIP-1"), PLANNER, "TRIP-2").status()).isEqualTo("NOT_AVAILABLE");
        verifyNoInteractions(trips);
    }

    /** Không có mã nào được nêu và không có chuyến đang xem: không có gì để tra, cũng không tra. */
    @Test
    void noNamedCodeAndNoTripOnScreenLooksNothingUp() {
        assertThat(suggest(turnAt("/chuyen", null), PLANNER, null).status()).isEqualTo("NOT_AVAILABLE");
        verifyNoInteractions(trips, currentUser);
    }
    @Test
    void noTripOnScreenAndNoTripCodeIsNotAvailable() {
        AssistantTurn turn = turnAt("/chuyen", null);

        assertThat(suggest(turn, LinkTarget.TRIP_DETAIL, null).status()).isEqualTo("NOT_AVAILABLE");
        assertThat(open(turn, LinkTarget.TRIP_DETAIL, "  ").status()).isEqualTo("NOT_AVAILABLE");
        assertThat(turn.links()).isEmpty();
        assertThat(turn.navigate()).isNull();
    }

    @Test
    void theScreenAlreadyOpenGetsNoLink() {
        AssistantTurn turn = turnAt("/chuyen", null);

        assertThat(suggest(turn, TRIPS, null).status()).isEqualTo("ALREADY_OPEN");
        assertThat(turn.links()).isEmpty();
    }

    @Test
    void theTripScreenOnViewIsAlreadyOpenWhenTheTripCodeCameFromTheScreen() {
        AssistantTurn turn = turnAt("/chuyen/TRIP-1/phuong-an", "TRIP-1");

        assertThat(suggest(turn, PLANNER, null)).isEqualTo(
                new LinkTool.Result("ALREADY_OPEN", "Phương án xếp hàng chuyến TRIP-1"));
        tripExists("TRIP-2");
        assertThat(suggest(turn, PLANNER, "TRIP-2").status()).isEqualTo("ADDED");
        assertThat(turn.links()).extracting(AssistantLink::to).containsExactly("/chuyen/TRIP-2/phuong-an");
    }

    @Test
    void anUnknownScreenOnViewIsNeverAlreadyOpen() {
        AssistantTurn turn = turnAt(null, null);

        assertThat(suggest(turn, TRIPS, null).status()).isEqualTo("ADDED");
        assertThat(open(turn, FLEET, null).status()).isEqualTo("OPENING");
    }

    /** /kho là danh sách chuyến, /kho?chuyen=… là phiên xếp: máy chủ chỉ thấy đường dẫn nên không biết họ ở màn nào. */
    @Test
    void theWarehouseScreenIsNeverAlreadyOpenWhateverTheWorkerIsOn() {
        ToolScope worker = ToolScope.of(UserRole.WAREHOUSE_WORKER);
        AssistantTurn suggested = turn(worker, "/kho", null);
        AssistantTurn opened = turn(worker, "/kho", null);

        assertThat(suggest(suggested, LinkTarget.WAREHOUSE, null)).isEqualTo(new LinkTool.Result("ADDED", "Kho"));
        assertThat(suggested.links()).containsExactly(new AssistantLink("Kho", "/kho"));
        assertThat(open(opened, LinkTarget.WAREHOUSE, null)).isEqualTo(new LinkTool.Result("OPENING", "Kho"));
        assertThat(opened.navigate()).isEqualTo(new AssistantLink("Kho", "/kho"));
    }

    @Test
    void openPageSetsOneScreenAndKeepsItsLink() {
        AssistantTurn turn = turnAt("/giam-sat", null);

        assertThat(open(turn, TRIPS, null)).isEqualTo(new LinkTool.Result("OPENING", "Chuyến hàng"));
        assertThat(turn.navigate()).isEqualTo(new AssistantLink("Chuyến hàng", "/chuyen"));
        assertThat(turn.links()).containsExactly(new AssistantLink("Chuyến hàng", "/chuyen"));

        assertThat(open(turn, FLEET, null).status()).isEqualTo("LIMIT_REACHED");
        assertThat(turn.navigate()).isEqualTo(new AssistantLink("Chuyến hàng", "/chuyen"));
        assertThat(turn.links()).containsExactly(new AssistantLink("Chuyến hàng", "/chuyen"));

        assertThat(open(turn, TRIPS, null).status()).isEqualTo("OPENING");
        assertThat(turn.links()).hasSize(1);
    }

    @Test
    void openingTheScreenOnViewOpensNothing() {
        AssistantTurn turn = turnAt("/chuyen", null);

        assertThat(open(turn, TRIPS, null)).isEqualTo(new LinkTool.Result("ALREADY_OPEN", "Chuyến hàng"));
        assertThat(turn.navigate()).isNull();
        assertThat(turn.links()).isEmpty();
    }

    @Test
    void openPageStillOpensWhenTheLinkSlotsAreFull() {
        AssistantTurn turn = turnAt("/giam-sat", null);
        assertThat(suggest(turn, TRIPS, null).status()).isEqualTo("ADDED");
        assertThat(suggest(turn, LinkTarget.REQUIREMENTS, null).status()).isEqualTo("ADDED");
        assertThat(suggest(turn, LinkTarget.PACKAGES, null).status()).isEqualTo("ADDED");
        assertThat(suggest(turn, FLEET, null).status()).isEqualTo("LIMIT_REACHED");

        assertThat(open(turn, FLEET, null)).isEqualTo(new LinkTool.Result("OPENING", "Đội xe"));

        assertThat(turn.navigate()).isEqualTo(new AssistantLink("Đội xe", "/doi-xe"));
        assertThat(turn.links()).hasSize(AssistantTurn.MAX_LINKS).doesNotContain(turn.navigate());
    }

    @Test
    void screensOutsideTheRoleNeverOpen() {
        AssistantTurn warehouse = turn(ToolScope.of(UserRole.WAREHOUSE_WORKER), "/kho", null);
        AssistantTurn guest = turn(ToolScope.ofGuest(), "/bang-gia", null);
        AssistantTurn dispatcher = turnAt("/chuyen", null);

        assertThat(open(warehouse, LinkTarget.PAYROLL, null).status()).isEqualTo("NOT_AVAILABLE");
        assertThat(open(guest, TRIPS, null).status()).isEqualTo("NOT_AVAILABLE");
        assertThat(open(dispatcher, LinkTarget.TRIP_DETAIL, null).status()).isEqualTo("NOT_AVAILABLE");
        assertThat(open(dispatcher, LinkTarget.BILLING, null).status()).isEqualTo("NOT_AVAILABLE");
        for (AssistantTurn turn : List.of(warehouse, guest, dispatcher)) {
            assertThat(turn.navigate()).isNull();
            assertThat(turn.links()).isEmpty();
        }
    }

    @Test
    void aGuestOpensPublicPagesAndSeesNoLinkToTheOneOnScreen() {
        AssistantTurn onPricing = turn(ToolScope.ofGuest(), "/bang-gia", null);
        AssistantTurn elsewhere = turn(ToolScope.ofGuest(), "/gioi-thieu", null);

        assertThat(open(onPricing, LinkTarget.PRICING, null).status()).isEqualTo("ALREADY_OPEN");
        assertThat(onPricing.navigate()).isNull();
        assertThat(open(elsewhere, LinkTarget.PRICING, null)).isEqualTo(new LinkTool.Result("OPENING", "Bảng giá"));
        assertThat(elsewhere.navigate()).isEqualTo(new AssistantLink("Bảng giá", "/bang-gia"));
    }

    private AssistantToolRegistry registry() {
        return new AssistantToolRegistry(List.of(tool, openTool), mock(AssistantToolCallRepository.class),
                Clock.systemUTC());
    }

    @Test
    void suggestLinkIsOfferedToEveryoneAndOpenPageOnlyToAClientThatCanOpenScreens() {
        AssistantToolRegistry registry = registry();

        for (ToolScope scope : List.of(ToolScope.ofGuest(), ToolScope.of(UserRole.DRIVER),
                ToolScope.of(UserRole.SYSTEM_SUPPORTER), PLANNER_USER)) {
            assertThat(registry.toolsFor(scope, new ToolCallLog()))
                    .as("không khai mở được màn: %s", scope)
                    .extracting(callback -> callback.getToolDefinition().name())
                    .containsExactly(LinkTool.NAME);
            List<ToolCallback> tools = registry.toolsFor(scope.withOpenPages(), new ToolCallLog());
            assertThat(tools).as("khai mở được màn: %s", scope)
                    .extracting(callback -> callback.getToolDefinition().name())
                    .containsExactlyInAnyOrder(LinkTool.NAME, OpenPageTool.NAME);
            for (ToolCallback callback : tools) {
                assertThat(callback.getToolDefinition().inputSchema()).doesNotContain("ToolContext")
                        .doesNotContain("\"context\"");
            }
        }
        assertThat(OpenPageTool.NAME).isEqualTo("open_page");
    }

    @Test
    void registryRunsOpenPageThroughTheTurn() {
        AssistantTurn turn = turnWithOpenPages(PLANNER_USER, "/giam-sat", null);
        ToolCallback open = registry().toolsFor(turn, new ToolCallLog()).stream()
                .filter(callback -> OpenPageTool.NAME.equals(callback.getToolDefinition().name())).findFirst()
                .orElseThrow();

        assertThat(open.call("{\"target\":\"TRIPS\"}")).isEqualTo("{\"status\":\"OPENING\",\"label\":\"Chuyến hàng\"}");
        assertThat(open.call("{\"target\":\"PAYROLL\"}")).isEqualTo("{\"status\":\"NOT_AVAILABLE\"}");
        assertThat(turn.navigate()).isEqualTo(new AssistantLink("Chuyến hàng", "/chuyen"));
    }

    @Test
    void toolDescriptionsAndTripCodeParameterAreTheAgreedText() {
        Map<String, ToolCallback> byName = new java.util.HashMap<>();
        registry().toolsFor(ToolScope.of(UserRole.DISPATCHER).withOpenPages(), new ToolCallLog())
                .forEach(callback -> byName.put(callback.getToolDefinition().name(), callback));

        assertThat(byName.get(OpenPageTool.NAME).getToolDefinition().description()).isEqualTo(
                "Đưa người dùng tới một màn ngay khi câu trả lời hiện ra (kèm liên kết dưới câu trả lời). "
                        + "Chỉ gọi khi người dùng bảo mở, đưa tới, chuyển tới hay đồng ý mở một màn, hoặc nhờ làm "
                        + "giúp một việc phải tự bấm ở màn đó; người dùng chỉ hỏi màn đó để làm gì thì dùng "
                        + "suggest_link. Gọi trước khi viết câu trả lời. Mỗi câu trả lời mở một màn, đúng màn người "
                        + "dùng đòi; không mở màn gần giống thay cho màn họ không có quyền (phiếu lương không thay "
                        + "cho bảng lương). OPENING: màn "
                        + "sẽ mở, nói đang mở màn nào. ALREADY_OPEN: họ đang ở đúng màn đó, nói vậy. NOT_AVAILABLE: "
                        + "không mở được màn đó (thiếu mã chuyến, hoặc không có chuyến mang mã đó), đừng nói đã mở và đừng đoán lý do. "
                        + "LIMIT_REACHED: lượt này đã mở một màn khác.");
        assertThat(byName.get(LinkTool.NAME).getToolDefinition().description())
                .contains("ALREADY_OPEN: người hỏi đang ở đúng màn đó, nói vậy.")
                .contains("NOT_AVAILABLE: người hỏi không mở được màn đó (thiếu mã chuyến, hoặc không có chuyến mang mã đó), đừng nhắc tới liên kết.");
        String tripCodeText = "Mã chuyến dạng TRIP-… cho TRIP_DETAIL, OPTIMIZATION_SETUP, PLANNER, COMPARE; bỏ trống "
                + "là chuyến người dùng đang xem (dòng \\\"Mã chuyến đang xem\\\"); lấy từ kết quả công cụ hoặc ngữ "
                + "cảnh lượt, không tự đặt";
        for (ToolCallback callback : byName.values()) {
            assertThat(callback.getToolDefinition().inputSchema()).as(callback.getToolDefinition().name())
                    .contains(tripCodeText).contains("OPTIMIZATION_SETUP thiết lập tối ưu");
        }
    }
}
