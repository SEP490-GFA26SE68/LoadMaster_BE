package fu.se184491.loadmaster_be.service.assistant.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Ký hiệu đơn nhận chuyến ({@code DN1}…) đi qua cùng bộ bỏ ký hiệu như {@code R1}: bốn dạng đứng cạnh tên thì bỏ hẳn, ký hiệu
 * còn sót được thay bằng tên tài xế, và ký hiệu chưa cấp, dính chữ hay nằm sẵn trong chữ thật thì không đụng. Chữ {@code C…}
 * (cửa, kệ, pallet) không bao giờ là ký hiệu, dù đơn nào đã được cấp ký hiệu.
 */
class RefScrubberClaimRefTest {

    private static final String REQUIREMENT_FALLBACK = "yêu cầu giao";
    private static final String CLAIM_FALLBACK = "đơn nhận chuyến";
    /** Hai đơn và một yêu cầu đã cấp ký hiệu trong lượt, kèm tên (tài xế / khách). */
    private static final Map<String, String> ISSUED = issued("DN1", "Trần Minh Khoa", "DN2", "Phạm Văn Tuấn", "R1",
            "Siêu thị Co.op");

    private static Map<String, String> issued(String... pairs) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put(pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static String strip(String text) {
        return RefScrubber.strip(text, ISSUED, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK);
    }

    static Stream<Arguments> droppedNextToTheName() {
        return Stream.of(
                Arguments.of("Trần Minh Khoa (DN1) xin nhận", "Trần Minh Khoa xin nhận"),
                Arguments.of("**Trần Minh Khoa** (DN1)", "**Trần Minh Khoa**"),
                Arguments.of("Trần Minh Khoa (ref DN1).", "Trần Minh Khoa."),
                Arguments.of("Trần Minh Khoa (DN1, 3 điểm)", "Trần Minh Khoa (3 điểm)"),
                Arguments.of("(DN2) Phạm Văn Tuấn", "Phạm Văn Tuấn"),
                Arguments.of("DN1 Trần Minh Khoa xin sớm", "Trần Minh Khoa xin sớm"),
                Arguments.of("**DN1:** Trần Minh Khoa", "Trần Minh Khoa"),
                Arguments.of("- DN1: Trần Minh Khoa\n- DN2: Phạm Văn Tuấn", "- Trần Minh Khoa\n- Phạm Văn Tuấn"),
                Arguments.of("đơn DN1 (Trần Minh Khoa, TRIP-1) còn chờ", "đơn (Trần Minh Khoa, TRIP-1) còn chờ"));
    }

    @ParameterizedTest
    @MethodSource("droppedNextToTheName")
    void aClaimRefNextToItsDriverNameIsDropped(String before, String after) {
        assertThat(strip(before)).isEqualTo(after);
    }

    static Stream<Arguments> replacedByTheName() {
        return Stream.of(
                Arguments.of("DN1 và DN2 đang chờ duyệt", "Trần Minh Khoa và Phạm Văn Tuấn đang chờ duyệt"),
                Arguments.of("Duyệt ref DN2 nhé", "Duyệt Phạm Văn Tuấn nhé"),
                Arguments.of("Duyệt **DN2** nhé", "Duyệt **Phạm Văn Tuấn** nhé"),
                Arguments.of("R1 và DN1 cùng chuyến", "Siêu thị Co.op và Trần Minh Khoa cùng chuyến"));
    }

    @ParameterizedTest
    @MethodSource("replacedByTheName")
    void aLeftoverClaimRefBecomesTheDriverName(String before, String after) {
        assertThat(strip(before)).isEqualTo(after);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Pallet DN3 còn trống",
            "Kiện DN9 ở cửa sau",
            "Mã QDN1 và PK-DN1 là của kho",
            "Đường /DN1 không phải ký hiệu",
            "DN15 là pallet, DN1.5 là số",
            "Hạng mục dn1 viết thường",
            "ĐDN1 là mã chi nhánh"})
    void refsNobodyIssuedOrPartOfAnotherWordAreLeftAlone(String text) {
        // Chỉ DN1, DN2 và R1 đã cấp: DN3, DN9, DN15, QDN1, PK-DN1, /DN1, ĐDN1, DN1.5 và dn1 viết thường không đụng
        assertThat(strip(text)).isEqualTo(text);
    }

    /**
     * Lỗi của bản đầu (tiền tố {@code C}): cửa, kệ, pallet đánh số {@code C1}, {@code C2}… bị đổi thành tên tài xế hay mất mã
     * khi đơn cùng số được cấp ký hiệu. Với tiền tố {@code DN} thì những chữ này không bao giờ là ký hiệu.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "Cửa C2 đang trống.",
            "Kệ C1 Biên Hòa",
            "kệ C10",
            "C1",
            "(C1)",
            "Kho (C2, C3) đã đủ hàng",
            "**C1:** Biên Hòa",
            "C2 Cửa sau, C1 Biên Hòa",
            "Pallet C1 và C2 còn trống, ref C1 là mã kệ"})
    void codesWithTheOldCPrefixAreNeverTouchedWhileDnRefsAreIssued(String text) {
        assertThat(strip(text)).isEqualTo(text);
    }

    @Test
    void aClaimRefInsideATextTheToolShowedStaysWhereItIs() {
        Map<String, String> issued = issued("DN1", "Trần Minh Khoa");

        String out = RefScrubber.strip("Tuyến DN1 đã có người xin, Trần Minh Khoa nhận tuyến DN1", issued,
                List.of("Tuyến DN1 — Biên Hoà"), REQUIREMENT_FALLBACK, CLAIM_FALLBACK);

        assertThat(out).isEqualTo("Tuyến DN1 đã có người xin, Trần Minh Khoa nhận tuyến DN1");
    }

    @Test
    void aNamelessClaimUsesTheClaimWordAndANamelessRequirementUsesTheRequirementWord() {
        Map<String, String> issued = new LinkedHashMap<>();
        issued.put("R1", null);
        issued.put("DN1", null);

        assertThat(RefScrubber.strip("Xem R1 và DN1", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Xem yêu cầu giao và đơn nhận chuyến");
        // Chữ "đơn" đứng sát trước thì không lặp lại
        assertThat(RefScrubber.strip("Duyệt đơn DN1 nhé", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Duyệt đơn nhé");
    }

    /**
     * Mỗi loại ký hiệu có chữ chung riêng. Chữ chung của {@code R} đúng như trước khi có đơn nhận chuyến ("yêu cầu giao",
     * "yêu cầu", "requirement"): "đơn" đứng trước {@code R2} không phải chữ chung của nó, nên "Duyệt đơn R2" vẫn thành
     * "Duyệt đơn yêu cầu giao", không mất chữ nào.
     */
    @Test
    void eachKindHasItsOwnGenericWords() {
        Map<String, String> issued = new LinkedHashMap<>();
        issued.put("R1", null);
        issued.put("R2", null);
        issued.put("DN1", null);

        assertThat(RefScrubber.strip("Duyệt đơn R2", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Duyệt đơn yêu cầu giao");
        assertThat(RefScrubber.strip("Duyệt claim R2", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Duyệt claim yêu cầu giao");
        assertThat(RefScrubber.strip("Duyệt yêu cầu R1", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Duyệt yêu cầu");
        assertThat(RefScrubber.strip("Approve the requirement R1", issued, List.of(), "the delivery requirement",
                "the trip claim")).isEqualTo("Approve the requirement");
        // Chữ chung của R không phải của đơn nhận chuyến, và ngược lại
        assertThat(RefScrubber.strip("Duyệt yêu cầu DN1", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Duyệt yêu cầu đơn nhận chuyến");
        assertThat(RefScrubber.strip("Duyệt đơn DN1", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Duyệt đơn");
        assertThat(RefScrubber.strip("Approve the trip claim DN1", issued, List.of(), "the delivery requirement",
                "the trip claim")).isEqualTo("Approve the trip claim");
    }

    @Test
    void theFourArgumentFormKeepsWorkingForRequirementsOnly() {
        Map<String, String> issued = issued("R1", "Siêu thị Co.op");

        assertThat(RefScrubber.strip("Siêu thị Co.op (R1) và pallet C1", issued, List.of(), REQUIREMENT_FALLBACK))
                .isEqualTo("Siêu thị Co.op và pallet C1");
    }

    @Test
    void aLongRunOfClaimRefsStaysLinear() {
        String text = "DN1 ".repeat(20_000) + "(DN2) ".repeat(20_000);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> strip(text));
    }
}
