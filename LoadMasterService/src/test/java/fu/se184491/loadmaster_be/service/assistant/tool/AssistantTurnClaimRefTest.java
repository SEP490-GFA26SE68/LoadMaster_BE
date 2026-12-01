package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn.ClaimRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ký hiệu đơn nhận chuyến ({@code DN1}, {@code DN2}…) song song với ký hiệu yêu cầu giao ({@code R1}…): đánh số riêng, đổi về
 * đơn qua {@code claimOf}, và chỉ ký hiệu do chính lượt này cấp mới bị bỏ khỏi câu trả lời. Chữ {@code C…} (cửa C2, kệ C1,
 * pallet C10) không bao giờ là ký hiệu nên không bao giờ bị đụng, dù đơn nào đã được cấp ký hiệu.
 */
class AssistantTurnClaimRefTest {

    private static AssistantTurn turn(String locale) {
        return new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withCards(), locale, 42L, false, null, List.of());
    }

    private static AssistantTurn turn() {
        return turn("vi");
    }

    /** Lượt đã cấp DN1, DN2 (hai tài xế) và R1 (một yêu cầu): cả hai loại ký hiệu cùng có mặt. */
    private static AssistantTurn issuedTurn() {
        AssistantTurn turn = turn();
        turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa");
        turn.claimRefFor(502L, "TRIP-1", "Phạm Văn Tuấn");
        turn.refFor(90417L, "Siêu thị Co.op");
        return turn;
    }

    @Test
    void claimsAreNumberedFromDN1InTheOrderTheyAreIssuedAndTheSameClaimKeepsItsRef() {
        AssistantTurn turn = turn();

        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("DN1");
        assertThat(turn.claimRefFor(502L, "TRIP-2", "Phạm Văn Tuấn")).isEqualTo("DN2");
        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("DN1");
        assertThat(turn.claimRefFor(503L, "TRIP-1", null)).isEqualTo("DN3");
    }

    @Test
    void claimNumbersAreIndependentOfRequirementNumbers() {
        AssistantTurn turn = turn();

        assertThat(turn.refFor(90417L, "Siêu thị Co.op")).isEqualTo("R1");
        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("DN1");
        assertThat(turn.refFor(90418L, "Điện máy Xanh")).isEqualTo("R2");
        assertThat(turn.claimRefFor(502L, "TRIP-1", "Phạm Văn Tuấn")).isEqualTo("DN2");

        assertThat(turn.requirementOf("R1")).contains(90417L);
        assertThat(turn.requirementOf("DN1")).as("DN không phải ký hiệu yêu cầu").isEmpty();
        assertThat(turn.claimOf("R1")).as("R không phải ký hiệu đơn").isEmpty();
    }

    @Test
    void claimOfGivesBackTheClaimWithItsTripAndDriverAndNothingForStrangers() {
        AssistantTurn turn = turn();
        turn.claimRefFor(501L, "TRIP-2026-0914", "Trần Minh Khoa");

        assertThat(turn.claimOf("DN1")).contains(new ClaimRef(501L, "TRIP-2026-0914", "Trần Minh Khoa"));
        for (String stranger : new String[]{"DN2", "DN0", "dn1", "DN1 ", "DN01", "ADN1", "C1", "R1", "", "501"}) {
            assertThat(turn.claimOf(stranger)).as("'%s'", stranger).isEmpty();
        }
        assertThat(turn.claimOf(null)).isEmpty();
    }

    @Test
    void theClaimKeepsTheFullDriverNameAsGiven() {
        AssistantTurn turn = turn();
        String fullName = "Nguyễn Trần Phạm Lê Hoàng Quốc Bảo Anh Khôi Nguyên Thành Đạt Gia Huy Minh Triết Vĩnh Phúc An";

        turn.claimRefFor(501L, "TRIP-1", fullName);

        assertThat(turn.claimOf("DN1")).map(ClaimRef::driverName).contains(fullName);
    }

    @Test
    void aClaimRefIsNeverSeededFromMemoryAndSeedingKeepsRequirementRefsOnly() {
        AssistantTurn turn = turn();

        assertThat(turn.seedRef("DN1", 501L, "Trần Minh Khoa", null)).isFalse();
        assertThat(turn.claimOf("DN1")).isEmpty();
        assertThat(turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa")).isEqualTo("DN1");
    }

    @Test
    void issuedClaimRefsAreStrippedFromTheAnswerLikeRequirementRefs() {
        AssistantTurn turn = issuedTurn();

        assertThat(turn.withoutIssuedRefs("Trần Minh Khoa (DN1) và Phạm Văn Tuấn (DN2) đang xin nhận chuyến."))
                .isEqualTo("Trần Minh Khoa và Phạm Văn Tuấn đang xin nhận chuyến.");
        assertThat(turn.withoutIssuedRefs("DN1 Trần Minh Khoa xin sớm hơn."))
                .isEqualTo("Trần Minh Khoa xin sớm hơn.");
        assertThat(turn.withoutIssuedRefs("DN2 xin chuyến này, còn R1 đã vào chuyến."))
                .isEqualTo("Phạm Văn Tuấn xin chuyến này, còn Siêu thị Co.op đã vào chuyến.");
    }

    /** Lỗi của bản đầu (tiền tố C): cửa, kệ, pallet đánh số C1, C2… bị đổi thành tên tài xế hay mất mã. */
    @Test
    void codesThatLookLikeTheOldCPrefixAreNeverTouchedWhileDnRefsAreIssued() {
        AssistantTurn turn = issuedTurn();

        for (String legit : new String[]{
                "Cửa C2 đang trống.",
                "Kệ C1 Biên Hòa",
                "kệ C10",
                "C1",
                "Kho A (C2) đã đủ hàng",
                "C2: Cửa sau, C1 Biên Hòa",
                "Pallet C1 còn trống, kiện C9 ở cửa sau, mã QC1 và PK-C1 là của kho."}) {
            assertThat(turn.withoutIssuedRefs(legit)).as(legit).isEqualTo(legit);
        }
    }

    @Test
    void aRefNobodyIssuedThisTurnIsLeftAloneEvenWhenItLooksLikeOne() {
        AssistantTurn turn = issuedTurn();

        assertThat(turn.withoutIssuedRefs("Mã DN3 là của kho, kiện DN9 nằm ở cửa sau."))
                .isEqualTo("Mã DN3 là của kho, kiện DN9 nằm ở cửa sau.");
        assertThat(turn.withoutIssuedRefs("Mã ADN1 và PK-DN1 là của kho, DN15 là pallet, DN1.5 là số."))
                .isEqualTo("Mã ADN1 và PK-DN1 là của kho, DN15 là pallet, DN1.5 là số.");
    }

    @Test
    void aTurnThatIssuedNothingReturnsTheVeryStringItReceived() {
        AssistantTurn turn = turn();
        String text = "Pallet DN1 đã đủ hàng, R1 giữ nguyên, cửa C2.";

        assertThat(turn.withoutIssuedRefs(text)).isSameAs(text);
    }

    @Test
    void aRequirementOnlyTurnDoesNotTouchACodeCalledDN1() {
        AssistantTurn turn = turn();
        turn.refFor(90417L, "Siêu thị Co.op");

        assertThat(turn.withoutIssuedRefs("Mã DN1 đã đủ, R1 còn thiếu."))
                .isEqualTo("Mã DN1 đã đủ, Siêu thị Co.op còn thiếu.");
    }

    @Test
    void textShownByTheClaimToolIsNeverRewrittenWhenItContainsTheRef() {
        AssistantTurn turn = turn();
        turn.claimRefFor(501L, "TRIP-1", "Trần Minh Khoa");
        // Lời nhắn và tên chuyến công cụ đã đưa ra, có chữ "DN1" thật trong đó
        turn.noteShown("Em nhận tuyến DN1 được ạ", "Tuyến DN1 — Biên Hoà");

        assertThat(turn.withoutIssuedRefs("Tuyến DN1 đã có người xin nhận, em nhận tuyến DN1 được ạ."))
                .as("chữ thật có DN1 thì DN1 còn sót ở chỗ khác cũng không bị thay bằng tên tài xế")
                .isEqualTo("Tuyến DN1 đã có người xin nhận, em nhận tuyến DN1 được ạ.");
    }

    @Test
    void aClaimWithoutDriverNameGetsAGenericWordInTheTurnsLanguage() {
        AssistantTurn vi = turn("vi");
        vi.claimRefFor(501L, "TRIP-1", null);
        AssistantTurn en = turn("en");
        en.claimRefFor(501L, "TRIP-1", "  ");

        assertThat(vi.withoutIssuedRefs("Duyệt DN1 được không?")).isEqualTo("Duyệt đơn nhận chuyến được không?");
        assertThat(en.withoutIssuedRefs("Can I approve DN1?")).isEqualTo("Can I approve the trip claim?");
    }

    @Test
    void requirementRefsKeepTheirOwnGenericWord() {
        AssistantTurn turn = turn();
        turn.refFor(90417L, null);
        turn.claimRefFor(501L, "TRIP-1", null);

        assertThat(turn.withoutIssuedRefs("Xem R1 và DN1")).isEqualTo("Xem yêu cầu giao và đơn nhận chuyến");
    }

    /** Chữ chung "đơn" chỉ thuộc đơn nhận chuyến: ký hiệu R trước đây chưa bao giờ coi "đơn" là chữ chung. */
    @Test
    void theGenericWordsOfOneKindDoNotLeakIntoTheOther() {
        AssistantTurn turn = turn();
        turn.refFor(90417L, null);
        turn.refFor(90418L, null);
        turn.claimRefFor(501L, "TRIP-1", null);

        assertThat(turn.withoutIssuedRefs("Duyệt đơn R2")).isEqualTo("Duyệt đơn yêu cầu giao");
        assertThat(turn.withoutIssuedRefs("Duyệt yêu cầu DN1")).isEqualTo("Duyệt yêu cầu đơn nhận chuyến");
        // Đúng chữ chung của loại mình thì không lặp
        assertThat(turn.withoutIssuedRefs("Duyệt yêu cầu R1")).isEqualTo("Duyệt yêu cầu");
        assertThat(turn.withoutIssuedRefs("Duyệt đơn DN1")).isEqualTo("Duyệt đơn");
    }
}
