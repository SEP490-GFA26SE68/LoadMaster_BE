package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ký hiệu của thẻ gần nhất được nạp lại vào lượt sau ({@code seedRef}): dùng lại được để soạn thẻ, ký hiệu mới cấp tiếp
 * số sau, ký hiệu không phải của thẻ đó hay của lượt này vẫn là lạ.
 */
class AssistantTurnSeedTest {

    private static AssistantTurn turn() {
        return new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withProposals(), "vi", 42L, false, null, List.of());
    }

    @Test
    void aSeededRefMapsBackToItsRequirement() {
        AssistantTurn turn = turn();

        assertThat(turn.seedRef("R1", 90417L, "Siêu thị A", "Biên Hoà")).isTrue();
        assertThat(turn.seedRef("R2", 90418L, null, null)).isTrue();

        assertThat(turn.requirementOf("R1")).contains(90417L);
        assertThat(turn.requirementOf("R2")).contains(90418L);
        assertThat(turn.requirementOf("R3")).isEmpty();
        assertThat(turn.refOf(90417L)).contains("R1");
        assertThat(turn.refOf(5L)).isEqualTo(Optional.empty());
    }

    /** Thẻ cũ giữ R3 và R5 (đã chọn từ danh sách dài): ký hiệu mới phải cấp sau R5, không đụng R3. */
    @Test
    void newRefsContinueAfterTheHighestSeededNumber() {
        AssistantTurn turn = turn();
        turn.seedRef("R5", 90415L, "Siêu thị A", null);
        turn.seedRef("R3", 90413L, "Kho B", null);

        assertThat(turn.refFor(90500L, "Khách mới")).isEqualTo("R6");
        assertThat(turn.refFor(90501L, "Khách nữa")).isEqualTo("R7");
        assertThat(turn.requirementOf("R3")).contains(90413L);
        assertThat(turn.requirementOf("R5")).contains(90415L);
    }

    @Test
    void aTurnWithoutSeedsNumbersFromR1AsBefore() {
        AssistantTurn turn = turn();

        assertThat(turn.refFor(1L, "A")).isEqualTo("R1");
        assertThat(turn.refFor(2L, "B")).isEqualTo("R2");
        assertThat(turn.refFor(1L, "A")).isEqualTo("R1");
    }

    @Test
    void aSeededRequirementKeepsItsRefWhenTheListReturnsItAgain() {
        AssistantTurn turn = turn();
        turn.seedRef("R2", 90418L, "Kho B", "Thủ Đức");

        assertThat(turn.refFor(90418L, "Kho B", "Thủ Đức")).isEqualTo("R2");
        assertThat(turn.refFor(90419L, "Khách mới")).isEqualTo("R3");
    }

    @Test
    void badOrClashingSeedsAreIgnored() {
        AssistantTurn turn = turn();
        turn.seedRef("R1", 90417L, "Siêu thị A", null);

        assertThat(turn.seedRef(null, 1L, "A", null)).isFalse();
        assertThat(turn.seedRef("R2", null, "A", null)).isFalse();
        for (String bad : new String[]{"", "R", "R0", "r2", "R2 ", "R12345", "X2", "R-1", "QR2", "R2\nR3"}) {
            assertThat(turn.seedRef(bad, 2L, "A", null)).as("'%s'", bad).isFalse();
        }
        assertThat(turn.seedRef("R1", 2L, "A", null)).as("ký hiệu đã có").isFalse();
        assertThat(turn.seedRef("R9", 90417L, "A", null)).as("yêu cầu đã có ký hiệu").isFalse();

        assertThat(turn.requirementOf("R1")).contains(90417L);
        assertThat(turn.requirementOf("R2")).isEmpty();
        assertThat(turn.requirementOf("R9")).isEmpty();
        assertThat(turn.refFor(77L, "B")).as("số dòng sai không làm lệch bộ đếm").isEqualTo("R2");
    }

    /** Mô hình đã thấy "R1 Siêu thị A" trong khối ngữ cảnh: nếu lỡ viết lại thì bị bỏ như ký hiệu của chính lượt. */
    @Test
    void seededRefsAreStrippedFromTheModelTextLikeIssuedOnes() {
        AssistantTurn turn = turn();
        turn.seedRef("R1", 90417L, "Siêu thị A", "Biên Hoà");
        turn.seedRef("R2", 90418L, "Kho B", null);

        assertThat(turn.withoutIssuedRefs("Mình sẽ soạn lại cho Siêu thị A (R1); R2 còn lỗi."))
                .isEqualTo("Mình sẽ soạn lại cho Siêu thị A; Kho B còn lỗi.");
        assertThat(turn.withoutIssuedRefs("Còn R9 giữ nguyên")).isEqualTo("Còn R9 giữ nguyên");
    }
}
