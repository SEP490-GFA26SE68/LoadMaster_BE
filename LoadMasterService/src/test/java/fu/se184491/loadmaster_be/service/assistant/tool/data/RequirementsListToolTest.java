package fu.se184491.loadmaster_be.service.assistant.tool.data;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolResults;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Yêu cầu giao qua đúng hàm tìm của màn, theo công ty người hỏi, hạn gần nhất trước, giao thiếu đọc là PARTIAL. Điều phối
 * viên dùng ứng dụng vẽ được thẻ đề xuất ({@code proposal}) thì dòng chờ xếp chuyến mang {@code ref} của lượt.
 */
class RequirementsListToolTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long COMPANY = 3L;
    /** Điều phối viên trên ứng dụng khai {@code supports: ["proposal"]}: người duy nhất được thấy {@code ref}. */
    private static final ToolScope DISPATCHER_WITH_CARDS = ToolScope.of(UserRole.DISPATCHER).withProposals();

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final DeliveryRequirementService service = mock(DeliveryRequirementService.class);
    private final RequirementsListTool tool = new RequirementsListTool(currentUser, service);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    private static AssistantTurn turn(ToolScope scope) {
        return new AssistantTurn(scope, "vi", null, false, null, List.of());
    }

    private static ToolContext context(AssistantTurn turn) {
        return new ToolContext(Map.of(AssistantTurn.CONTEXT_KEY, turn));
    }

    private static DeliveryRequirementResponse requirement(Long id, String customer, DeliveryRequirementStatus status) {
        return DeliveryRequirementResponse.builder().id(id).customerName(customer).status(status)
                .droppedPackageCount(0).build();
    }

    private void listing(DeliveryRequirementResponse... rows) {
        when(service.search(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(new PageImpl<>(List.of(rows), PageRequest.of(0, 30), rows.length));
    }

    private JsonNode rowsOf(AssistantTurn turn) {
        return JSON.readTree(ToolResults.json(tool.listDeliveryRequirements(null, null, null, null, null, context(turn))))
                .get("rows");
    }

    @Test
    void onlyDispatchersAndManagersGetIt() {
        assertThat(tool.roles()).containsExactlyInAnyOrder(UserRole.DISPATCHER, UserRole.MANAGER);
    }

    @Test
    void searchesTheCallersCompanyWithThirtyRowsByDeadlineAndAWholeDayWindow() {
        when(service.search(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 30), 0));

        tool.listDeliveryRequirements(" pending ", "urgent", "2026-11-24", "2026-11-25", null,
                context(turn(DISPATCHER_WITH_CARDS)));

        ArgumentCaptor<Pageable> window = ArgumentCaptor.forClass(Pageable.class);
        verify(service).search(eq(COMPANY), isNull(), eq("PENDING"), eq("URGENT"),
                eq(LocalDateTime.of(2026, 11, 24, 0, 0)), eq(LocalDateTime.of(2026, 11, 26, 0, 0)), eq(true),
                window.capture());
        assertThat(window.getValue().getPageSize()).isEqualTo(ToolResults.LIST_ROWS);
        assertThat(window.getValue().getSort()).isEqualTo(Sort.by("deadline"));
    }

    @Test
    void searchTextGoesToTheScreensOwnSearchStrippedAndScopedToTheCallersCompany() {
        listing();

        tool.listDeliveryRequirements(null, null, null, null, "  Siêu thị Co.op  ", context(turn(DISPATCHER_WITH_CARDS)));

        verify(service).search(eq(COMPANY), eq("Siêu thị Co.op"), isNull(), isNull(), isNull(), isNull(), eq(true),
                any(Pageable.class));
    }

    @Test
    void blankSearchMeansEveryRequirement() {
        listing();
        ToolContext context = context(turn(DISPATCHER_WITH_CARDS));

        tool.listDeliveryRequirements(null, null, null, null, null, context);
        tool.listDeliveryRequirements(null, null, null, null, "", context);
        tool.listDeliveryRequirements(null, null, null, null, " \t ", context);

        verify(service, times(3)).search(eq(COMPANY), isNull(), isNull(), isNull(), isNull(), isNull(), eq(true),
                any(Pageable.class));
    }

    @Test
    void searchAlsoCombinesWithTheOtherFilters() {
        listing();

        tool.listDeliveryRequirements("pending", null, null, null, "TRIP-AST-1", context(turn(DISPATCHER_WITH_CARDS)));

        verify(service).search(eq(COMPANY), eq("TRIP-AST-1"), eq("PENDING"), isNull(), isNull(), isNull(), eq(true),
                any(Pageable.class));
    }

    @Test
    void searchOfAHundredCharactersIsKeptAndLongerIsInvalidWithoutReadingAnything() {
        listing();
        ToolContext context = context(turn(DISPATCHER_WITH_CARDS));
        String hundred = "a".repeat(100);

        tool.listDeliveryRequirements(null, null, null, null, hundred, context);
        verify(service).search(eq(COMPANY), eq(hundred), isNull(), isNull(), isNull(), isNull(), eq(true),
                any(Pageable.class));

        Object tooLong = tool.listDeliveryRequirements(null, null, null, null, "a".repeat(101), context);
        assertThat(tooLong).isEqualTo(ToolResults.error(ToolResults.INVALID_FILTER));
        // 100 ký tự sau khi bỏ khoảng trắng hai đầu vẫn hợp lệ: độ dài tính trên chữ đã strip
        tool.listDeliveryRequirements(null, null, null, null, " " + hundred + " ", context);
        verify(service, times(2)).search(eq(COMPANY), eq(hundred), isNull(), isNull(), isNull(), isNull(), eq(true),
                any(Pageable.class));
    }

    @Test
    void theToolSaysWhenToSearchInsteadOfPagingThroughTheList() throws NoSuchMethodException {
        Method method = RequirementsListTool.class.getMethod("listDeliveryRequirements", String.class, String.class,
                String.class, String.class, String.class, ToolContext.class);

        assertThat(method.getAnnotation(Tool.class).description())
                .contains("total lớn hơn số dòng").contains("search");
        ToolParam search = method.getParameters()[4].getAnnotation(ToolParam.class);
        assertThat(search.required()).isFalse();
        assertThat(search.description()).contains("tên khách").contains("điểm đến").contains("ghi chú")
                .contains("mã chuyến").contains("không cần dấu").contains("bỏ trống");
    }

    @Test
    void shortDeliveredIsPartialAndNoIdsOrCoordinatesLeak() {
        DeliveryRequirementResponse partial = DeliveryRequirementResponse.builder().id(41L).companyId(COMPANY)
                .customerId(9L).customerName("Điện máy Xanh").destination("Dĩ An, Bình Dương")
                .destinationLat(new BigDecimal("10.9061")).destinationLng(new BigDecimal("106.7697"))
                .deadline(LocalDateTime.of(2026, 11, 24, 17, 0)).priority(DeliveryRequirementPriority.HIGH)
                .status(DeliveryRequirementStatus.ASSIGNED).shortDelivered(true).droppedPackageCount(2)
                .receivedPackageCount(10).expectedPackageCount(12).packageIds(List.of(501L, 502L)).tripId(77L)
                .tripCode("TRIP-AST-1").createdBy(5L).build();
        DeliveryRequirementResponse pending = DeliveryRequirementResponse.builder().customerName("Thế Giới Di Động")
                .status(DeliveryRequirementStatus.PENDING).droppedPackageCount(0).build();
        when(service.search(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(new PageImpl<>(List.of(partial, pending), PageRequest.of(0, 30), 47));

        String json = ToolResults.json(
                tool.listDeliveryRequirements(null, null, null, null, null, context(turn(DISPATCHER_WITH_CARDS))));
        JsonNode out = JSON.readTree(json);

        assertThat(out.get("total").asInt()).isEqualTo(47);
        assertThat(out.get("rows").get(0).get("status").asString()).isEqualTo("PARTIAL");
        assertThat(out.get("rows").get(0).get("droppedPackages").asInt()).isEqualTo(2);
        assertThat(out.get("rows").get(1).get("status").asString()).isEqualTo("PENDING");
        assertThat(out.get("rows").get(1).has("droppedPackages")).isFalse();
        assertThat(json).doesNotContain("\"id\"").doesNotContain("10.9061").doesNotContain("106.7697")
                .doesNotContain("501").doesNotContain("companyId").doesNotContain("createdBy");
    }

    @Test
    void wrongFiltersAreRejectedWithoutReadingAnything() {
        String invalid = ToolResults.error(ToolResults.INVALID_FILTER);

        ToolContext context = context(turn(DISPATCHER_WITH_CARDS));

        assertThat(tool.listDeliveryRequirements("DELIVERED", null, null, null, null, context)).isEqualTo(invalid);
        assertThat(tool.listDeliveryRequirements(null, "CRITICAL", null, null, null, context)).isEqualTo(invalid);
        assertThat(tool.listDeliveryRequirements(null, null, "24/11/2026", null, null, context)).isEqualTo(invalid);
        assertThat(tool.listDeliveryRequirements(null, null, "2026-11-25", "2026-11-23", null, context)).isEqualTo(invalid);
        verifyNoInteractions(service);
    }

    @Test
    void pendingRowsCarryARefForDispatchersOnly() {
        listing(requirement(90417L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING),
                requirement(90418L, "Điện máy Xanh", DeliveryRequirementStatus.ASSIGNED));

        JsonNode dispatcher = rowsOf(turn(DISPATCHER_WITH_CARDS));
        assertThat(dispatcher.get(0).get("ref").asString()).isEqualTo("R1");
        assertThat(dispatcher.get(1).has("ref")).as("đã vào chuyến thì không có ref").isFalse();
        assertThat(dispatcher.toString()).doesNotContain("90417").doesNotContain("90418").doesNotContain("\"id\"");

        JsonNode manager = rowsOf(turn(ToolScope.of(UserRole.MANAGER).withProposals()));
        assertThat(manager.get(0).has("ref")).isFalse();
        assertThat(manager.get(1).has("ref")).isFalse();
    }

    @Test
    void noRefWhenTheClientCannotShowTheCard() {
        listing(requirement(90417L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING));
        AssistantTurn oldClient = turn(ToolScope.of(UserRole.DISPATCHER));

        assertThat(rowsOf(oldClient).get(0).has("ref")).isFalse();
        assertThat(oldClient.requirementOf("R1")).isEmpty();
    }

    @Test
    void onlyAPendingRowWithAnIdGetsARef() {
        DeliveryRequirementResponse partial = DeliveryRequirementResponse.builder().id(90419L)
                .customerName("Điện máy Xanh").status(DeliveryRequirementStatus.IN_TRIP).shortDelivered(true)
                .droppedPackageCount(1).build();
        listing(requirement(null, "Không mã", DeliveryRequirementStatus.PENDING), partial,
                requirement(90420L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING));
        AssistantTurn turn = turn(DISPATCHER_WITH_CARDS);

        JsonNode rows = rowsOf(turn);

        assertThat(rows.get(0).has("ref")).as("không có mã nội bộ thì không đặt được ref").isFalse();
        assertThat(rows.get(1).get("status").asString()).isEqualTo("PARTIAL");
        assertThat(rows.get(1).has("ref")).isFalse();
        assertThat(rows.get(2).get("ref").asString()).isEqualTo("R1");
        assertThat(turn.requirementOf("R1")).contains(90420L);
    }

    /**
     * "Chờ xếp chuyến" là {@code PENDING} chưa có chuyến, không phải cờ giao thiếu của màn: yêu cầu bị đưa lại hàng chờ
     * (kho bỏ bớt kiện, chuyến bị huỷ) vẫn còn đưa vào chuyến khác được, dù màn đọc nó là PARTIAL.
     */
    @Test
    void aRequeuedRequirementWithDroppedPackagesStillGetsARef() {
        DeliveryRequirementResponse requeued = DeliveryRequirementResponse.builder().id(90430L)
                .customerName("Nhà sách Thủ Đức").status(DeliveryRequirementStatus.PENDING).shortDelivered(true)
                .droppedPackageCount(1).expectedPackageCount(2).receivedPackageCount(1).build();
        DeliveryRequirementResponse inATrip = DeliveryRequirementResponse.builder().id(90431L)
                .customerName("Điện máy Xanh").status(DeliveryRequirementStatus.PENDING).tripCode("TRIP-AST-1")
                .droppedPackageCount(0).build();
        listing(requeued, inATrip);
        AssistantTurn turn = turn(DISPATCHER_WITH_CARDS);

        JsonNode rows = rowsOf(turn);

        assertThat(rows.get(0).get("status").asString()).as("màn vẫn đọc là giao thiếu").isEqualTo("PARTIAL");
        assertThat(rows.get(0).get("ref").asString()).isEqualTo("R1");
        assertThat(turn.requirementOf("R1")).contains(90430L);
        assertThat(rows.get(1).has("ref")).as("đã có chuyến thì không còn chờ xếp chuyến").isFalse();
        assertThat(turn.requirementOf("R2")).isEmpty();
    }

    /** Ký hiệu mô hình lỡ viết cho người dùng được đổi về tên khách mà chính công cụ này đã đưa ra cùng ký hiệu đó. */
    @Test
    void aRefTheModelLeaksIsTurnedIntoTheCustomerNameOfThatRowAndNothingElse() {
        listing(requirement(90417L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING),
                requirement(90418L, "Điện máy Xanh", DeliveryRequirementStatus.PENDING),
                requirement(90419L, "Nhà sách Thủ Đức", DeliveryRequirementStatus.ASSIGNED));
        AssistantTurn turn = turn(DISPATCHER_WITH_CARDS);
        rowsOf(turn);

        assertThat(turn.withoutIssuedRefs("R1 và R2 đã đủ kiện, còn R3 thì sao?"))
                .isEqualTo("Thế Giới Di Động và Điện máy Xanh đã đủ kiện, còn R3 thì sao?");
        assertThat(turn.withoutIssuedRefs("ref R2: điện máy xanh đã đủ")).isEqualTo("điện máy xanh đã đủ");
    }

    /** Dòng chưa có tên khách thì ký hiệu thành "yêu cầu giao" (hay "the delivery requirement" với lượt tiếng Anh). */
    @Test
    void aRowWithoutACustomerNameBecomesThePlainWordForIt() {
        listing(requirement(90417L, null, DeliveryRequirementStatus.PENDING));
        AssistantTurn vietnamese = turn(DISPATCHER_WITH_CARDS);
        AssistantTurn english = new AssistantTurn(DISPATCHER_WITH_CARDS, "en", null, false, null, List.of());
        rowsOf(vietnamese);
        rowsOf(english);

        assertThat(vietnamese.withoutIssuedRefs("R1 đã đủ kiện")).isEqualTo("yêu cầu giao đã đủ kiện");
        assertThat(english.withoutIssuedRefs("R1 is complete")).isEqualTo("the delivery requirement is complete");
    }

    /** Điểm đến của dòng cũng là chữ thật: ký hiệu nằm sẵn trong đó ("Kho R1") không bị đổi thành tên. */
    @Test
    void aRefInsideADestinationOfAListedRowIsLeftAlone() {
        DeliveryRequirementResponse first = DeliveryRequirementResponse.builder().id(90417L)
                .customerName("Thế Giới Di Động").destination("Kho R1")
                .status(DeliveryRequirementStatus.PENDING).droppedPackageCount(0).build();
        listing(first, requirement(90418L, "Điện máy Xanh", DeliveryRequirementStatus.PENDING));
        AssistantTurn turn = turn(DISPATCHER_WITH_CARDS);
        rowsOf(turn);

        assertThat(turn.withoutIssuedRefs("Giao Kho R1 cho R2"))
                .isEqualTo("Giao Kho R1 cho Điện máy Xanh");
    }

    /**
     * Dòng không có ký hiệu (đã có chuyến) cũng là chữ thật đã đưa cho mô hình: điểm đến "Kho R2" của nó không bị đổi thành
     * tên khách của yêu cầu mang ký hiệu R2.
     */
    @Test
    void aRefInsideTheDestinationOfAListedRowWithoutARefIsLeftAlone() {
        DeliveryRequirementResponse inATrip = DeliveryRequirementResponse.builder().id(90419L)
                .customerName("Nhà sách Thủ Đức").destination("Kho R2").status(DeliveryRequirementStatus.PENDING)
                .tripCode("TRIP-AST-1").droppedPackageCount(0).build();
        listing(requirement(90417L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING),
                requirement(90418L, "Điện máy Xanh", DeliveryRequirementStatus.PENDING), inATrip);
        AssistantTurn turn = turn(DISPATCHER_WITH_CARDS);
        JsonNode rows = rowsOf(turn);

        assertThat(rows.get(2).has("ref")).isFalse();
        assertThat(turn.withoutIssuedRefs("Kho R2 đã vào chuyến")).isEqualTo("Kho R2 đã vào chuyến");
        assertThat(turn.withoutIssuedRefs("R1 đã đủ")).isEqualTo("Thế Giới Di Động đã đủ");
    }

    /** Quản lý và ứng dụng cũ không nhận ký hiệu nên lượt không có gì để đổi: câu của mô hình giữ nguyên. */
    @Test
    void aTurnWithoutIssuedRefsNeverRewritesTheAnswer() {
        listing(requirement(90417L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING));
        AssistantTurn manager = turn(ToolScope.of(UserRole.MANAGER).withProposals());
        rowsOf(manager);
        String text = "Mã R1 là của kiện khác, R1 và R2 giữ nguyên";

        assertThat(manager.withoutIssuedRefs(text)).isSameAs(text);
    }

    @Test
    void sameRequirementKeepsItsRefInTheTurn() {
        AssistantTurn turn = turn(DISPATCHER_WITH_CARDS);
        DeliveryRequirementResponse first = requirement(90417L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING);
        DeliveryRequirementResponse second = requirement(90421L, "FPT Shop", DeliveryRequirementStatus.PENDING);

        listing(first);
        assertThat(rowsOf(turn).get(0).get("ref").asString()).isEqualTo("R1");
        assertThat(rowsOf(turn).get(0).get("ref").asString()).as("gọi lại").isEqualTo("R1");

        listing(second, first);
        JsonNode other = rowsOf(turn);
        assertThat(other.get(0).get("ref").asString()).as("yêu cầu mới, bộ lọc khác").isEqualTo("R2");
        assertThat(other.get(1).get("ref").asString()).as("thứ tự khác vẫn là R1").isEqualTo("R1");

        assertThat(turn.refFor(90417L, "Thế Giới Di Động")).isEqualTo("R1");
        assertThat(turn.refFor(90421L, "FPT Shop")).isEqualTo("R2");
        assertThat(turn.requirementOf("R1")).contains(90417L);
        assertThat(turn.requirementOf("R2")).contains(90421L);
    }

    @Test
    void refsOfAnotherTurnAreUnknown() {
        listing(requirement(90417L, "Thế Giới Di Động", DeliveryRequirementStatus.PENDING));
        AssistantTurn turn = turn(DISPATCHER_WITH_CARDS);
        rowsOf(turn);
        assertThat(turn.requirementOf("R1")).isPresent();

        AssistantTurn next = turn(DISPATCHER_WITH_CARDS);

        assertThat(next.requirementOf("R1")).isEqualTo(Optional.empty());
        assertThat(turn.requirementOf("R9")).isEmpty();
        assertThat(turn.requirementOf(null)).isEmpty();
        assertThat(turn.requirementOf("90417")).as("mã số nội bộ không phải ref").isEmpty();
    }
}
