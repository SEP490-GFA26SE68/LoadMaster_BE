package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Tên tiếng Việt của việc trên thẻ và chuẩn hoá {@code nextSteps}: máy chủ chỉ nhận tên loại thẻ, không chữ nào khác. */
class CardLabelsTest {

    @Test
    void everyKnownTypeHasAVietnameseStepName() {
        assertThat(CardLabels.stepName("ASSIGN_REQUIREMENTS")).isEqualTo("đưa yêu cầu giao vào chuyến");
        assertThat(CardLabels.stepName("OPTIMIZE_ROUTE")).isEqualTo("tối ưu tuyến");
        assertThat(CardLabels.stepName("APPROVE_ROUTE")).isEqualTo("duyệt phương án tuyến");
        assertThat(CardLabels.stepName("RUN_OPTIMIZATION")).isEqualTo("chạy tối ưu xếp hàng 3D");
        assertThat(CardLabels.stepName("APPROVE_PLAN")).isEqualTo("duyệt phương án xếp hàng");
        assertThat(CardLabels.stepName("APPROVE_CLAIM")).isEqualTo("duyệt đơn nhận chuyến");
        assertThat(CardLabels.stepName("SOMETHING")).isNull();
        assertThat(CardLabels.stepName(null)).isNull();
    }

    @Test
    void aCardIsDescribedByItsTaskOptionDriverAndTrip() {
        assertThat(CardLabels.describe("OPTIMIZE_ROUTE", null, null, "TRIP-1")).isEqualTo("tối ưu tuyến cho chuyến TRIP-1");
        assertThat(CardLabels.describe("APPROVE_ROUTE", "B", null, "TRIP-1"))
                .isEqualTo("duyệt phương án tuyến B cho chuyến TRIP-1");
        assertThat(CardLabels.describe("APPROVE_PLAN", "C", null, "TRIP-1"))
                .isEqualTo("duyệt phương án xếp hàng C cho chuyến TRIP-1");
        assertThat(CardLabels.describe("RUN_OPTIMIZATION", null, null, "TRIP-1"))
                .isEqualTo("chạy tối ưu xếp hàng 3D cho chuyến TRIP-1");
        assertThat(CardLabels.describe("APPROVE_CLAIM", null, "\"Nguyễn Văn An\"", "TRIP-1"))
                .isEqualTo("duyệt đơn nhận chuyến của tài xế \"Nguyễn Văn An\" cho chuyến TRIP-1");
    }

    @Test
    void aMissingOptionOrTripIsLeftOutNotInvented() {
        assertThat(CardLabels.describe("APPROVE_PLAN", null, null, null)).isEqualTo("duyệt phương án xếp hàng cho một chuyến");
        assertThat(CardLabels.describe("OPTIMIZE_ROUTE", "B", "\"x\"", null)).isEqualTo("tối ưu tuyến cho một chuyến");
    }

    @Test
    void aCardWithoutASingleTaskTypeHasNoDescription() {
        assertThat(CardLabels.describe("ASSIGN_REQUIREMENTS", null, null, "TRIP-1")).isNull();
        assertThat(CardLabels.describe("RUN\nOPTIMIZATION", null, null, "TRIP-1")).isNull();
        assertThat(CardLabels.describe(null, null, null, "TRIP-1")).isNull();
    }

    @Test
    void nextStepsKeepOnlyKnownTypesInOrderWithoutDuplicatesAndAtMostFour() {
        assertThat(CardLabels.nextSteps(Arrays.asList(" approve_route ", "RUN_OPTIMIZATION", "RUN_OPTIMIZATION", "HACK",
                null, "", "APPROVE_PLAN", "APPROVE_CLAIM", "OPTIMIZE_ROUTE"), null))
                .containsExactly("APPROVE_ROUTE", "RUN_OPTIMIZATION", "APPROVE_PLAN", "APPROVE_CLAIM");
    }

    @Test
    void nextStepsDropTheCardsOwnType() {
        assertThat(CardLabels.nextSteps(List.of("OPTIMIZE_ROUTE", "APPROVE_ROUTE", "OPTIMIZE_ROUTE"), "OPTIMIZE_ROUTE"))
                .containsExactly("APPROVE_ROUTE");
    }

    @Test
    void noNextStepsGivesAnEmptyList() {
        assertThat(CardLabels.nextSteps(null, "APPROVE_PLAN")).isEmpty();
        assertThat(CardLabels.nextSteps(List.of(), null)).isEmpty();
        assertThat(CardLabels.nextSteps(List.of("nope", "  "), null)).isEmpty();
    }

    // ---- Chữ đưa cho mô hình: tóm tắt trạng thái và những gì người dùng thấy trên thẻ (không mã số nào) ----

    @Test
    void everyStatusAModelCanGetHasVietnameseTextWithoutTheRawCode() {
        for (String status : List.of("LIMIT_REACHED", "TRIP_NOT_FOUND", "TRIP_NOT_EDITABLE", "NO_STOPS",
                "MISSING_COORDINATES", "NO_OPTION", "ALREADY_APPROVED", "NOT_PLANNED", "NO_PACKAGES", "NO_VEHICLE",
                "RUNNING", "NO_CREDIT", "STALE", "UNKNOWN_REF", "TRIP_HAS_DRIVER")) {
            assertThat(CardLabels.statusText(status)).as(status).isNotBlank().doesNotContain(status)
                    .containsPattern("[à-ỹ]");
        }
        assertThat(CardLabels.statusText("SOMETHING_NEW")).isNull();
        assertThat(CardLabels.statusText(null)).isNull();
    }

    private static ActionProposal card(String type, String warning, Integer cost, Integer balance,
                                       ActionProposal.Detail... details) {
        return new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", type, 7_700_123L, "TRIP-1", null, false, List.of(),
                List.of(details), warning, ActionProposal.Target.ofLoadPlan(3_200_456L), cost, balance, List.of());
    }

    private static ActionProposal.Detail detail(String code, String value) {
        return new ActionProposal.Detail(code, value);
    }

    @Test
    void whatTheUserSeesOnARouteCardIsListedInWordsWithTheWarning() {
        ActionProposal proposal = card("APPROVE_ROUTE", "STALES_PLANS", null, null, detail("OPTION", "B"),
                detail("OBJECTIVE", "AVOID_CONGESTION"), detail("DISTANCE_KM", "38.2"), detail("DURATION_MIN", "95"),
                detail("LATE_STOPS", "2"));

        assertThat(CardLabels.onCard(proposal)).containsExactly("phương án B", "mục tiêu tránh kẹt xe",
                "quãng đường 38.2 km", "thời gian chạy xe 95 phút", "2 điểm trễ hạn",
                "cảnh báo: duyệt tuyến này làm các phương án xếp hàng của chuyến thành lỗi thời");
    }

    @Test
    void whatTheUserSeesOnAnOptimizationCardIncludesTheCostAndBalance() {
        ActionProposal proposal = card("RUN_OPTIMIZATION", "USES_CREDIT", 2, 10, detail("STOPS", "4"),
                detail("PACKAGES", "12"), detail("VEHICLE", "Hino 500 (51C-123.45)"),
                detail("DEPARTURE", "2026-11-28T07:30:00"));

        assertThat(CardLabels.onCard(proposal)).containsExactly("4 điểm giao", "12 kiện",
                "xe \"Hino 500 (51C-123.45)\"", "xuất phát 07:30 28/11/2026", "tốn 2 credit, số dư 10");
    }

    @Test
    void anUnknownBalanceIsNotInventedOnTheCard() {
        assertThat(CardLabels.onCard(card("RUN_OPTIMIZATION", "USES_CREDIT", 2, null))).containsExactly("tốn 2 credit");
    }

    @Test
    void whatTheUserSeesOnAPlanOrClaimCard() {
        assertThat(CardLabels.onCard(card("APPROVE_PLAN", "NO_UNDO", null, null, detail("OPTION", "C"),
                detail("VOLUME_PERCENT", "78.5"), detail("PLACED", "12"), detail("UNPLACED", "1"),
                detail("REHANDLING", "2"))))
                .containsExactly("phương án C", "thể tích sử dụng 78.5%", "12 kiện đã xếp", "1 kiện chưa xếp",
                        "2 lần dỡ-xếp lại", "cảnh báo: duyệt xong không hoàn tác được");
        assertThat(CardLabels.onCard(card("APPROVE_CLAIM", null, null, null, detail("DRIVER", "Nguyễn Văn An"),
                detail("STOPS", "4")))).containsExactly("tài xế \"Nguyễn Văn An\"", "4 điểm giao");
    }

    @Test
    void aDetailTheModelHasNoWordsForIsLeftOutRatherThanShownRaw() {
        assertThat(CardLabels.onCard(card("APPROVE_ROUTE", null, null, null, detail("OBJECTIVE", "HACK"),
                detail("DEPARTURE", "not a date"), detail("SOMETHING_NEW", "x")))).isEmpty();
    }

    @Test
    void theSummaryOfAProposedCardNamesWhatWasPreparedAndThatTheUserMustConfirm() {
        ActionProposal proposal = card("APPROVE_PLAN", "NO_UNDO", null, null, detail("OPTION", "B"));

        assertThat(CardLabels.summary(CardDraft.proposed(proposal)))
                .isEqualTo("đã soạn thẻ duyệt phương án xếp hàng B cho chuyến TRIP-1, chờ người dùng bấm Xác nhận");
        assertThat(CardLabels.summary(CardDraft.of("STALE"))).isEqualTo(CardLabels.statusText("STALE"));
        assertThat(CardLabels.summary(CardDraft.of("SOMETHING_NEW"))).isEmpty();
    }

    /**
     * Điều thẻ không nói được (từ vựng cảnh báo của ứng dụng đóng) thì nằm ở câu tóm tắt cho mô hình, để mô hình nói với người
     * dùng trước khi họ bấm; một ghi chú lạ không bao giờ vào chữ thô.
     */
    @Test
    void aNoteOfTheDraftIsToldToTheModelInTheSummaryButNotListedAsSomethingOnTheCard() {
        ActionProposal proposal = card("APPROVE_PLAN", "NO_UNDO", null, null, detail("OPTION", "B"));
        CardDraft draft = CardDraft.proposed(proposal, List.of(CardDraft.REPLACES_APPROVED_PLAN, "SOMETHING_NEW"));

        String summary = CardLabels.summary(draft);

        assertThat(summary).startsWith("đã soạn thẻ duyệt phương án xếp hàng B cho chuyến TRIP-1, chờ người dùng bấm "
                        + "Xác nhận; lưu ý: ")
                .contains("đang có một phương án xếp hàng đã duyệt").contains("thay nó bằng phương án này")
                .doesNotContain("REPLACES").doesNotContain("SOMETHING_NEW");
        assertThat(CardLabels.onCard(proposal)).noneMatch(line -> line.contains("thay"));
    }

    @Test
    void aProposedCardWithoutNotesHasTheUnchangedSummary() {
        ActionProposal proposal = card("APPROVE_PLAN", "NO_UNDO", null, null, detail("OPTION", "B"));

        assertThat(CardLabels.summary(CardDraft.proposed(proposal)))
                .isEqualTo("đã soạn thẻ duyệt phương án xếp hàng B cho chuyến TRIP-1, chờ người dùng bấm Xác nhận");
        assertThat(CardDraft.proposed(proposal).notes()).isEmpty();
        assertThat(new CardDraft("PROPOSED", proposal).notes()).isEmpty();
    }

    @Test
    void theModelNeverGetsAnInternalIdFromTheTextsItIsGiven() {
        ActionProposal proposal = card("APPROVE_PLAN", "NO_UNDO", null, null, detail("OPTION", "B"));

        String all = CardLabels.summary(CardDraft.proposed(proposal)) + String.join("|", CardLabels.onCard(proposal));

        assertThat(all).doesNotContain("7700123").doesNotContain("3200456").doesNotContain("k_AAAA");
    }
}
