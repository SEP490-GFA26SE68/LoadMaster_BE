package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Ký hiệu yêu cầu giao do chính lượt này cấp mà mô hình lỡ viết cho người dùng. Bốn dạng đứng cạnh tên khách hay trong
 * ngoặc (ký hiệu trong ngoặc một mình hay cùng mục khác, ký hiệu đứng đầu tên khách, ký hiệu đứng ngay trước ngoặc mở đầu
 * bằng chữ hoa) thì bỏ hẳn. Ký hiệu đã cấp còn sót ở chỗ khác ("R1 và R2 đã đủ kiện", "ref R3", "**R1:** Siêu thị") được
 * thay bằng tên khách của yêu cầu đó. Ký hiệu chưa cấp, dính chữ hay nằm sẵn trong tên khách thì không đụng.
 */
class RefScrubberTest {

    private static final String FALLBACK = "yêu cầu giao";
    /** Ba yêu cầu đã cấp ký hiệu trong lượt và tên khách của chúng. */
    private static final Map<String, String> CUSTOMERS = customers("R1", "Siêu thị Co.op", "R2", "Điện máy Xanh", "R7",
            "Chợ đầu mối Cái Răng");

    /** Đôi một: ký hiệu rồi tên khách ({@code null}: yêu cầu không có tên), theo thứ tự cấp. */
    private static Map<String, String> customers(String... pairs) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put(pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static String strip(String text) {
        return RefScrubber.strip(text, CUSTOMERS, List.of(), FALLBACK);
    }

    private static String strip(String text, Map<String, String> customers, Collection<String> shownTexts) {
        return RefScrubber.strip(text, customers, shownTexts, FALLBACK);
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
                Arguments.of("Co.op (R1) (R2)", "Co.op"),
                // Nhãn ref / ký hiệu trong ngoặc, trong hay ngoài dấu bọc, như (R1)
                Arguments.of("Siêu thị Co.op (ref R1)", "Siêu thị Co.op"),
                Arguments.of("Co.op (Ref R1) hạn 26/11", "Co.op hạn 26/11"),
                Arguments.of("Co.op (ký hiệu R1)", "Co.op"),
                Arguments.of("Co.op (ref   R1).", "Co.op."),
                Arguments.of("Co.op (**ref R1**)", "Co.op"),
                Arguments.of("Co.op (ref **R1**)", "Co.op"),
                Arguments.of("**Co.op** (ref R1)", "**Co.op**"),
                Arguments.of("(ref R1) Siêu thị Co.op", "Siêu thị Co.op"));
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
                Arguments.of("Co.op (R1, khẩn) và Điện máy (R2, thường)", "Co.op (khẩn) và Điện máy (thường)"),
                Arguments.of("Co.op (ký hiệu R1, khẩn)", "Co.op (khẩn)"),
                Arguments.of("Co.op (khẩn, ref R1)", "Co.op (khẩn)"),
                Arguments.of("Co.op (R1, ref R2)", "Co.op"),
                Arguments.of("Co.op (ref R1, ref R2)", "Co.op"),
                Arguments.of("Co.op (ref R1, R9)", "Co.op (R9)"),
                Arguments.of("Co.op (ref R1, 1,5 tấn)", "Co.op (1,5 tấn)"),
                Arguments.of("Co.op (**ref R1**, khẩn)", "Co.op (khẩn)"));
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

    /**
     * Dạng 4: ký hiệu đứng ngay trước ngoặc mở mà bên trong bắt đầu bằng chữ hoa (thường là tên khách): bỏ ký hiệu và
     * khoảng trắng theo sau, ngoặc giữ nguyên.
     */
    static Stream<Arguments> beforeAParenthesisThatStartsWithACapital() {
        return Stream.of(
                Arguments.of("yêu cầu R1 (Siêu thị Co.op Biên Hoà, hạn 26/11) đã quá hạn",
                        "yêu cầu (Siêu thị Co.op Biên Hoà, hạn 26/11) đã quá hạn"),
                Arguments.of("R1 (Siêu thị Co.op)", "(Siêu thị Co.op)"),
                Arguments.of("R1(Siêu thị Co.op)", "(Siêu thị Co.op)"),
                Arguments.of("R1   (Siêu thị Co.op)", "(Siêu thị Co.op)"),
                Arguments.of("R1\t(Siêu thị Co.op)", "(Siêu thị Co.op)"),
                Arguments.of("R1 (Điện máy Xanh)", "(Điện máy Xanh)"),
                Arguments.of("R1 (Đà Nẵng)", "(Đà Nẵng)"),
                Arguments.of("**R1** (Siêu thị Co.op)", "(Siêu thị Co.op)"),
                Arguments.of("**R1 (Siêu thị Co.op)**", "**(Siêu thị Co.op)**"),
                Arguments.of("- R1 (Siêu thị Co.op, khẩn)\n- R2 (Điện máy Xanh)",
                        "- (Siêu thị Co.op, khẩn)\n- (Điện máy Xanh)"),
                Arguments.of("Đưa R1 (Siêu thị Co.op) và R2 (Điện máy Xanh) vào chuyến",
                        "Đưa (Siêu thị Co.op) và (Điện máy Xanh) vào chuyến"),
                Arguments.of("R1 R2 (Siêu thị Co.op)", "(Siêu thị Co.op)"),
                // Ký hiệu nằm trong chính ngoặc đó vẫn bị dạng 2 bỏ như cũ
                Arguments.of("R1 (Siêu thị Co.op, R2)", "(Siêu thị Co.op)"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource({"aloneInParentheses", "withOtherItemsInParentheses", "atTheStartOfAName",
            "beforeAParenthesisThatStartsWithACapital"})
    void theIssuedRefsAreRemovedInTheFourNarrowForms(String text, String expected) {
        assertThat(strip(text)).isEqualTo(expected);
    }

    /**
     * Bước cuối, ký hiệu không đứng cạnh tên khách: thay bằng tên khách của yêu cầu đó (đứng nguyên chữ, không dính chữ,
     * số, gạch nối, gạch dưới, không sau "/"). Câu quanh nó không bị viết lại.
     */
    static Stream<Arguments> replacedByTheName() {
        return Stream.of(
                // Nối bằng "và", sau dấu phẩy, giữa câu, cuối câu, đứng một mình
                Arguments.of("R1 và R2 đã đủ kiện", "Siêu thị Co.op và Điện máy Xanh đã đủ kiện"),
                Arguments.of("Mình soạn R1 và R2 vào chuyến.", "Mình soạn Siêu thị Co.op và Điện máy Xanh vào chuyến."),
                Arguments.of("Gồm R1, R2 và R7.", "Gồm Siêu thị Co.op, Điện máy Xanh và Chợ đầu mối Cái Răng."),
                Arguments.of("Yêu cầu R1", "Yêu cầu Siêu thị Co.op"),
                Arguments.of("Xong, R1.", "Xong, Siêu thị Co.op."),
                Arguments.of("Đã soạn R7. Mình mời bạn kiểm thẻ.", "Đã soạn Chợ đầu mối Cái Răng. Mình mời bạn kiểm thẻ."),
                Arguments.of("R1", "Siêu thị Co.op"),
                Arguments.of("(R1 và R2)", "(Siêu thị Co.op và Điện máy Xanh)"),
                // Sau "/" là địa chỉ hay đường dẫn: không đụng; trước "/" thì vẫn là ký hiệu
                Arguments.of("Gồm R1/R2", "Gồm Siêu thị Co.op/R2"),
                // Sau ký hiệu không phải tên khách, hay xuống dòng mới tới tên
                Arguments.of("R1 siêu thị khác", "Siêu thị Co.op siêu thị khác"),
                Arguments.of("R1\nSiêu thị Co.op", "Siêu thị Co.op\nSiêu thị Co.op"),
                Arguments.of("R1 123", "Siêu thị Co.op 123"),
                Arguments.of("R1:", "Siêu thị Co.op:"),
                Arguments.of("Co.op (R1", "Co.op (Siêu thị Co.op"),
                Arguments.of("Co.op R1)", "Co.op Siêu thị Co.op)"),
                Arguments.of("Đã chọn R1. Siêu thị Co.op được ưu tiên.",
                        "Đã chọn Siêu thị Co.op. Siêu thị Co.op được ưu tiên."),
                // Ngoặc đứng sau mà không phải tên khách: ký hiệu vẫn được thay, ngoặc giữ nguyên
                Arguments.of("R1 (khẩn)", "Siêu thị Co.op (khẩn)"),
                Arguments.of("Xem R1 (khẩn) nhé", "Xem Siêu thị Co.op (khẩn) nhé"),
                Arguments.of("R1 (12 kiện)", "Siêu thị Co.op (12 kiện)"),
                Arguments.of("R1 (", "Siêu thị Co.op ("),
                Arguments.of("R1\n(Siêu thị Co.op)", "Siêu thị Co.op\n(Siêu thị Co.op)"),
                Arguments.of("R1 **(Siêu thị)**", "Siêu thị Co.op **(Siêu thị)**"),
                // "ref", "Ref", "ký hiệu" đứng ngay trước ký hiệu bị bỏ cùng
                Arguments.of("ref R2", "Điện máy Xanh"),
                Arguments.of("Ref R2 đã đủ kiện", "Điện máy Xanh đã đủ kiện"),
                Arguments.of("Đã đưa ref R1 và ref R2 vào thẻ", "Đã đưa Siêu thị Co.op và Điện máy Xanh vào thẻ"),
                Arguments.of("ký hiệu R2 đã đủ kiện", "Điện máy Xanh đã đủ kiện"),
                Arguments.of("Ký hiệu R2 đã đủ kiện", "Điện máy Xanh đã đủ kiện"),
                // Một mình trong ngoặc ("(ref R2)") là dạng 1 và bị bỏ hẳn; còn chữ khác trong ngoặc thì vẫn là thay tên
                Arguments.of("(ref R2 đã đủ)", "(Điện máy Xanh đã đủ)"),
                Arguments.of("ref   R2", "Điện máy Xanh"),
                Arguments.of("ref\tR2", "Điện máy Xanh"),
                // "ref" dính vào chữ khác thì không phải nhãn; chữ khác trước ký hiệu giữ nguyên
                Arguments.of("pref R2", "pref Điện máy Xanh"),
                Arguments.of("preference R2", "preference Điện máy Xanh"),
                Arguments.of("ref: R2", "ref: Điện máy Xanh"),
                Arguments.of("yêu cầu R2", "yêu cầu Điện máy Xanh"),
                // Dấu đậm / nghiêng đúng cặp quanh ký hiệu ở lại quanh tên, kể cả nhãn và dấu phân cách trong dấu bọc
                Arguments.of("**R1** xong", "**Siêu thị Co.op** xong"),
                Arguments.of("Đã đưa **R1** và *R2* vào chuyến", "Đã đưa **Siêu thị Co.op** và *Điện máy Xanh* vào chuyến"),
                Arguments.of("_R1_ và __R2__", "_Siêu thị Co.op_ và __Điện máy Xanh__"),
                Arguments.of("**ref R1:** xong", "**Siêu thị Co.op:** xong"),
                Arguments.of("ref **R1** xong", "**Siêu thị Co.op** xong"),
                Arguments.of("**R1** (khẩn)", "**Siêu thị Co.op** (khẩn)"),
                // Dấu đậm không đúng cặp quanh ký hiệu là của chữ khác: chỉ thay chữ ký hiệu, không đụng tới dấu
                Arguments.of("**Gồm R1 và R2**", "**Gồm Siêu thị Co.op và Điện máy Xanh**"),
                Arguments.of("**R1 xong**", "**Siêu thị Co.op xong**"),
                // Dấu bọc dính chữ khác không đúng cặp quanh ký hiệu: giữ nguyên, không thay và không để dấu lẻ
                Arguments.of("x**R1**", "x**R1**"),
                Arguments.of("**R1**x", "**R1**x"));
    }

    /**
     * Tên khách đứng sát ký hiệu (cả tên thật nằm trong dấu đậm, nghiêng, ngoặc hay nháy): bỏ ký hiệu cùng khoảng trắng và
     * dấu phân cách liền kề, mọi chữ khác giữ đúng như mô hình viết; tên chỉ xuất hiện một lần và dấu đậm không bị lẻ.
     */
    static Stream<Arguments> nameRightNextToTheRef() {
        return Stream.of(
                // Tên đứng sau
                Arguments.of("Đã đưa R1 **Siêu thị Co.op** vào chuyến", "Đã đưa **Siêu thị Co.op** vào chuyến"),
                Arguments.of("R1 *Siêu thị Co.op* gấp", "*Siêu thị Co.op* gấp"),
                Arguments.of("R1: **Siêu thị Co.op** gấp", "**Siêu thị Co.op** gấp"),
                Arguments.of("R1 - **Siêu thị Co.op**", "**Siêu thị Co.op**"),
                Arguments.of("R1 – _Siêu thị Co.op_", "_Siêu thị Co.op_"),
                Arguments.of("**R1** **Siêu thị Co.op**", "**Siêu thị Co.op**"),
                Arguments.of("**R1:** Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("**R1:** siêu thị co.op", "siêu thị co.op"),
                Arguments.of("**R1**: siêu thị co.op", "siêu thị co.op"),
                Arguments.of("**ref R1:** siêu thị co.op", "siêu thị co.op"),
                Arguments.of("ref R1: siêu thị co.op", "siêu thị co.op"),
                Arguments.of("**R1 siêu thị co.op**", "**siêu thị co.op**"),
                Arguments.of("R1 siêu thị co.op", "siêu thị co.op"),
                Arguments.of("R1: siêu thị CO.OP đã đủ kiện", "siêu thị CO.OP đã đủ kiện"),
                Arguments.of("R1 – siêu thị co.op", "siêu thị co.op"),
                Arguments.of("R1 (siêu thị co.op)", "(siêu thị co.op)"),
                Arguments.of("R1 **(Siêu thị Co.op)**", "**(Siêu thị Co.op)**"),
                Arguments.of("R1 ( Siêu thị Co.op)", "( Siêu thị Co.op)"),
                Arguments.of("R1 “Siêu thị Co.op”", "“Siêu thị Co.op”"),
                Arguments.of("R1 \"Siêu thị Co.op\"", "\"Siêu thị Co.op\""),
                Arguments.of("Đã đưa R1 Siêu thị Co.op và R2 Điện máy Xanh", "Đã đưa Siêu thị Co.op và Điện máy Xanh"),
                // Tên đứng trước
                Arguments.of("Siêu thị Co.op R1", "Siêu thị Co.op"),
                Arguments.of("Siêu thị Co.op - R1", "Siêu thị Co.op"),
                Arguments.of("Siêu thị Co.op: R1", "Siêu thị Co.op"),
                Arguments.of("**Siêu thị Co.op** R1 xong", "**Siêu thị Co.op** xong"),
                Arguments.of("**Siêu thị Co.op** - **R1** xong", "**Siêu thị Co.op** xong"),
                Arguments.of("(Siêu thị Co.op) R1 xong", "(Siêu thị Co.op) xong"),
                Arguments.of("“Siêu thị Co.op” R1 xong", "“Siêu thị Co.op” xong"),
                Arguments.of("Đã đưa siêu thị co.op R1 vào chuyến", "Đã đưa siêu thị co.op vào chuyến"),
                // Tên chỉ giống một phần thì không phải tên lặp: ký hiệu vẫn được thay
                Arguments.of("**R1:** siêu thị co.opmart", "**Siêu thị Co.op:** siêu thị co.opmart"),
                Arguments.of("R1: siêu thị khác", "Siêu thị Co.op: siêu thị khác"),
                Arguments.of("Đã đưa Siêu thị Co.opmart R1", "Đã đưa Siêu thị Co.opmart Siêu thị Co.op"));
    }

    /**
     * Dấu bọc quanh ký hiệu phải đúng cặp tối đa ("***R1***" là một dấu bọc, không phải "**" cộng "*"), dấu phân cách có thể
     * cách ra trong dấu bọc, backtick cũng là dấu bọc, và "|" của bảng chỉ được bỏ qua chứ không bị xoá. Ký hiệu dính dấu
     * mà không đúng cặp thì giữ nguyên cả câu, không bao giờ để lại dấu lẻ.
     */
    static Stream<Arguments> markersAroundTheRef() {
        return Stream.of(
                // Dấu bọc tối đa: dấu thừa ngay trước dấu mở hay ngay sau dấu đóng thì không phải dấu bọc của ký hiệu
                Arguments.of("***R1*** Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("Siêu thị Co.op ***R1***", "Siêu thị Co.op"),
                Arguments.of("___R1___ Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("***R1*** xong", "***Siêu thị Co.op*** xong"),
                Arguments.of("Siêu thị Co.op**R1**", "Siêu thị Co.op**R1**"),
                Arguments.of("**R1**Siêu thị Co.op", "**R1**Siêu thị Co.op"),
                Arguments.of("**R1:**siêu thị co.op", "**R1:**siêu thị co.op"),
                Arguments.of("Siêu thị Co.op***R1***", "Siêu thị Co.op***R1***"),
                Arguments.of("****R1**** xong", "****R1**** xong"),
                Arguments.of("**R1*** xong", "**R1*** xong"),
                Arguments.of("***R1** xong", "***R1** xong"),
                Arguments.of("*_R1_* xong", "*_R1_* xong"),
                // Dấu phân cách trong dấu bọc có thể cách ra bằng khoảng trắng
                Arguments.of("**R1 –** Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("*R1 —* Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("*R1 —* xong", "*Siêu thị Co.op —* xong"),
                Arguments.of("**R1 :** xong", "**Siêu thị Co.op :** xong"),
                Arguments.of("**R1  -** xong", "**Siêu thị Co.op  -** xong"),
                // Backtick là dấu bọc của ký hiệu như dấu đậm
                Arguments.of("`R1` Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("Siêu thị Co.op `R1`", "Siêu thị Co.op"),
                Arguments.of("`R1` xong", "`Siêu thị Co.op` xong"),
                Arguments.of("`ref R1:` Siêu thị Co.op", "Siêu thị Co.op"),
                Arguments.of("`R1 xong`", "`Siêu thị Co.op xong`"),
                Arguments.of("``R1`` xong", "``R1`` xong"),
                // "|" của bảng markdown được bỏ qua khi tìm tên, nhưng không bao giờ bị xoá
                Arguments.of("| R1 | Siêu thị Co.op |", "| | Siêu thị Co.op |"),
                Arguments.of("| Siêu thị Co.op | R1 |", "| Siêu thị Co.op | |"),
                Arguments.of("| R1 | xong |", "| Siêu thị Co.op | xong |"),
                Arguments.of("|**R1**|Siêu thị Co.op|", "||Siêu thị Co.op|"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource({"replacedByTheName", "nameRightNextToTheRef", "markersAroundTheRef"})
    void anIssuedRefLeftOverIsReplacedByTheCustomerNameOrDroppedNextToIt(String text, String expected) {
        String out = strip(text);

        assertThat(out).isEqualTo(expected);
        // Dấu đậm / nghiêng / backtick không bao giờ bị lẻ vì bước này: số dấu giữ chẵn lẻ như chữ vào
        for (String mark : List.of("**", "*", "_", "`")) {
            assertThat(count(out, mark) % 2).as(mark).isEqualTo(count(text, mark) % 2);
        }
    }

    /** Đúng các ca điều phối đã nêu, với khách tên "Coop Mart": không ca nào để lại dấu lẻ. */
    @Test
    void theReviewedInputsNeverLeaveALoneMarker() {
        Map<String, String> coop = customers("R1", "Coop Mart");
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("Coop Mart**R1**", "Coop Mart**R1**");
        expected.put("**R1**Coop Mart", "**R1**Coop Mart");
        expected.put("**R1:**coop mart", "**R1:**coop mart");
        expected.put("***R1*** Coop Mart", "Coop Mart");
        expected.put("Coop Mart ***R1***", "Coop Mart");
        expected.put("**R1 –** Coop Mart", "Coop Mart");
        expected.put("*R1 —* X", "*Coop Mart —* X");
        expected.put("`R1` Coop Mart", "Coop Mart");
        expected.put("| R1 | Coop Mart |", "| | Coop Mart |");
        expected.forEach((text, out) -> {
            assertThat(strip(text, coop, List.of())).as(text).isEqualTo(out);
            for (String mark : List.of("**", "`")) {
                assertThat(count(out, mark) % 2).as(text + " " + mark).isZero();
            }
        });
    }

    private static final List<String> WRAPPERS = List.of("", "*", "**", "***", "_", "__", "___", "`");
    private static final List<String> GLUE_BEFORE = List.of("", " ", "x", "-", "/", ":", "|", "(", "“", "_", "*", "`", ".");
    private static final List<String> GLUE_AFTER = List.of("", " ", "x", "-", ":", "|", ")", "”", ".", "_", "*", "`", "5");
    private static final List<String> SEPARATORS = List.of("", ":", " –", " —", "-", " :", "  -");
    private static final List<String> LABELS = List.of("", "ref ", "Ký hiệu ");
    private static final List<String> HEADS = List.of("", "Siêu thị Co.op", "Siêu thị Co.op ", "Đã đưa ", "| ");
    private static final List<String> TAILS = List.of("", "Siêu thị Co.op", " Siêu thị Co.op", " siêu thị co.op",
            "siêu thị co.op", " |", " xong");

    /**
     * Dấu bọc nhân với ký tự dính hai phía, chữ trước và sau; thêm nhãn và dấu phân cách bằng thử ngẫu nhiên với hạt giống
     * cố định: nếu chữ vào có {@code *}, {@code _} và backtick đủ cặp (số ký tự mỗi loại chẵn) thì chữ ra cũng đủ cặp.
     */
    @Test
    void wrappersAndGluedCharactersNeverLeaveALoneMarker() {
        int checked = 0;
        for (String head : HEADS) {
            for (String before : GLUE_BEFORE) {
                for (String wrap : WRAPPERS) {
                    for (String after : GLUE_AFTER) {
                        for (String tail : TAILS) {
                            checked += checkBalanced(head + before + wrap + "R1" + wrap + after + tail);
                        }
                    }
                }
            }
        }
        java.util.Random random = new java.util.Random(20261129L);
        for (int i = 0; i < 40_000; i++) {
            String wrap = pick(random, WRAPPERS);
            checked += checkBalanced(pick(random, HEADS) + pick(random, GLUE_BEFORE) + wrap + pick(random, LABELS) + "R1"
                    + pick(random, SEPARATORS) + wrap + pick(random, GLUE_AFTER) + pick(random, TAILS));
        }
        assertThat(checked).as("số chữ cân dấu đã thử").isGreaterThan(20_000);
    }

    /** Chữ cân dấu thì chữ ra cũng cân dấu; trả 1 khi chữ vào cân dấu (đã kiểm), 0 khi không. */
    private static int checkBalanced(String text) {
        if (!balanced(text)) {
            return 0;
        }
        String out = strip(text);
        assertThat(balanced(out)).as("%s -> %s", text, out).isTrue();
        return 1;
    }

    private static String pick(java.util.Random random, List<String> from) {
        return from.get(random.nextInt(from.size()));
    }

    /**
     * Dấu đậm ({@code **}, {@code __}), dấu nghiêng ({@code *}, {@code _}) và backtick đều có đôi: số lần xuất hiện của từng
     * dấu đậm chẵn, rồi số dấu nghiêng còn lại chẵn ("**Co.op" là một dấu đậm lẻ dù có hai ký tự {@code *}).
     */
    private static boolean balanced(String text) {
        for (String mark : List.of("*", "_")) {
            String bold = mark + mark;
            if (count(text, bold) % 2 != 0 || count(text.replace(bold, ""), mark) % 2 != 0) {
                return false;
            }
        }
        return count(text, "`") % 2 == 0;
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            count++;
        }
        return count;
    }

    /** Mẫu câu, {@code W} là dấu bọc: ký hiệu và tên khách có hay không có dấu bọc đều ra đúng một tên, không dấu lẻ. */
    static Stream<String> templatesWithTheRef() {
        return Stream.of(
                "Đã đưa R1 WSiêu thị Co.opW vào chuyến",
                "R1: WSiêu thị Co.opW gấp",
                "R1 - WSiêu thị Co.opW",
                "WR1W WSiêu thị Co.opW",
                "WR1W: WSiêu thị Co.opW",
                "Wref R1:W siêu thị co.op",
                "WSiêu thị Co.opW R1",
                "WSiêu thị Co.opW - R1",
                "WSiêu thị Co.opW - WR1W xong",
                "R1 W(Siêu thị Co.op)W",
                "R1 W“Siêu thị Co.op”W",
                "Đã đủ WR1W rồi",
                "Wref R1:W đã đủ");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("templatesWithTheRef")
    void whateverTheMarkersTheNameAppearsOnceAndTheMarkersStayInPairs(String template) {
        for (String marker : List.of("", "*", "**", "_", "__")) {
            String text = template.replace("W", marker);
            String out = strip(text);

            assertThat(count(out.toLowerCase(), "siêu thị co.op")).as(text + " -> " + out).isEqualTo(1);
            assertThat(out).as(text + " -> " + out).doesNotContain("R1");
            assertThat(count(out, "**") % 2).as(text + " -> " + out).isZero();
            assertThat(count(out, "_") % 2).as(text + " -> " + out).isZero();
            assertThat(count(out.replace("**", ""), "*") % 2).as(text + " -> " + out).isZero();
        }
    }

    /** Mọi thứ còn lại giữ nguyên, và trả đúng chính chuỗi đã nhận (không dựng chuỗi mới). */
    static Stream<String> leftAsItIs() {
        return Stream.of(
                // Ký hiệu chưa cấp trong lượt này
                "Chợ đầu mối (R9)",
                "R9 Siêu thị Co.op",
                "R15 Siêu thị Co.op",
                "Chợ (R15)",
                "Chợ (R10, khẩn)",
                "Chợ (ref R9)",
                "Chợ (ref R15, khẩn)",
                // Nhãn mà không có ký hiệu, hay dính chữ, không phải mục ký hiệu
                "Chợ (ref)",
                "Chợ (pref R9)",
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
                "r1 (Siêu thị Co.op)",
                // Dính chữ, số, gạch nối hay gạch dưới ở bên phải, và "R1.5" là số thập phân
                "R1-x",
                "R1_x",
                "R15",
                "R1a",
                "R1.5 là hệ số",
                "Hệ số R1.5",
                "R1.50",
                "R9 (Siêu thị Co.op)",
                "R15 (Siêu thị Co.op)",
                "QR1 (Siêu thị Co.op)",
                "PK-R1 (Siêu thị Co.op)",
                // Địa chỉ, đường dẫn hay mã nối bằng "/" "-" "_": ký hiệu nằm trong đó không phải của người dùng
                "https://x/R1",
                "Xem https://app.loadmaster.vn/yeu-cau/R1/chi-tiet",
                "[mở](https://x/R2)",
                "/R1",
                "R1-2",
                "kho-R1",
                // Dấu gạch dưới chỉ ở một phía: dính vào ký hiệu, không phải dấu bọc đúng cặp của nó
                "_R1 xong_",
                "snake_R1",
                "_R1_x",
                // Ngoặc không chứa ký hiệu
                "Co.op (khẩn)",
                "Giá (1,5 tấn)",
                // Không có ký hiệu nào
                "Chào bạn, mình có thể giúp gì?");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("leftAsItIs")
    void anythingElseIsLeftAsItIsAndTheSameInstanceComesBack(String text) {
        assertThat(strip(text)).isSameAs(text);
    }

    @Test
    void aTurnThatIssuedNoRefTouchesNothing() {
        String text = "Co.op (R1, khẩn) và R2 Điện máy Xanh";

        assertThat(RefScrubber.strip(text, Map.of(), List.of(), FALLBACK)).isSameAs(text);
        assertThat(RefScrubber.strip("", CUSTOMERS, List.of(), FALLBACK)).isEmpty();
        assertThat(RefScrubber.strip(null, CUSTOMERS, List.of(), FALLBACK)).isNull();
    }

    @Test
    void onlyTheRefsOfThisTurnAreTouched() {
        Map<String, String> onlyFirst = customers("R1", "Siêu thị Co.op");

        assertThat(strip("Co.op (R1) và Điện máy (R2)", onlyFirst, List.of())).isEqualTo("Co.op và Điện máy (R2)");
        assertThat(strip("Co.op (R2, khẩn)", onlyFirst, List.of())).isEqualTo("Co.op (R2, khẩn)");
        assertThat(strip("R1 và R2 đã đủ kiện", onlyFirst, List.of())).isEqualTo("Siêu thị Co.op và R2 đã đủ kiện");
        assertThat(strip("R2 và R3", onlyFirst, List.of())).isEqualTo("R2 và R3");
    }

    /** Yêu cầu không có tên khách (trống, toàn khoảng trắng) thì ký hiệu thành chữ chung của lượt, theo ngôn ngữ. */
    @Test
    void aRequirementWithoutACustomerNameBecomesThePlainWordForIt() {
        Map<String, String> unnamed = customers("R1", null, "R2", "   ", "R3", "Điện máy Xanh");

        assertThat(strip("R1 và R2 đã đủ kiện, còn R3 thì chưa", unnamed, List.of()))
                .isEqualTo("yêu cầu giao và yêu cầu giao đã đủ kiện, còn Điện máy Xanh thì chưa");
        assertThat(strip("ref R1", unnamed, List.of())).isEqualTo("yêu cầu giao");
        assertThat(RefScrubber.strip("R1 is full", unnamed, List.of(), "the delivery requirement"))
                .isEqualTo("the delivery requirement is full");
    }

    /** Đứng sau chữ "yêu cầu" thì ký hiệu không tên chỉ bị bỏ (cùng một khoảng trắng), không thêm chữ chung lần nữa. */
    @Test
    void aNamelessRefAfterTheWordRequirementIsJustDropped() {
        Map<String, String> unnamed = customers("R3", null, "R4", "Điện máy Xanh");

        assertThat(strip("yêu cầu R3 đã đủ", unnamed, List.of())).isEqualTo("yêu cầu đã đủ");
        assertThat(strip("Yêu cầu giao R3 đã đủ", unnamed, List.of())).isEqualTo("Yêu cầu giao đã đủ");
        assertThat(strip("Đã đủ yêu cầu **R3**.", unnamed, List.of())).isEqualTo("Đã đủ yêu cầu.");
        assertThat(RefScrubber.strip("the requirement R3 is complete", unnamed, List.of(), "the delivery requirement"))
                .isEqualTo("the requirement is complete");
        assertThat(RefScrubber.strip("Requirement R3 is complete", unnamed, List.of(), "the delivery requirement"))
                .isEqualTo("Requirement is complete");
        // Chữ khác đứng trước thì vẫn là chữ chung
        assertThat(strip("Xong R3 rồi", unnamed, List.of())).isEqualTo("Xong yêu cầu giao rồi");
        assertThat(strip("không có yêu cầuR3", unnamed, List.of())).isEqualTo("không có yêu cầuR3");
        // Có tên thì "yêu cầu R4" giữ tên như thường
        assertThat(strip("yêu cầu R4 đã đủ", unnamed, List.of())).isEqualTo("yêu cầu Điện máy Xanh đã đủ");
    }

    /** Tên khách có {@code $} hay {@code \} được chép nguyên văn, không bị hiểu là nhóm hay ký tự thoát của regex. */
    @Test
    void aCustomerNameWithDollarOrBackslashIsInsertedVerbatim() {
        Map<String, String> tricky = customers("R1", "Kho $1 \\ ${name} Hà Nội", "R2", "A$&B\\\\C");

        assertThat(strip("Đã đủ R1 và R2.", tricky, List.of()))
                .isEqualTo("Đã đủ Kho $1 \\ ${name} Hà Nội và A$&B\\\\C.");
        // Tên đứng sát ký hiệu: so khớp theo chữ, không bao giờ qua regex
        assertThat(strip("Giao R1 **kho $1 \\ ${name} hà nội** xong", tricky, List.of()))
                .isEqualTo("Giao **kho $1 \\ ${name} hà nội** xong");
        assertThat(strip("Giao A$&B\\\\C R2", tricky, List.of())).isEqualTo("Giao A$&B\\\\C");
    }

    /** Tên khách nhiều dòng hay nhiều khoảng trắng thành một dòng gọn, không làm vỡ câu của mô hình. */
    @Test
    void aCustomerNameIsInsertedOnOneLine() {
        Map<String, String> spread = customers("R1", "  Siêu thị\n  Co.op  ");

        assertThat(strip("Đã đủ R1.", spread, List.of())).isEqualTo("Đã đủ Siêu thị Co.op.");
    }

    /**
     * Ký hiệu đã nằm sẵn trong tên khách hay điểm đến của một dòng đã cấp ký hiệu ("Kho R1") là chữ thật: thay nó sẽ
     * làm hỏng chính cái tên mô hình viết lại. Ký hiệu đó giữ nguyên ở bước này; ký hiệu khác vẫn được thay.
     */
    @Test
    void aRefThatIsPartOfAShownNameOrDestinationIsLeftAlone() {
        Map<String, String> khoR1 = customers("R1", "Siêu thị Co.op", "R2", "Kho R1");

        assertThat(strip("Giao Kho R1 và R2 đủ kiện", khoR1, List.of("Siêu thị Co.op", "Kho R1")))
                .isEqualTo("Giao Kho R1 và Kho R1 đủ kiện");
        // Điểm đến của dòng khác cũng tính, và ký hiệu nằm trong chữ khác của tên thì không
        Map<String, String> byDestination = customers("R1", "Siêu thị Co.op", "R2", "Điện máy Xanh");
        assertThat(strip("R1 và R2", byDestination, List.of("Siêu thị Co.op", "Điện máy Xanh", "Kho R1 Bình Dương")))
                .isEqualTo("R1 và Điện máy Xanh");
        assertThat(strip("R1 và R2", byDestination, List.of("Siêu thị Co.op", "Điện máy Xanh", "Kho QR1 Bình Dương",
                "Kho R15", "Kho R1.5")))
                .isEqualTo("Siêu thị Co.op và Điện máy Xanh");
        // Bốn dạng đầu vẫn chạy như cũ với ký hiệu đó: chỉ bước thay tên bị chặn
        assertThat(strip("Siêu thị Co.op (R1) và Điện máy Xanh (R2)", byDestination,
                List.of("Kho R1 Bình Dương"))).isEqualTo("Siêu thị Co.op và Điện máy Xanh");
    }

    /** Một ký hiệu có thể là tên của chính nó ("R1" là tên khách): không thay, để khỏi lặp vô nghĩa. */
    @Test
    void aCustomerCalledLikeItsOwnRefIsLeftAlone() {
        Map<String, String> selfNamed = customers("R1", "R1", "R2", "Điện máy Xanh");

        assertThat(strip("R1 và R2", selfNamed, List.of("R1", "Điện máy Xanh"))).isEqualTo("R1 và Điện máy Xanh");
    }

    /** Còn lại toàn dấu câu sau khi bỏ ký hiệu thì coi như trống, để chỗ gọi dùng câu thay thế. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"(R7).", "(R1, R2)!", "(R1), (R2).", "**(R7)**.", "(R7) 👍", "(ref R7).", "(ref R1, ký hiệu R2)!"})
    void whatIsLeftWithoutAnyLetterOrDigitIsBlank(String text) {
        assertThat(strip(text)).isEmpty();
    }

    @Test
    void aTextThatHadNoRefToStripIsNeverTurnedBlank() {
        String punctuation = "...";

        assertThat(strip(punctuation)).isSameAs(punctuation);
        assertThat(strip("Co.op (R1).")).isEqualTo("Co.op.");
        assertThat(strip("(R7) 5")).isEqualTo("5");
    }

    /** Dãy khoảng trắng dài không có ngoặc theo sau không được làm tốn thời gian theo bình phương độ dài. */
    @Test
    void aLongRunOfWhitespaceIsScannedInLinearTime() {
        String spaces = " ".repeat(20_000);
        String tabs = "\t".repeat(20_000);
        String noGroup = "Co.op" + spaces + "xong" + tabs + "hết";
        String group = "Co.op" + spaces + "(R1)";
        String tabbedGroup = "Co.op" + tabs + "(R1)";
        String afterRef = "R1" + spaces + "xong";
        String beforeRef = "ref" + spaces + "R1";

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertThat(strip(noGroup)).isSameAs(noGroup);
            assertThat(strip(group)).isEqualTo("Co.op");
            assertThat(strip(tabbedGroup)).isEqualTo("Co.op");
            assertThat(strip(afterRef)).isEqualTo("Siêu thị Co.op" + spaces + "xong");
            assertThat(strip(beforeRef)).isEqualTo("Siêu thị Co.op");
        });
    }

    /** Nhiều ký hiệu trong một chữ dài, và tên khách dài gần khớp lặp đi lặp lại, vẫn tuyến tính theo độ dài chữ. */
    @Test
    void manyRefsAndANearMatchingLongNameAreScannedInLinearTime() {
        String many = "xin R1, R2 và R7. ".repeat(10_000);
        String longName = "a".repeat(250);
        Map<String, String> nearMatch = customers("R1", longName);
        String nearMiss = ("R1 " + "a".repeat(249) + "b ").repeat(2_000);

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertThat(strip(many)).startsWith("xin Siêu thị Co.op, Điện máy Xanh và Chợ đầu mối Cái Răng. xin ")
                    .doesNotContain("R1").doesNotContain("R2").doesNotContain("R7");
            assertThat(strip(nearMiss, nearMatch, List.of(longName))).startsWith(longName + " " + "a".repeat(249) + "b ")
                    .doesNotContain("R1");
        });
    }

    /** Nhiều ký hiệu có dấu bọc, nhãn và tên đứng sát cả hai phía vẫn tuyến tính, và dấu đậm vẫn đủ cặp. */
    @Test
    void manyWrappedRefsNextToTheirNamesAreScannedInLinearTime() {
        String text = "Đã đưa R1 **Siêu thị Co.op** và **ref R2:** điện máy xanh, rồi Điện máy Xanh - R2. ".repeat(5_000);
        String marks = "**".repeat(20_000) + "R1" + "_".repeat(20_000) + " ref".repeat(5_000) + " R1";

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            String out = strip(text);
            assertThat(out).doesNotContain("R1").doesNotContain("R2").startsWith("Đã đưa **Siêu thị Co.op** và điện máy xanh, rồi Điện máy Xanh. ");
            assertThat(count(out, "**") % 2).isZero();
            assertThat(strip(marks)).endsWith(" Siêu thị Co.op");
        });
    }

    @Test
    void theTurnStripsExactlyTheRefsItIssued() {
        AssistantTurn turn = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withProposals(), "vi", null, false,
                null, List.of());
        String before = "Co.op (R1) và Điện máy (R2)";

        assertThat(turn.withoutIssuedRefs(before)).as("chưa cấp ký hiệu nào").isSameAs(before);

        assertThat(turn.refFor(90417L, "Siêu thị Co.op")).isEqualTo("R1");

        assertThat(turn.withoutIssuedRefs(before)).isEqualTo("Co.op và Điện máy (R2)");
        assertThat(turn.withoutIssuedRefs("Không có ký hiệu nào")).isEqualTo("Không có ký hiệu nào");
    }

    @Test
    void theTurnReplacesTheRefsItIssuedByTheCustomerNameOfThatRequirement() {
        AssistantTurn turn = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withProposals(), "vi", null, false,
                null, List.of());
        turn.refFor(90417L, "Siêu thị Co.op", "Biên Hoà");
        turn.refFor(90418L, "Điện máy Xanh", "Thủ Đức");
        turn.refFor(90419L, "  ", "Dĩ An");

        assertThat(turn.withoutIssuedRefs("R1 và R2 đã đủ kiện, R3 còn thiếu, R4 không có."))
                .isEqualTo("Siêu thị Co.op và Điện máy Xanh đã đủ kiện, yêu cầu giao còn thiếu, R4 không có.");
        assertThat(turn.withoutIssuedRefs("**R1:** Siêu thị Co.op (R2)")).isEqualTo("Siêu thị Co.op");
        // Gọi lại một yêu cầu đã có ký hiệu không đổi ký hiệu, và tên khách có sau thì được ghi nhận
        assertThat(turn.refFor(90419L, "Nhà sách Thủ Đức")).isEqualTo("R3");
        assertThat(turn.withoutIssuedRefs("R3 còn thiếu")).isEqualTo("Nhà sách Thủ Đức còn thiếu");
        // Tên đã có không bị tên trống ghi đè
        assertThat(turn.refFor(90419L, null)).isEqualTo("R3");
        assertThat(turn.withoutIssuedRefs("R3 còn thiếu")).isEqualTo("Nhà sách Thủ Đức còn thiếu");
    }

    @Test
    void theTurnSpeaksTheLanguageOfTheTurnWhenARequirementHasNoName() {
        AssistantTurn english = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withProposals(), "en", null, false,
                null, List.of());
        english.refFor(90417L, null);

        assertThat(english.withoutIssuedRefs("R1 is complete")).isEqualTo("the delivery requirement is complete");
    }

    /** Ký hiệu nằm sẵn trong tên khách hay điểm đến của một dòng của lượt (kể cả dòng khác) thì giữ nguyên. */
    @Test
    void theTurnLeavesARefThatIsPartOfAShownNameOrDestination() {
        AssistantTurn turn = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withProposals(), "vi", null, false,
                null, List.of());
        turn.refFor(90417L, "Siêu thị Co.op", "Kho R1 Biên Hoà");
        turn.refFor(90418L, "Kho R2", "Thủ Đức");

        assertThat(turn.withoutIssuedRefs("R1 và R2 đã đủ kiện")).isEqualTo("R1 và R2 đã đủ kiện");
    }

    /** Dòng đã đưa cho mô hình mà không cấp ký hiệu cũng tính: "Kho R2" ở dòng đó là chữ thật, không phải ký hiệu. */
    @Test
    void theTurnLeavesARefInsideTheTextOfARowThatGotNoRef() {
        AssistantTurn turn = new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withProposals(), "vi", null, false,
                null, List.of());
        turn.refFor(90417L, "Siêu thị Co.op", "Biên Hoà");
        turn.refFor(90418L, "Điện máy Xanh", "Thủ Đức");
        turn.noteShown("Nhà sách Thủ Đức", "Kho R2");

        assertThat(turn.withoutIssuedRefs("Kho R2 đã vào chuyến")).isEqualTo("Kho R2 đã vào chuyến");
        assertThat(turn.withoutIssuedRefs("R1 đã đủ, Kho R2 đã vào chuyến")).isEqualTo("Siêu thị Co.op đã đủ, Kho R2 đã vào chuyến");
    }
}
