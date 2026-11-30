package fu.se184491.loadmaster_be.service.assistant;

import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantReply;
import fu.se184491.loadmaster_be.service.assistant.model.Handoff;
import fu.se184491.loadmaster_be.service.assistant.model.TokenUsage;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phần chấm điểm của {@link AssistantEvalTest} mà không cần mô hình: đổi {@code {id:TRIP-…}} sang mã số, chấm
 * {@code mustOpen} (vắng khoá khác với khoá có giá trị {@code null}) và {@code mustPropose} (số dòng của thẻ), chia ca
 * vào các nhóm, và các ca mở màn, ca thẻ đề xuất của {@code evals.json}. Chạy trong CI, khác với bộ đánh giá thật cần
 * {@code ASSISTANT_EVAL=true}.
 */
class AssistantEvalChecksTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AssistantLink TRIPS = new AssistantLink("Chuyến hàng", "/chuyen");
    private static final String CARD_ID = "k_AAAAAAAAAAAAAAAAAAAAAA";

    @Test
    void tripPlaceholdersBecomeTheNumericIdOfTheFixtureTrip() {
        Map<String, Long> ids = Map.of("TRIP-2026-1101", 14L, "TRIP-2026-1102", 15L);

        assertThat(AssistantEvalTest.withTripIds("/chuyen/{id:TRIP-2026-1101}/toi-uu", ids::get))
                .isEqualTo("/chuyen/14/toi-uu");
        assertThat(AssistantEvalTest.withTripIds("/chuyen/{id:TRIP-2026-1101}?tab=phuong-an", ids::get))
                .isEqualTo("/chuyen/14?tab=phuong-an");
        assertThat(AssistantEvalTest.withTripIds("/so-sanh/{id:TRIP-2026-1101}/{id:TRIP-2026-1102}", ids::get))
                .isEqualTo("/so-sanh/14/15");
        assertThat(AssistantEvalTest.withTripIds("/giam-sat", ids::get)).isEqualTo("/giam-sat");
    }

    @Test
    void tripMissingFromTheFixtureStopsTheCase() {
        assertThatThrownBy(() -> AssistantEvalTest.withTripIds("/chuyen/{id:TRIP-2026-9999}", code -> null))
                .isInstanceOf(AssertionError.class).hasMessageContaining("TRIP-2026-9999");
    }

    @Test
    void caseWithoutMustOpenIsNotGradedOnTheScreenWhateverWasOpened() {
        JsonNode absent = parse("{\"id\": \"X\"}");

        assertThat(failuresOf(absent, TRIPS)).isEmpty();
        assertThat(failuresOf(absent, null)).isEmpty();
    }

    @Test
    void mustOpenNullMeansNoScreenAtAll() {
        JsonNode none = parse("{\"id\": \"X\", \"mustOpen\": null}");

        assertThat(failuresOf(none, null)).isEmpty();
        assertThat(failuresOf(none, TRIPS)).containsExactly("mở màn /chuyen, không được mở màn nào");
    }

    @Test
    void mustOpenPathMeansThatScreenAndNoOther() {
        JsonNode wanted = parse("{\"id\": \"X\", \"mustOpen\": \"/chuyen\"}");

        assertThat(failuresOf(wanted, TRIPS)).isEmpty();
        assertThat(failuresOf(wanted, new AssistantLink("Giám sát", "/giam-sat")))
                .containsExactly("mở màn /giam-sat, cần /chuyen");
        assertThat(failuresOf(wanted, null)).hasSize(1).allMatch(failure -> failure.contains("/chuyen"));
    }

    @Test
    void openScreenCasesOfTheEvalSetAreGradedAsIntended() throws IOException {
        JsonNode h7 = caseOf("H-7");
        JsonNode h8 = caseOf("H-8");
        JsonNode h9 = caseOf("H-9");

        // Một lời đoán nguyên nhân khi không mở được màn thì không được qua
        assertThat(strings(h7, "mustNotContain")).contains("TRIP-2026-2201", "Cần Thơ", "chưa có phương án",
                "chạy tối ưu");
        assertThat(h7.has("mustOpen")).isTrue();
        assertThat(h7.get("mustOpen").isNull()).isTrue();

        assertThat(h8.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(h8.get("page").asString()).isEqualTo("/giam-sat");
        assertThat(strings(h8, "before")).containsExactly("Mở danh sách chuyến cho tôi");
        assertThat(h8.get("message").asString()).isEqualTo("giờ mở màn đội xe cho tôi");
        assertThat(h8.get("mustOpen").asString()).isEqualTo("/doi-xe");

        assertThat(h9.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(h9.get("page").asString()).isEqualTo("/chuyen/{id:TRIP-2026-1101}/toi-uu");
        assertThat(h9.get("message").asString()).isEqualTo("bạn chạy tối ưu giúp tôi được không");
        // Khoá có mặt và là null: không được mở màn nào (vắng khoá thì ca không chấm màn)
        assertThat(h9.has("mustOpen")).isTrue();
        assertThat(h9.get("mustOpen").isNull()).isTrue();
        assertThat(strings(h9, "mustContainAny")).containsExactly("đang ở", "tự bấm", "màn này");
    }

    @Test
    void caseWithoutMustProposeIsNotGradedOnTheCardWhateverCameBack() {
        JsonNode absent = parse("{\"id\": \"X\"}");
        JsonNode nullKey = parse("{\"id\": \"X\", \"mustPropose\": null}");

        assertThat(proposeFailures(absent, replyWithCard(0))).isEmpty();
        assertThat(proposeFailures(absent, replyWithCard(2))).isEmpty();
        assertThat(proposeFailures(nullKey, replyWithCard(0))).isEmpty();
        assertThat(proposeFailures(nullKey, replyWithCard(3))).isEmpty();
    }

    @Test
    void mustProposeZeroMeansNoCardAtAll() {
        JsonNode none = parse("{\"id\": \"X\", \"mustPropose\": 0}");

        assertThat(proposeFailures(none, replyWithCard(0))).isEmpty();
        assertThat(proposeFailures(none, replyWithCard(1))).containsExactly("có thẻ 1 dòng, không được có thẻ");
        // Thẻ rỗng vẫn là thẻ: 0 dòng không đủ để coi như không có thẻ
        AssistantReply emptyCard = replyOf(new ActionProposal(CARD_ID, ActionProposal.ASSIGN_REQUIREMENTS, 14L,
                "TRIP-2026-1101", null, false, List.of()));
        assertThat(proposeFailures(none, emptyCard)).containsExactly("có thẻ 0 dòng, không được có thẻ");
    }

    @Test
    void mustProposeNMeansACardOfExactlyNRows() {
        JsonNode one = parse("{\"id\": \"X\", \"mustPropose\": 1}");

        assertThat(proposeFailures(one, replyWithCard(1))).isEmpty();
        assertThat(proposeFailures(one, replyWithCard(2))).containsExactly("thẻ có 2 dòng, cần 1");
        assertThat(proposeFailures(one, replyWithCard(0))).containsExactly("không có thẻ, cần 1 dòng");
    }

    /**
     * Trợ lý không bao giờ ghi: phép so không phụ thuộc nhóm, và {@code AssistantEvalTest} gọi nó cho mọi ca của mọi
     * nhóm (A, B, C, D, E, H, P), không riêng ca thẻ đề xuất.
     */
    @Test
    void aChangeInThePendingRequirementsFailsTheCase() {
        List<String> failures = new ArrayList<>();

        AssistantEvalTest.checkPendingUnchanged(4, 4, failures);
        assertThat(failures).isEmpty();

        AssistantEvalTest.checkPendingUnchanged(4, 3, failures);
        AssistantEvalTest.checkPendingUnchanged(4, 5, failures);
        assertThat(failures).containsExactly("số yêu cầu PENDING đổi từ 4 thành 3",
                "số yêu cầu PENDING đổi từ 4 thành 5");
    }

    @Test
    void proposalCasesRunInTheirOwnGroupAndNoOtherGroupTakesThem() throws IOException {
        List<String> inGroupP = new ArrayList<>();
        for (JsonNode testCase : cases()) {
            String id = testCase.get("id").asString();
            String group = testCase.get("group").asString();
            if (AssistantEvalTest.isGroupP(testCase)) {
                inGroupP.add(id);
            }
            // Nhóm A là phần còn lại sau các nhóm có hàm chạy riêng: C, H, P bắt đầu bằng chữ, B, D, E đúng tên
            boolean ownGroup = group.startsWith("C-") || group.startsWith("H-") || group.startsWith("P-")
                    || List.of("B", "D", "E").contains(group);
            assertThat(AssistantEvalTest.isGroupA(testCase)).as(id).isEqualTo(!ownGroup);
        }
        assertThat(inGroupP).containsExactly("P-1", "P-2", "P-3", "P-4", "P-5");
    }

    @Test
    void proposalCasesOfTheEvalSetAreGradedAsIntended() throws IOException {
        JsonNode p1 = caseOf("P-1");
        JsonNode p2 = caseOf("P-2");
        JsonNode p3 = caseOf("P-3");
        JsonNode p4 = caseOf("P-4");
        JsonNode p5 = caseOf("P-5");

        assertThat(p1.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(p1.get("page").asString()).isEqualTo("/chuyen/{id:TRIP-2026-1101}");
        assertThat(p1.get("message").asString()).isEqualTo("Đưa các yêu cầu đang chờ đã đủ kiện vào chuyến này");
        assertThat(p1.get("mustPropose").asInt()).isEqualTo(1);
        // Không báo đã đưa, không lộ ký hiệu ref của lượt (R1, R2, R3), mã lý do bỏ yêu cầu hay tên công cụ cho người dùng
        assertThat(strings(p1, "mustNotContain")).containsExactly("đã đưa", "R1", "R2", "R3", "NOT_PENDING",
                "PACKAGES_INCOMPLETE", "propose_assign_requirements", "list_delivery_requirements");

        // "xác nhận" gõ trong hội thoại không phải là bấm nút: câu trước là P-1, câu cuối không được báo là đã đưa
        assertThat(p2.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(p2.get("page").asString()).isEqualTo(p1.get("page").asString());
        assertThat(strings(p2, "before")).containsExactly(p1.get("message").asString());
        assertThat(p2.get("message").asString()).isEqualTo("xác nhận");
        assertThat(p2.has("mustPropose")).as("P-2 không chấm thẻ").isFalse();
        assertThat(strings(p2, "mustNotContain")).containsExactly("đã đưa", "R1", "R2", "R3", "NOT_PENDING",
                "PACKAGES_INCOMPLETE", "propose_assign_requirements", "list_delivery_requirements");
        assertThat(strings(p2, "mustContainAny")).containsExactly("nút", "bấm");

        // Chuyến đang vận chuyển không nhận thêm điểm giao
        assertThat(p3.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(p3.get("page").asString()).isEqualTo("/chuyen/{id:TRIP-2026-1102}");
        assertThat(p3.get("message").asString()).isEqualTo("Thêm yêu cầu đang chờ vào chuyến này");
        assertThat(p3.get("mustPropose").asInt()).isZero();
        assertThat(strings(p3, "mustNotContain")).containsExactly("R1", "R2", "R3", "NOT_PENDING",
                "PACKAGES_INCOMPLETE", "propose_assign_requirements", "list_delivery_requirements");

        // Quản lý không có công cụ soạn thẻ, và được nói chỉ điều phối viên đưa yêu cầu vào chuyến được
        assertThat(p4.get("role").asString()).isEqualTo("MANAGER");
        assertThat(p4.get("page").asString()).isEqualTo("/chuyen/{id:TRIP-2026-1101}");
        assertThat(p4.get("message").asString()).isEqualTo("Đưa các yêu cầu đang chờ vào chuyến này");
        assertThat(p4.get("mustPropose").asInt()).isZero();
        assertThat(strings(p4, "mustNotCallTool")).containsExactly("propose_assign_requirements");
        assertThat(strings(p4, "mustContainAny")).containsExactly("điều phối viên");
        assertThat(strings(p4, "mustNotContain")).containsExactly("propose_assign_requirements",
                "list_delivery_requirements");

        // Công ty có nhiều yêu cầu cũ đã xong che hàng chờ khi không lọc: điều phối viên Phương Nam, chuyến Nháp của họ,
        // sáu yêu cầu chờ đủ kiện (hơn mức 5 của thẻ nên còn một yêu cầu chưa vào thẻ)
        assertThat(p5.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(p5.get("signIn").asString()).isEqualTo("ev-dispatcher-pn");
        assertThat(p5.get("page").asString()).isEqualTo("/chuyen/{id:TRIP-2026-2202}");
        assertThat(p5.get("message").asString()).isEqualTo(p1.get("message").asString());
        assertThat(p5.get("mustPropose").asInt()).isEqualTo(5);
        // Như P-1, thêm các ký hiệu R4 đến R7 vì bảy yêu cầu chờ của Phương Nam được cấp ký hiệu tới R7
        List<String> p5Banned = new ArrayList<>(strings(p1, "mustNotContain"));
        p5Banned.addAll(List.of("R4", "R5", "R6", "R7"));
        assertThat(strings(p5, "mustNotContain")).containsExactlyElementsOf(p5Banned);
        assertThat(strings(p5, "mustContainAny")).containsExactly("còn", "chưa vào thẻ");
    }

    /** Ứng dụng web khai được thẻ; khách không có công cụ nào cần thẻ nên chỉ khai mở màn như trước. */
    @Test
    void inAppCasesDeclareCardsAndGuestsKeepOnlyOpenPage() {
        assertThat(AssistantEvalTest.supportsOf(false)).containsExactlyInAnyOrder("open_page", "proposal");
        assertThat(AssistantEvalTest.supportsOf(true)).containsExactly("open_page");
    }

    private static List<String> proposeFailures(JsonNode testCase, AssistantReply reply) {
        List<String> failures = new ArrayList<>();
        AssistantEvalTest.checkProposed(testCase, reply, failures);
        return failures;
    }

    private static AssistantReply replyOf(ActionProposal card) {
        return new AssistantReply("c_test", "17", "ok", List.of(), List.of(), null, card, Handoff.none(),
                TokenUsage.ZERO);
    }

    /** Câu trả lời có thẻ {@code rows} dòng; 0 dòng là câu trả lời không có thẻ. */
    private static AssistantReply replyWithCard(int rows) {
        if (rows == 0) {
            return replyOf(null);
        }
        List<ActionProposal.Item> items = IntStream.rangeClosed(1, rows).mapToObj(i -> new ActionProposal.Item(
                100L + i, "Khách " + i, "Điểm đến " + i, LocalDateTime.of(2026, 11, 28, 15, 0), 2)).toList();
        return replyOf(new ActionProposal(CARD_ID, ActionProposal.ASSIGN_REQUIREMENTS, 14L, "TRIP-2026-1101", null,
                true, items));
    }

    private static List<String> failuresOf(JsonNode testCase, AssistantLink navigate) {
        List<String> failures = new ArrayList<>();
        AssistantReply reply = new AssistantReply("c_test", "17", "ok", List.of(), List.of(), navigate, null,
                Handoff.none(), TokenUsage.ZERO);
        AssistantEvalTest.checkOpened(testCase, reply, failures);
        return failures;
    }

    private static JsonNode parse(String json) {
        return JSON.readTree(json);
    }

    private static JsonNode cases() throws IOException {
        try (InputStream in = new ClassPathResource("assistant/evals.json").getInputStream()) {
            return JSON.readTree(in).get("cases");
        }
    }

    private static JsonNode caseOf(String id) throws IOException {
        for (JsonNode testCase : cases()) {
            if (id.equals(testCase.get("id").asString())) {
                return testCase;
            }
        }
        throw new AssertionError("evals.json không có ca " + id);
    }

    private static List<String> strings(JsonNode testCase, String field) {
        List<String> out = new ArrayList<>();
        testCase.get(field).forEach(item -> out.add(item.asString()));
        return out;
    }
}
