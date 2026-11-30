package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn.ClaimRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ký hiệu đơn nhận chuyến ({@code C1}, {@code C2}…) song song với ký hiệu yêu cầu giao ({@code R1}…): đánh số riêng, đổi về
 * đơn qua {@code claimOf}, và chỉ ký hiệu do chính lượt này cấp mới bị bỏ khỏi câu trả lời — mã kiện hay mã pallet viết
 * {@code C1} thì giữ nguyên.
 */
class AssistantTurnClaimRefTest {

    private static AssistantTurn turn(String locale) {
        return new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withCards(), locale, 42L, false, null, List.of());
    }

    private static AssistantTurn turn() {
        return turn("vi");
    }

    @Test
    void claimsAreNumberedFromC1InTheOrderTheyAreIssuedAndTheSameClaimKeepsItsRef() {
        AssistantTurn turn = turn();

        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("C1");
        assertThat(turn.claimRefFor(502L, "TRIP-2", "Phạm Văn Tuấn")).isEqualTo("C2");
        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("C1");
        assertThat(turn.claimRefFor(503L, "TRIP-1", null)).isEqualTo("C3");
    }

    @Test
    void claimNumbersAreIndependentOfRequirementNumbers() {
        AssistantTurn turn = turn();

        assertThat(turn.refFor(90417L, "Siêu thị Co.op")).isEqualTo("R1");
        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("C1");
        assertThat(turn.refFor(90418L, "Điện máy Xanh")).isEqualTo("R2");
        assertThat(turn.claimRefFor(502L, "TRIP-1", "Phạm Văn Tuấn")).isEqualTo("C2");

        assertThat(turn.requirementOf("R1")).contains(90417L);
        assertThat(turn.requirementOf("C1")).as("C không phải ký hiệu yêu cầu").isEmpty();
        assertThat(turn.claimOf("R1")).as("R không phải ký hiệu đơn").isEmpty();
    }

    @Test
    void claimOfGivesBackTheClaimWithItsTripAndDriverAndNothingForStrangers() {
        AssistantTurn turn = turn();
        turn.claimRefFor(501L, "TRIP-2026-0914", "Trần Minh Khoa");

        assertThat(turn.claimOf("C1")).contains(new ClaimRef(501L, "TRIP-2026-0914", "Trần Minh Khoa"));
        for (String stranger : new String[]{"C2", "C0", "c1", "C1 ", "C01", "QC1", "R1", "", "501"}) {
            assertThat(turn.claimOf(stranger)).as("'%s'", stranger).isEmpty();
        }
        assertThat(turn.claimOf(null)).isEmpty();
    }

    @Test
    void aClaimRefIsNeverSeededFromMemoryAndSeedingKeepsRequirementRefsOnly() {
        AssistantTurn turn = turn();

        assertThat(turn.seedRef("C1", 501L, "Trần Minh Khoa", null)).isFalse();
        assertThat(turn.claimOf("C1")).isEmpty();
        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("C1");
    }

    @Test
    void issuedClaimRefsAreStrippedFromTheAnswerLikeRequirementRefs() {
        AssistantTurn turn = turn();
        turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa");
        turn.claimRefFor(502L, "TRIP-1", "Phạm Văn Tuấn");
        turn.refFor(90417L, "Siêu thị Co.op");

        assertThat(turn.withoutIssuedRefs("Trần Minh Khoa (C1) và Phạm Văn Tuấn (C2) đang xin nhận chuyến."))
                .isEqualTo("Trần Minh Khoa và Phạm Văn Tuấn đang xin nhận chuyến.");
        assertThat(turn.withoutIssuedRefs("C1 Trần Minh Khoa xin sớm hơn."))
                .isEqualTo("Trần Minh Khoa xin sớm hơn.");
        assertThat(turn.withoutIssuedRefs("C2 xin chuyến này, còn R1 đã vào chuyến."))
                .isEqualTo("Phạm Văn Tuấn xin chuyến này, còn Siêu thị Co.op đã vào chuyến.");
    }

    @Test
    void aRefNobodyIssuedThisTurnIsLeftAloneEvenWhenItLooksLikeOne() {
        AssistantTurn turn = turn();
        turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa");

        assertThat(turn.withoutIssuedRefs("Pallet C2 còn trống, kiện C9 nằm ở cửa sau."))
                .isEqualTo("Pallet C2 còn trống, kiện C9 nằm ở cửa sau.");
        assertThat(turn.withoutIssuedRefs("Mã QC1 và PK-C1 là của kho, C15 là pallet."))
                .isEqualTo("Mã QC1 và PK-C1 là của kho, C15 là pallet.");
    }

    @Test
    void aTurnThatIssuedNothingReturnsTheVeryStringItReceived() {
        AssistantTurn turn = turn();
        String text = "Pallet C1 đã đủ hàng, R1 giữ nguyên.";

        assertThat(turn.withoutIssuedRefs(text)).isSameAs(text);
    }

    @Test
    void aRequirementOnlyTurnDoesNotTouchAPalletCalledC1() {
        AssistantTurn turn = turn();
        turn.refFor(90417L, "Siêu thị Co.op");

        assertThat(turn.withoutIssuedRefs("Pallet C1 đã đủ, R1 còn thiếu."))
                .isEqualTo("Pallet C1 đã đủ, Siêu thị Co.op còn thiếu.");
    }

    @Test
    void textShownByTheClaimToolIsNeverRewrittenEvenWhenItContainsTheRef() {
        AssistantTurn turn = turn();
        turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa");
        // Tên chuyến và ghi chú mà công cụ đã đưa ra: có chữ "C1" thật trong đó
        turn.noteShown("Em nhận tuyến C1 được ạ", "Tuyến C1 — Biên Hoà");

        assertThat(turn.withoutIssuedRefs("Tuyến C1 đã có người xin nhận, em nhận tuyến C1 được ạ."))
                .as("chữ thật có C1 thì C1 còn sót ở chỗ khác không bị thay bằng tên tài xế")
                .isEqualTo("Tuyến C1 đã có người xin nhận, em nhận tuyến C1 được ạ.");
    }

    @Test
    void aClaimWithoutDriverNameGetsAGenericWordInTheTurnsLanguage() {
        AssistantTurn vi = turn("vi");
        vi.claimRefFor(501L, "TRIP-1", null);
        AssistantTurn en = turn("en");
        en.claimRefFor(501L, "TRIP-1", "  ");

        assertThat(vi.withoutIssuedRefs("Duyệt C1 được không?")).isEqualTo("Duyệt đơn nhận chuyến được không?");
        assertThat(en.withoutIssuedRefs("Can I approve C1?")).isEqualTo("Can I approve the trip claim?");
    }

    @Test
    void requirementRefsKeepTheirOwnGenericWord() {
        AssistantTurn turn = turn();
        turn.refFor(90417L, null);
        turn.claimRefFor(501L, "TRIP-1", null);

        assertThat(turn.withoutIssuedRefs("Xem R1 và C1")).isEqualTo("Xem yêu cầu giao và đơn nhận chuyến");
    }
}
