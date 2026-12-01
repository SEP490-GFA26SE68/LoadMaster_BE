package fu.se184491.loadmaster_be.service.assistant.tool.data;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.dto.response.trip.TripClaimInboxResponse;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn.ClaimRef;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolResults;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.trip.TripClaimService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Ký hiệu {@code DN…} của đơn nhận chuyến chỉ cấp cho dòng thật sự đưa cho mô hình (dòng bị bỏ vì quá {@value ToolResults#MAX_CHARS}
 * ký tự thì không có ký hiệu và chữ của nó không ghi là đã đưa ra); thẻ giữ tên tài xế đầy đủ còn kết quả công cụ thì cắt
 * ngắn; ký tự điều khiển và ký tự định dạng ẩn bị bỏ khỏi chữ do người dùng nhập. Không cần cơ sở dữ liệu: dịch vụ đơn là giả.
 */
class DriverClaimsToolRefsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LONG_TRIP = "Tuyến giao hàng liên tỉnh " + "x".repeat(100);
    private static final String LONG_NOTE = "Em ở gần kho, nhận được ạ. ".repeat(10);

    /** Tên đầy đủ dài hơn {@link DriverClaimsTool#MAX_NAME}, khác nhau theo số thứ tự. */
    private static String fullName(int i) {
        return "Tài xế " + i + " " + "Văn ".repeat(30) + "Khoa";
    }

    private static TripClaimInboxResponse claim(long id, String driverName, String tripName, String note) {
        return TripClaimInboxResponse.builder().claimId(id).tripId(id).tripCode("TRIP-" + id).tripName(tripName)
                .departureTime(LocalDateTime.of(2026, 12, 1, 7, 0)).stopCount(3).driverUserId(id)
                .driverName(driverName).driverPhone("0912345678").note(note).build();
    }

    private static List<TripClaimInboxResponse> longRows(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> claim(i, fullName(i), LONG_TRIP, LONG_NOTE)).toList();
    }

    private static DriverClaimsTool toolWith(List<TripClaimInboxResponse> rows) {
        TripClaimService claims = mock(TripClaimService.class);
        when(claims.listPendingClaims()).thenReturn(rows);
        return new DriverClaimsTool(claims);
    }

    private static AssistantTurn dispatcherTurn() {
        return new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withCards(), "vi", null, false, null, List.of());
    }

    private static JsonNode call(DriverClaimsTool tool, AssistantTurn turn, String tripCode) {
        return JSON.readTree(ToolResults.json(tool.listDriverClaims(tripCode, new ToolContext(
                Map.of(AssistantTurn.CONTEXT_KEY, turn)))));
    }

    @Test
    void refsAreIssuedOnlyForTheRowsThatFitTheResult() {
        DriverClaimsTool tool = toolWith(longRows(40));
        AssistantTurn turn = dispatcherTurn();

        JsonNode page = call(tool, turn, null);

        int shown = page.get("rows").size();
        assertThat(page.get("total").asInt()).isEqualTo(40);
        assertThat(shown).as("40 dòng dài không vừa 6000 ký tự, cũng không bị cắt ở 30").isBetween(1, ToolResults.LIST_ROWS - 1);
        assertThat(page.get("truncated").asBoolean()).isTrue();
        assertThat(ToolResults.json(tool.listDriverClaims(null, new ToolContext(
                Map.of(AssistantTurn.CONTEXT_KEY, dispatcherTurn()))))).hasSizeLessThanOrEqualTo(ToolResults.MAX_CHARS);
        assertThat(page.get("rows")).extracting(row -> row.get("ref").asString())
                .containsExactlyElementsOf(IntStream.rangeClosed(1, shown).mapToObj(i -> "DN" + i).toList());
        for (int i = 1; i <= shown; i++) {
            assertThat(turn.claimOf("DN" + i)).map(ClaimRef::claimId).contains((long) i);
        }
        assertThat(turn.claimOf("DN" + (shown + 1))).as("dòng bị bỏ không có ký hiệu").isEmpty();
        // Hỏi riêng chuyến của dòng đầu tiên bị bỏ: nó nhận ký hiệu kế tiếp, không bị nhảy số
        JsonNode next = call(tool, turn, "TRIP-" + (shown + 1));
        assertThat(next.get("rows").get(0).get("ref").asString()).isEqualTo("DN" + (shown + 1));
    }

    @Test
    void aRowThatDidNotFitLeavesNoTraceOfItsTextInWhatCountsAsShown() {
        // Lần đầu đo xem bao nhiêu dòng vừa
        int fits = call(toolWith(longRows(40)), dispatcherTurn(), null).get("rows").size();
        // Dòng đầu tiên bị bỏ mang tên chuyến có chữ "DN1" thật: nó chưa từng đưa cho mô hình
        List<TripClaimInboxResponse> rows = new ArrayList<>(longRows(40));
        rows.set(fits, claim(fits + 1, fullName(fits + 1), "Kho DN1 phụ " + "x".repeat(100), LONG_NOTE));
        AssistantTurn turn = dispatcherTurn();

        call(toolWith(rows), turn, null);

        assertThat(turn.withoutIssuedRefs("Duyệt DN1 giúp mình"))
                .as("DN1 không nằm trong chữ nào đã đưa ra, nên vẫn được đổi thành tên tài xế")
                .isEqualTo("Duyệt " + fullName(1) + " giúp mình");
    }

    @Test
    void rowsBeyondTheListCapGetNoRefEither() {
        DriverClaimsTool tool = toolWith(IntStream.rangeClosed(1, 45)
                .mapToObj(i -> claim(i, "Tài xế " + i, "Tuyến " + i, null)).toList());
        AssistantTurn turn = dispatcherTurn();

        JsonNode page = call(tool, turn, null);

        assertThat(page.get("total").asInt()).isEqualTo(45);
        assertThat(page.get("rows")).hasSize(ToolResults.LIST_ROWS);
        assertThat(turn.claimOf("DN" + ToolResults.LIST_ROWS)).isPresent();
        assertThat(turn.claimOf("DN" + (ToolResults.LIST_ROWS + 1))).isEmpty();
    }

    @Test
    void theCardKeepsTheFullDriverNameWhileTheResultCapsIt() {
        String full = fullName(7);
        AssistantTurn turn = dispatcherTurn();

        JsonNode row = call(toolWith(List.of(claim(7, full, "Biên Hoà", null))), turn, null).get("rows").get(0);

        String shown = row.get("driverName").asString();
        assertThat(shown).endsWith("…").isNotEqualTo(full);
        assertThat(shown.codePointCount(0, shown.length())).isEqualTo(DriverClaimsTool.MAX_NAME + 1);
        assertThat(full.length()).isGreaterThan(DriverClaimsTool.MAX_NAME + 1);
        assertThat(turn.claimOf("DN1")).map(ClaimRef::driverName).contains(full);
        // Ký hiệu còn sót được thay bằng tên đầy đủ, không phải bản cắt có dấu "…"
        assertThat(turn.withoutIssuedRefs("Duyệt DN1 giúp mình")).isEqualTo("Duyệt " + full + " giúp mình");
    }

    /** Ký tự định dạng (độ rộng bằng không, đổi chiều chữ, nối chữ, dấu gạch mềm, BOM) bị bỏ hẳn, không thành dấu cách. */
    @Test
    void formatCharactersAreStrippedFromWhatTheModelSees() {
        AssistantTurn turn = dispatcherTurn();
        TripClaimInboxResponse claim = claim(1, "Trần​ Minh‮ Khoa﻿", "Tuyến⁦ Biên‍ Hoà",
                "Em​nhận­ được⁠ ạ‎");

        JsonNode row = call(toolWith(List.of(claim)), turn, null).get("rows").get(0);

        assertThat(row.get("driverName").asString()).isEqualTo("Trần Minh Khoa");
        assertThat(row.get("tripName").asString()).isEqualTo("Tuyến Biên Hoà");
        assertThat(row.get("note").asString()).isEqualTo("Emnhận được ạ");
        assertThat(turn.claimOf("DN1")).map(ClaimRef::driverName).contains("Trần Minh Khoa");
    }

    @Test
    void textMadeOfFormatCharactersAloneIsAbsent() {
        JsonNode row = call(toolWith(List.of(claim(1, "​​", "⁦", " ​\n ﻿"))), dispatcherTurn(),
                null).get("rows").get(0);

        assertThat(row.has("driverName")).isFalse();
        assertThat(row.has("tripName")).isFalse();
        assertThat(row.has("note")).isFalse();
    }

    @Test
    void controlCharactersAndNewlinesStillBecomeOneSpace() {
        JsonNode row = call(toolWith(List.of(claim(1, "Trần\tMinh\r\nKhoa", "Biên\u0007 Hoà", "dòng một\n\ndòng hai"))),
                dispatcherTurn(), null).get("rows").get(0);

        assertThat(row.get("driverName").asString()).isEqualTo("Trần Minh Khoa");
        assertThat(row.get("tripName").asString()).isEqualTo("Biên Hoà");
        assertThat(row.get("note").asString()).isEqualTo("dòng một dòng hai");
    }
}
