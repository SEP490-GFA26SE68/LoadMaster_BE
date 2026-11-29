package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Bỏ ký hiệu yêu cầu giao do chính lượt này cấp mà mô hình lỡ viết cho người dùng. Chỉ ba dạng: ký hiệu trong ngoặc
 * (một mình hay cùng mục khác), và ký hiệu đứng đầu tên khách. Mọi thứ khác giữ nguyên, kể cả "R1 và R2".
 */
class RefScrubberTest {

    private static final Set<String> ISSUED = Set.of("R1", "R2", "R7");

    private static String strip(String text) {
        return RefScrubber.strip(text, ISSUED);
    }

    /** Dạng 1: {@code (R7)} đứng riêng trong ngoặc; bỏ cả khoảng trắng đứng trước, kể cả trong ký hiệu markdown. */
    static Stream<Arguments> aloneInParentheses() {
        return Stream.of(
                Arguments.of("Chợ đầu mối Cái Răng (R7) hạn 26/11", "Chợ đầu mối Cái Răng hạn 26/11"),
                Arguments.of("Còn lại Chợ đầu mối Cái Răng (R7).", "Còn lại Chợ đầu mối Cái Răng."),
                Arguments.of("**Cái Răng** (R7)", "**Cái Răng**"),
                Arguments.of("**Cái Răng (R7)**", "**Cái Răng**"),
                Arguments.of("*Cái Răng* (R7), hạn 26/11", "*Cái Răng*, hạn 26/11"),
                Arguments.of("__Cái Răng__ (R7)", "__Cái Răng__"),
                Arguments.of("**Cái Răng** **(R7)**", "**Cái Răng**"),
                Arguments.of("**Cái Răng** *(R7)*", "**Cái Răng**"),
                Arguments.of("Cái Răng (**R7**)", "Cái Răng"),
                Arguments.of("Cái Răng (_R7_)", "Cái Răng"),
                Arguments.of("Cái Răng(R7)", "Cái Răng"),
                Arguments.of("Cái Răng   (R7)", "Cái Răng"),
                Arguments.of("(R7) Cái Răng", "Cái Răng"),
                Arguments.of("Dòng đầu\n(R1) Siêu thị Co.op", "Dòng đầu\nSiêu thị Co.op"),
                Arguments.of("- (R1) Siêu thị Co.op\n- (R2) Điện máy Xanh", "- Siêu thị Co.op\n- Điện máy Xanh"),
                Arguments.of("Co.op (R1) và Điện máy (R2) xong", "Co.op và Điện máy xong"),
                Arguments.of("(R1) (R2) Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("Co.op (R1) (R2)", "Co.op"));
    }

    /** Dạng 2: ký hiệu cùng mục khác trong ngoặc: bỏ ký hiệu và dấu phẩy kèm theo; hết mục thì bỏ cả ngoặc. */
    static Stream<Arguments> withOtherItemsInParentheses() {
        return Stream.of(
                Arguments.of("Co.op (R1, khẩn)", "Co.op (khẩn)"),
                Arguments.of("Co.op (khẩn, R1)", "Co.op (khẩn)"),
                Arguments.of("Co.op (khẩn, R1, 12 kiện)", "Co.op (khẩn, 12 kiện)"),
                Arguments.of("Co.op (R1, R2)", "Co.op"),
                Arguments.of("Co.op và Điện máy (R1, R2).", "Co.op và Điện máy."),
                Arguments.of("Co.op (R1, 1,5 tấn)", "Co.op (1,5 tấn)"),
                Arguments.of("Co.op (**R1**, khẩn)", "Co.op (khẩn)"),
                Arguments.of("Co.op (R1, R9)", "Co.op (R9)"),
                Arguments.of("Co.op (R1, khẩn) và Điện máy (R2, thường)", "Co.op (khẩn) và Điện máy (thường)"));
    }

    /** Dạng 3: ký hiệu đứng đầu tên khách (theo sau là chữ hoa), kèm dấu phân cách. */
    static Stream<Arguments> atTheStartOfAName() {
        return Stream.of(
                Arguments.of("R1 Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("R1: Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("R1 - Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("R1 – Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("R1 — Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("R1-Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("R1. Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("R1 Điện máy Xanh", "Điện máy Xanh"),
                Arguments.of("**R1** Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("*R1* Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("**R1 Siêu thị Co.op**", "**Siêu thị Co.op**"),
                Arguments.of("**R1: Siêu thị Co.op**", "**Siêu thị Co.op**"),
                Arguments.of("- R1: Siêu thị Co.op\n- R2: Điện máy Xanh", "- Siêu thị Co.op\n- Điện máy Xanh"),
                Arguments.of("1. R1 Siêu thị Co.op\n2. R2. Điện máy Xanh", "1. Siêu thị Co.op\n2. Điện máy Xanh"),
                Arguments.of("- **R1** Siêu thị Co.op", "- Siêu thị Co.op"),
                Arguments.of("Đưa R1 Siêu thị Co.op và R2 Điện máy Xanh vào chuyến",
                        "Đưa Siêu thị Co.op và Điện máy Xanh vào chuyến"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource({"aloneInParentheses", "withOtherItemsInParentheses", "atTheStartOfAName"})
    void theIssuedRefsAreRemovedOnlyInTheThreeNarrowForms(String text, String expected) {
        assertThat(strip(text)).isEqualTo(expected);
    }

    /** Mọi thứ còn lại giữ nguyên, và trả đúng chính chuỗi đã nhận (không dựng chuỗi mới). */
    static Stream<String> leftAsItIs() {
        return Stream.of(
                // Không viết lại câu: ký hiệu giữa câu, nối bằng "và", sau dấu phẩy, cuối câu
                "R1 và R2",
                "Mình soạn R1 và R2 vào chuyến.",
                "Gồm R1, R2 và R7.",
                "Yêu cầu R1",
                "Xong, R1.",
                "Đã soạn R7. Mình mời bạn kiểm thẻ.",
                "R1",
                // Ký hiệu chưa cấp trong lượt này
                "Chợ đầu mối (R9)",
                "R9 Siêu thị Co.op",
                "R15 Siêu thị Co.op",
                "Chợ (R15)",
                "Chợ (R10, khẩn)",
                // Là một phần của chữ hay mã khác
                "Mã QR1 của kiện",
                "Kiện PK-R1 đã xếp",
                "PK-R1 Siêu thị Co.op",
                "(PK-R1)",
                "QR1 Siêu thị",
                "(QR1, khẩn)",
                "AR1 Siêu thị",
                "R1_x Siêu thị",
                // Viết thường không phải ký hiệu
                "r1 Siêu thị Co.op",
                "(r1)",
                // Sau ký hiệu không phải chữ hoa, hay xuống dòng mới tới chữ hoa
                "R1 siêu thị",
                "R1\nSiêu thị Co.op",
                "R1 123",
                "R1:",
                // Dấu chấm chỉ tính khi ký hiệu mở đầu một dòng hay một mục liệt kê
                "Đã chọn R1. Siêu thị Co.op được ưu tiên.",
                // Ngoặc không chứa ký hiệu hay không phải ngoặc kín
                "Co.op (khẩn)",
                "Co.op (R1",
                "Co.op R1)",
                "Giá (1,5 tấn)");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("leftAsItIs")
    void anythingElseIsLeftAsItIsAndTheSameInstanceComesBack(String text) {
        assertThat(strip(text)).isSameAs(text);
    }

    @Test
    void aTurnThatIssuedNoRefTouchesNothing() {
        String text = "Co.op (R1, khẩn) và R2 Điện máy Xanh";

        assertThat(RefScrubber.strip(text, Set.of())).isSameAs(text);
        assertThat(RefScrubber.strip("", ISSUED)).isEmpty();
        assertThat(RefScrubber.strip(null, ISSUED)).isNull();
    }

    @Test
    void onlyTheRefsOfThisTurnAreRemoved() {
        assertThat(RefScrubber.strip("Co.op (R1) và Điện máy (R2)", Set.of("R1"))).isEqualTo("Co.op và Điện máy (R2)");
        assertThat(RefScrubber.strip("Co.op (R2, khẩn)", Set.of("R1"))).isEqualTo("Co.op (R2, khẩn)");
    }

    @Test
    void theTurnStripsExactlyTheRefsItIssued() {
        AssistantTurn turn = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withProposals(), "vi", null, false,
                null, List.of());
        String before = "Co.op (R1) và Điện máy (R2)";

        assertThat(turn.withoutIssuedRefs(before)).as("chưa cấp ký hiệu nào").isSameAs(before);

        assertThat(turn.refFor(90417L)).isEqualTo("R1");

        assertThat(turn.withoutIssuedRefs(before)).isEqualTo("Co.op và Điện máy (R2)");
        assertThat(turn.withoutIssuedRefs("Không có ký hiệu nào")).isEqualTo("Không có ký hiệu nào");
    }
}
