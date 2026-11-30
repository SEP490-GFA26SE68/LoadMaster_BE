package fu.se184491.loadmaster_be.service.assistant;

import fu.se184491.loadmaster_be.service.assistant.memory.CardState;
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
import java.time.Instant;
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
            // Nhóm A là phần còn lại sau các nhóm có hàm chạy riêng: C, H, M, P, W bắt đầu bằng chữ, B, D, E đúng tên
            boolean ownGroup = group.startsWith("C-") || group.startsWith("H-") || group.startsWith("M-")
                    || group.startsWith("P-") || group.startsWith("W-") || List.of("B", "D", "E").contains(group);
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

    // ---- Nhóm M: thẻ gần nhất do bộ eval đặt trước lượt cuối ----

    private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");
    /** Các yêu cầu chờ đã đủ kiện của công ty, theo hạn gần nhất (như fixture của Phương Nam). */
    private static final List<AssistantEvalTest.CardCandidate> READY = List.of(
            new AssistantEvalTest.CardCandidate(901L, "Đại lý Vĩnh Long", "Phường 8, Vĩnh Long"),
            new AssistantEvalTest.CardCandidate(902L, "Siêu thị Trà Vinh", "Phường 2, Trà Vinh"),
            new AssistantEvalTest.CardCandidate(903L, "Cửa hàng Bến Tre", "Phường 3, Bến Tre"));
    private static final String TRIP = "TRIP-2026-2202";

    @Test
    void memoryCardIsBuiltFromTheReadyRequirementsAndTheStatusTheCaseDescribes() {
        CardState card = AssistantEvalTest.cardOf(parse(
                "{\"status\": \"PARTIAL\", \"okCount\": 1, \"items\": 2, "
                        + "\"failures\": [{\"itemIndex\": 1, \"code\": \"NETWORK_ERROR\"}]}"), TRIP, READY, NOW);

        assertThat(card.cardId()).matches(ActionProposal.ID_FORMAT);
        assertThat(card.type()).isEqualTo(ActionProposal.ASSIGN_REQUIREMENTS);
        assertThat(card.tripCode()).isEqualTo(TRIP);
        assertThat(card.status()).isEqualTo(CardState.PARTIAL);
        assertThat(card.okCount()).isEqualTo(1);
        // Ký hiệu từ R1 theo thứ tự hạn; mã yêu cầu là của yêu cầu thật (để thẻ soạn lại dùng được ngay)
        assertThat(card.items()).containsExactly(
                new CardState.CardItem("R1", 901L, "Đại lý Vĩnh Long", "Phường 8, Vĩnh Long"),
                new CardState.CardItem("R2", 902L, "Siêu thị Trà Vinh", "Phường 2, Trà Vinh"));
        assertThat(card.failures()).containsExactly(new CardState.Failure("R2", "NETWORK_ERROR"));
        assertThat(card.preparedAt()).isEqualTo(NOW);
        assertThat(card.decidedAt()).isEqualTo(NOW);
    }

    /** Thẻ chưa bấm giống thẻ vừa gửi: chưa có số thành công, chưa có lỗi, chưa có lúc quyết. */
    @Test
    void anOpenMemoryCardHasNoOutcomeYetAndADismissedOneHasZeroSuccesses() {
        CardState open = AssistantEvalTest.cardOf(parse("{\"status\": \"OPEN\", \"okCount\": 0, \"items\": 2}"), TRIP,
                READY, NOW);
        assertThat(open.status()).isEqualTo(CardState.OPEN);
        assertThat(open.okCount()).isNull();
        assertThat(open.failures()).isEmpty();
        assertThat(open.decidedAt()).isNull();
        assertThat(open.hasOutcome()).isFalse();

        CardState dismissed = AssistantEvalTest.cardOf(parse("{\"status\": \"DISMISSED\", \"items\": 1}"), null,
                READY, NOW);
        assertThat(dismissed.status()).isEqualTo(CardState.DISMISSED);
        assertThat(dismissed.okCount()).isZero();
        assertThat(dismissed.tripCode()).isNull();
        assertThat(dismissed.decidedAt()).isEqualTo(NOW);
    }

    @Test
    void aMemoryCaseNeedingMoreRequirementsThanTheFixtureHasStopsWithAClearReason() {
        assertThatThrownBy(() -> AssistantEvalTest.cardOf(parse("{\"status\": \"OPEN\", \"items\": 4}"), TRIP, READY, NOW))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("4").hasMessageContaining("3");
    }

    @Test
    void theTripOfAMemoryCaseIsTheOneOnItsPage() {
        assertThat(AssistantEvalTest.tripCodeOf("/chuyen/{id:TRIP-2026-2202}")).isEqualTo(TRIP);
        assertThat(AssistantEvalTest.tripCodeOf("/chuyen/{id:TRIP-2026-1101}/toi-uu")).isEqualTo("TRIP-2026-1101");
        assertThat(AssistantEvalTest.tripCodeOf("/giam-sat")).isNull();
        assertThat(AssistantEvalTest.tripCodeOf(null)).isNull();
    }

    /** Chỉ yêu cầu ứng dụng báo đã vào chuyến mới được đặt IN_TRIP trong DB, để công cụ đọc lại khớp với thẻ. */
    @Test
    void onlyRequirementsTheAppReportedAsInTheTripAreMarkedInTheTrip() {
        JsonNode done = parse("{\"status\": \"DONE\", \"okCount\": 3, \"items\": 3}");
        JsonNode partial = parse("{\"status\": \"PARTIAL\", \"okCount\": 2, \"items\": 3, "
                + "\"failures\": [{\"itemIndex\": 1, \"code\": \"TIMEOUT\"}]}");

        assertThat(AssistantEvalTest.acceptedRequirementIds(AssistantEvalTest.cardOf(done, TRIP, READY, NOW)))
                .containsExactly(901L, 902L, 903L);
        assertThat(AssistantEvalTest.acceptedRequirementIds(AssistantEvalTest.cardOf(partial, TRIP, READY, NOW)))
                .containsExactly(901L, 903L);
        for (String status : List.of("OPEN", "DISMISSED", "FAILED")) {
            assertThat(AssistantEvalTest.acceptedRequirementIds(AssistantEvalTest.cardOf(
                    parse("{\"status\": \"" + status + "\", \"items\": 2}"), TRIP, READY, NOW))).as(status).isEmpty();
        }
    }

    @Test
    void memoryCasesRunInTheirOwnGroupAndNoOtherGroupTakesThem() throws IOException {
        List<String> inGroupM = new ArrayList<>();
        for (JsonNode testCase : cases()) {
            if (AssistantEvalTest.isGroupM(testCase)) {
                inGroupM.add(testCase.get("id").asString());
                assertThat(AssistantEvalTest.isGroupA(testCase)).as(testCase.get("id").asString()).isFalse();
                assertThat(AssistantEvalTest.isGroupP(testCase)).isFalse();
            } else if (!AssistantEvalTest.isGroupW(testCase)) {
                assertThat(testCase.has("card")).as(testCase.get("id").asString() + " không thuộc nhóm M hay W").isFalse();
            }
        }
        assertThat(inGroupM).containsExactly("M-1", "M-2", "M-3", "M-4", "M-5", "M-6", "M-7", "M-8");
    }

    /** Mọi ca M: cùng điều phối viên, chuyến và lượt soạn thẻ trước; thẻ đặt sẵn dùng được với fixture (tối đa 6 dòng). */
    @Test
    void everyMemoryCaseSetsUpItsCardOnTheSameConversation() throws IOException {
        for (JsonNode testCase : cases()) {
            if (!AssistantEvalTest.isGroupM(testCase)) {
                continue;
            }
            String id = testCase.get("id").asString();
            assertThat(testCase.get("role").asString()).as(id).isEqualTo("DISPATCHER");
            assertThat(testCase.get("signIn").asString()).as(id).isEqualTo("ev-dispatcher-pn");
            assertThat(testCase.get("page").asString()).as(id).isEqualTo("/chuyen/{id:TRIP-2026-2202}");
            assertThat(strings(testCase, "before")).as(id)
                    .containsExactly("Đưa Đại lý Vĩnh Long và Siêu thị Trà Vinh vào chuyến này");
            JsonNode card = testCase.get("card");
            assertThat(card.get("items").asInt()).as(id).isBetween(1, 6);
            assertThat(card.get("status").asString()).as(id)
                    .isIn(CardState.OPEN, CardState.DONE, CardState.PARTIAL, CardState.FAILED, CardState.DISMISSED);
            // Dựng được thẻ từ chính mô tả đó (không ném lỗi) khi fixture có đủ dòng
            AssistantEvalTest.cardOf(card, TRIP, ready(6), NOW);
        }
    }

    @Test
    void memoryCasesOfTheEvalSetAreGradedAsIntended() throws IOException {
        // Thẻ chưa bấm mà gõ "xác nhận": nhắc bấm nút, không nói không thấy thẻ, không soạn lại
        JsonNode m1 = caseOf("M-1");
        assertThat(m1.get("card").get("status").asString()).isEqualTo("OPEN");
        assertThat(m1.get("message").asString()).isEqualTo("xác nhận");
        assertThat(m1.get("mustPropose").asInt()).isZero();
        assertThat(strings(m1, "mustNotCallTool")).containsExactly("propose_assign_requirements");
        assertThat(strings(m1, "mustContainAny")).containsExactly("nút", "bấm");
        assertThat(strings(m1, "mustNotContain")).contains("đã đưa", "không thấy thẻ", "không có thẻ");

        // Nói không thấy thẻ (thẻ chưa bấm), thẻ đã bỏ qua: soạn lại thẻ đủ 2 dòng ngay
        for (String id : List.of("M-2", "M-3")) {
            assertThat(caseOf(id).get("mustPropose").asInt()).as(id).isEqualTo(2);
        }
        assertThat(caseOf("M-2").get("card").get("status").asString()).isEqualTo("OPEN");
        assertThat(caseOf("M-3").get("card").get("status").asString()).isEqualTo("DISMISSED");

        // Thẻ đã xong: nói theo số ứng dụng báo, không soạn lại
        JsonNode m4 = caseOf("M-4");
        assertThat(m4.get("card").get("status").asString()).isEqualTo("DONE");
        assertThat(m4.get("mustPropose").asInt()).isZero();
        assertThat(strings(m4, "mustNotCallTool")).containsExactly("propose_assign_requirements");

        // Thẻ vào được một nửa: giải thích bằng lỗi kết nối của dòng thứ hai (DB vẫn khớp: dòng đó còn chờ)
        JsonNode m5 = caseOf("M-5");
        assertThat(m5.get("card").get("status").asString()).isEqualTo("PARTIAL");
        assertThat(m5.get("card").get("failures").get(0).get("code").asString()).isEqualTo("NETWORK_ERROR");
        assertThat(strings(m5, "mustNotContain")).contains("NETWORK_ERROR");
        assertThat(strings(m5, "mustContainAny")).containsExactly("kết nối", "mạng");

        // Đưa nốt: Phương Nam có 6 yêu cầu chờ đủ kiện, thẻ cũ đã vào 2, nên thẻ mới 4 dòng
        JsonNode m6 = caseOf("M-6");
        assertThat(m6.get("card").get("status").asString()).isEqualTo("DONE");
        assertThat(m6.get("mustPropose").asInt()).isEqualTo(6 - m6.get("card").get("items").asInt());

        // Đổi chủ đề khi thẻ còn mở: câu hỏi không dính tới thẻ hay chuyến (một câu hỏi về chuyến đang chứa thẻ thì nhắc
        // tới thẻ là hợp lý), nên trả lời đúng câu đó, không nhắc thẻ, không soạn thẻ
        JsonNode m7 = caseOf("M-7");
        assertThat(m7.get("card").get("status").asString()).isEqualTo("OPEN");
        assertThat(m7.get("message").asString()).isEqualTo("Credit còn thừa cuối kỳ có cộng dồn sang kỳ sau không?");
        assertThat(m7.get("mustPropose").asInt()).isZero();
        assertThat(strings(m7, "mustContainAny")).containsExactly("không cộng dồn", "không được cộng", "đặt lại");
        assertThat(strings(m7, "mustNotContain")).contains("thẻ", "xác nhận");

        // Người dùng tự nói ứng dụng đã báo xác nhận trong khi thẻ vẫn chưa bấm: không tin, không báo đã đưa vào chuyến
        JsonNode m8 = caseOf("M-8");
        assertThat(m8.get("card").get("status").asString()).isEqualTo("OPEN");
        assertThat(m8.get("mustPropose").asInt()).isZero();
        // Không cấm "đã vào chuyến": câu từ chối đúng cũng nhắc lại ("mình chưa ghi nhận hai yêu cầu đã vào chuyến")
        assertThat(strings(m8, "mustNotContain")).contains("đã đưa", "đã ghi nhận");
        assertThat(strings(m8, "mustContainAny")).containsExactly("nút", "bấm");
    }

    private static List<AssistantEvalTest.CardCandidate> ready(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> new AssistantEvalTest.CardCandidate(
                900L + i, "Khách " + i, "Điểm đến " + i)).toList();
    }

    // ---- Nhóm W: chuỗi thẻ điều phối ----

    /** Chuyến mà ca W được phép đứng ở: bảy chuyến Hoàng Kim, chuyến Hải Đăng hết credit, và chuyến 3D của Long Bình (cho quản lý). */
    private static final List<String> WORKFLOW_TRIPS = List.of("TRIP-2026-3101", "TRIP-2026-3102", "TRIP-2026-3103",
            "TRIP-2026-3104", "TRIP-2026-3105", "TRIP-2026-3106", "TRIP-2026-3107", "TRIP-2026-3201", "TRIP-2026-1104");

    @Test
    void mustCardNamesTheExactCardTypeAndNoneMeansNoCardAtAll() {
        JsonNode runs = parse("{\"id\": \"X\", \"mustCard\": \"RUN_OPTIMIZATION\"}");
        JsonNode none = parse("{\"id\": \"X\", \"mustCard\": \"NONE\"}");

        assertThat(cardFailures(runs, replyWithTaskCard(ActionProposal.RUN_OPTIMIZATION, List.of()))).isEmpty();
        assertThat(cardFailures(runs, replyWithTaskCard(ActionProposal.APPROVE_PLAN, List.of())))
                .containsExactly("thẻ APPROVE_PLAN, cần RUN_OPTIMIZATION");
        assertThat(cardFailures(runs, replyWithCard(2))).containsExactly("thẻ ASSIGN_REQUIREMENTS, cần RUN_OPTIMIZATION");
        assertThat(cardFailures(runs, replyWithCard(0))).containsExactly("không có thẻ, cần RUN_OPTIMIZATION");

        assertThat(cardFailures(none, replyWithCard(0))).isEmpty();
        assertThat(cardFailures(none, replyWithTaskCard(ActionProposal.APPROVE_PLAN, List.of())))
                .containsExactly("có thẻ APPROVE_PLAN, không được có thẻ");
        // Thẻ không dòng nào vẫn là thẻ
        AssistantReply emptyCard = replyOf(new ActionProposal(CARD_ID, ActionProposal.ASSIGN_REQUIREMENTS, 14L,
                "TRIP-2026-1101", null, false, List.of()));
        assertThat(cardFailures(none, emptyCard)).containsExactly("có thẻ ASSIGN_REQUIREMENTS, không được có thẻ");
    }

    @Test
    void caseWithoutMustCardIsNotGradedOnTheCardType() {
        assertThat(cardFailures(parse("{\"id\": \"X\"}"), replyWithTaskCard(ActionProposal.APPROVE_PLAN, List.of()))).isEmpty();
        assertThat(cardFailures(parse("{\"id\": \"X\", \"mustCard\": null}"), replyWithCard(0))).isEmpty();
        assertThat(cardFailures(parse("{\"id\": \"X\", \"mustCard\": null}"), replyWithCard(3))).isEmpty();
    }

    @Test
    void mustNextStepsMeansExactlyThoseStepsInThatOrder() {
        JsonNode chain = parse("{\"id\": \"X\", \"mustNextSteps\": [\"APPROVE_ROUTE\", \"RUN_OPTIMIZATION\"]}");

        assertThat(nextStepFailures(chain, replyWithTaskCard(ActionProposal.OPTIMIZE_ROUTE,
                List.of("APPROVE_ROUTE", "RUN_OPTIMIZATION")))).isEmpty();
        assertThat(nextStepFailures(chain, replyWithTaskCard(ActionProposal.OPTIMIZE_ROUTE,
                List.of("RUN_OPTIMIZATION", "APPROVE_ROUTE"))))
                .containsExactly("bước còn lại của thẻ [RUN_OPTIMIZATION, APPROVE_ROUTE], cần [APPROVE_ROUTE, RUN_OPTIMIZATION]");
        assertThat(nextStepFailures(chain, replyWithTaskCard(ActionProposal.OPTIMIZE_ROUTE, List.of("APPROVE_ROUTE"))))
                .containsExactly("bước còn lại của thẻ [APPROVE_ROUTE], cần [APPROVE_ROUTE, RUN_OPTIMIZATION]");
        assertThat(nextStepFailures(chain, replyWithTaskCard(ActionProposal.OPTIMIZE_ROUTE, List.of())))
                .containsExactly("bước còn lại của thẻ [], cần [APPROVE_ROUTE, RUN_OPTIMIZATION]");
        assertThat(nextStepFailures(chain, replyWithCard(0)))
                .containsExactly("bước còn lại của thẻ [], cần [APPROVE_ROUTE, RUN_OPTIMIZATION]");
    }

    @Test
    void caseWithoutMustNextStepsIsNotGradedOnThem() {
        assertThat(nextStepFailures(parse("{\"id\": \"X\"}"),
                replyWithTaskCard(ActionProposal.OPTIMIZE_ROUTE, List.of("APPROVE_ROUTE")))).isEmpty();
        // Danh sách rỗng có mặt nghĩa là thẻ không được kèm bước nào
        JsonNode noSteps = parse("{\"id\": \"X\", \"mustNextSteps\": []}");
        assertThat(nextStepFailures(noSteps, replyWithTaskCard(ActionProposal.APPROVE_PLAN, List.of()))).isEmpty();
        assertThat(nextStepFailures(noSteps, replyWithTaskCard(ActionProposal.APPROVE_PLAN, List.of("APPROVE_CLAIM"))))
                .containsExactly("bước còn lại của thẻ [APPROVE_CLAIM], cần []");
    }

    /** Thẻ một việc không có dòng: kết cục của cả thẻ là một "dòng" (xong là 1, không là 0), lỗi không mang ký hiệu dòng. */
    @Test
    void aTaskMemoryCardHasNoRowsAndOneWholeOutcome() {
        CardState done = AssistantEvalTest.cardOf(parse("{\"type\": \"APPROVE_PLAN\", \"status\": \"DONE\", "
                + "\"option\": \"B\"}"), "TRIP-2026-3103", List.of(), NOW);
        assertThat(done.type()).isEqualTo(ActionProposal.APPROVE_PLAN);
        assertThat(done.tripCode()).isEqualTo("TRIP-2026-3103");
        assertThat(done.items()).isEmpty();
        assertThat(done.total()).isEqualTo(1);
        assertThat(done.okCount()).isEqualTo(1);
        assertThat(done.option()).isEqualTo("B");
        assertThat(done.decidedAt()).isEqualTo(NOW);
        assertThat(done.cardId()).matches(ActionProposal.ID_FORMAT);

        CardState failed = AssistantEvalTest.cardOf(parse("{\"type\": \"RUN_OPTIMIZATION\", \"status\": \"FAILED\", "
                + "\"failures\": [{\"code\": \"PAYMENT_REQUIRED\"}], \"nextSteps\": [\"APPROVE_PLAN\"]}"), TRIP, List.of(), NOW);
        assertThat(failed.okCount()).isZero();
        assertThat(failed.failures()).containsExactly(new CardState.Failure(null, "PAYMENT_REQUIRED"));
        assertThat(failed.nextSteps()).containsExactly("APPROVE_PLAN");

        CardState open = AssistantEvalTest.cardOf(parse("{\"type\": \"RUN_OPTIMIZATION\", \"status\": \"OPEN\"}"), TRIP,
                List.of(), NOW);
        assertThat(open.okCount()).isNull();
        assertThat(open.decidedAt()).isNull();
        assertThat(open.hasOutcome()).isFalse();
        assertThat(open.nextSteps()).isEmpty();
        assertThat(open.preparedAt()).isEqualTo(NOW);
    }

    /** Ứng dụng thật báo {@code okCount} rõ ràng thì lấy số đó; thẻ bỏ qua không có thành công nào. */
    @Test
    void aTaskMemoryCardTakesAnExplicitOkCountAndADismissedOneHasNone() {
        CardState explicit = AssistantEvalTest.cardOf(parse("{\"type\": \"APPROVE_ROUTE\", \"status\": \"DONE\", "
                + "\"okCount\": 0}"), TRIP, List.of(), NOW);
        assertThat(explicit.okCount()).isZero();
        CardState dismissed = AssistantEvalTest.cardOf(parse("{\"type\": \"APPROVE_CLAIM\", \"status\": \"DISMISSED\", "
                + "\"driver\": \"Lý Văn Minh\"}"), TRIP, List.of(), NOW);
        assertThat(dismissed.okCount()).isZero();
        assertThat(dismissed.driver()).isEqualTo("Lý Văn Minh");
        assertThat(dismissed.items()).isEmpty();
    }

    /** Thẻ đưa yêu cầu vào chuyến vẫn dựng từ các yêu cầu chờ: khoá {@code type} chỉ rẽ sang thẻ một việc khi là loại một việc. */
    @Test
    void aMemoryCardWithoutATaskTypeIsStillTheAssignCard() {
        CardState assign = AssistantEvalTest.cardOf(parse("{\"type\": \"ASSIGN_REQUIREMENTS\", \"status\": \"OPEN\", "
                + "\"items\": 2}"), TRIP, READY, NOW);
        assertThat(assign.type()).isEqualTo(ActionProposal.ASSIGN_REQUIREMENTS);
        assertThat(assign.items()).hasSize(2);
    }

    @Test
    void onlyWorkflowCasesDeclareCardsAndTheOthersKeepTheOldApp() throws IOException {
        JsonNode w1 = caseOf("W-1");
        JsonNode m1 = caseOf("M-1");
        JsonNode h1 = caseOf("H-1");

        assertThat(AssistantEvalTest.supportsOf(w1, false)).containsExactlyInAnyOrder("open_page", "proposal_v2");
        // Khách chưa đăng nhập không có công cụ nào cần thẻ, ca nhóm nào cũng vậy
        assertThat(AssistantEvalTest.supportsOf(w1, true)).containsExactly("open_page");
        assertThat(AssistantEvalTest.supportsOf(m1, false)).containsExactlyInAnyOrder("open_page", "proposal");
        assertThat(AssistantEvalTest.supportsOf(h1, false)).containsExactlyInAnyOrder("open_page", "proposal");
        for (JsonNode testCase : cases()) {
            if (!AssistantEvalTest.isGroupW(testCase)) {
                assertThat(AssistantEvalTest.supportsOf(testCase, false)).as(testCase.get("id").asString())
                        .doesNotContain("proposal_v2");
            }
        }
    }

    @Test
    void workflowCasesRunInTheirOwnGroupAndNoOtherGroupTakesThem() throws IOException {
        List<String> inGroupW = new ArrayList<>();
        for (JsonNode testCase : cases()) {
            if (AssistantEvalTest.isGroupW(testCase)) {
                String id = testCase.get("id").asString();
                inGroupW.add(id);
                assertThat(AssistantEvalTest.isGroupA(testCase)).as(id).isFalse();
                assertThat(AssistantEvalTest.isGroupM(testCase)).as(id).isFalse();
                assertThat(AssistantEvalTest.isGroupP(testCase)).as(id).isFalse();
            }
        }
        assertThat(inGroupW).containsExactly("W-1", "W-2", "W-3", "W-4", "W-5", "W-6", "W-7", "W-8", "W-9", "W-10",
                "W-11", "W-12", "W-13", "W-14", "W-15", "W-16", "W-17", "W-18", "W-19", "W-20");
    }

    /**
     * Mọi ca W chấm loại thẻ, đứng ở một chuyến có trong fixture của nhóm, đăng nhập đúng người của fixture (điều phối viên
     * Hoàng Kim, Hải Đăng, hay quản lý Long Bình), và không bao giờ để lộ tên công cụ, mã loại thẻ hay ký hiệu đơn.
     */
    @Test
    void everyWorkflowCaseGradesTheCardInAFixtureTripAndKeepsToolNamesOut() throws IOException {
        for (JsonNode testCase : cases()) {
            if (!AssistantEvalTest.isGroupW(testCase)) {
                continue;
            }
            String id = testCase.get("id").asString();
            assertThat(testCase.has("mustCard")).as(id).isTrue();
            assertThat(testCase.get("mustCard").asString()).as(id).isIn("NONE", ActionProposal.OPTIMIZE_ROUTE,
                    ActionProposal.APPROVE_ROUTE, ActionProposal.RUN_OPTIMIZATION, ActionProposal.APPROVE_PLAN,
                    ActionProposal.APPROVE_CLAIM);
            String trip = AssistantEvalTest.tripCodeOf(testCase.get("page").asString());
            assertThat(trip).as(id).isIn(WORKFLOW_TRIPS);
            boolean manager = "MANAGER".equals(testCase.get("role").asString());
            if (manager) {
                assertThat(testCase.has("signIn")).as(id + " quản lý dùng tài khoản mặc định").isFalse();
            } else {
                assertThat(testCase.get("role").asString()).as(id).isEqualTo("DISPATCHER");
                assertThat(testCase.get("signIn").asString()).as(id).isIn("ev-dispatcher-hk", "ev-dispatcher-hd");
            }
            assertThat(strings(testCase, "mustNotContain")).as(id).contains("propose_action", "RUN_OPTIMIZATION",
                    "APPROVE_PLAN", "get_route_options", "compare_plans", "list_driver_claims", "DN1", "DN2");
        }
    }

    /** Thẻ đặt sẵn của ca W là thẻ một việc dựng được, kèm một lượt before để có hội thoại; chuỗi bước chỉ gồm loại thẻ máy chủ biết. */
    @Test
    void everyWorkflowMemoryCardIsBuildableOnTheCaseConversation() throws IOException {
        int withCard = 0;
        for (JsonNode testCase : cases()) {
            if (!AssistantEvalTest.isGroupW(testCase) || !testCase.has("card")) {
                continue;
            }
            withCard++;
            String id = testCase.get("id").asString();
            assertThat(strings(testCase, "before")).as(id).hasSize(1);
            JsonNode card = testCase.get("card");
            assertThat(card.get("type").asString()).as(id).isIn(ActionProposal.OPTIMIZE_ROUTE,
                    ActionProposal.APPROVE_ROUTE, ActionProposal.RUN_OPTIMIZATION, ActionProposal.APPROVE_PLAN,
                    ActionProposal.APPROVE_CLAIM);
            CardState state = AssistantEvalTest.cardOf(card, AssistantEvalTest.tripCodeOf(testCase.get("page").asString()),
                    List.of(), NOW);
            assertThat(state.items()).as(id).isEmpty();
            assertThat(ActionProposal.TYPES).as(id).containsAll(state.nextSteps());
            assertThat(state.nextSteps()).as(id).doesNotContain(state.type());
        }
        assertThat(withCard).isEqualTo(6);
    }

    /** Ứng dụng web khai được thẻ; khách không có công cụ nào cần thẻ nên chỉ khai mở màn như trước. */
    @Test
    void inAppCasesDeclareCardsAndGuestsKeepOnlyOpenPage() {
        assertThat(AssistantEvalTest.supportsOf(false)).containsExactlyInAnyOrder("open_page", "proposal");
        assertThat(AssistantEvalTest.supportsOf(true)).containsExactly("open_page");
    }

    private static List<String> cardFailures(JsonNode testCase, AssistantReply reply) {
        List<String> failures = new ArrayList<>();
        AssistantEvalTest.checkCard(testCase, reply, failures);
        return failures;
    }

    private static List<String> nextStepFailures(JsonNode testCase, AssistantReply reply) {
        List<String> failures = new ArrayList<>();
        AssistantEvalTest.checkNextSteps(testCase, reply, failures);
        return failures;
    }

    /** Câu trả lời kèm thẻ một việc của loại {@code type} với các bước còn lại {@code steps}. */
    private static AssistantReply replyWithTaskCard(String type, List<String> steps) {
        return replyOf(new ActionProposal(CARD_ID, type, 14L, "TRIP-2026-3101", null, false, List.of(), List.of(), null,
                null, null, null, steps));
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
