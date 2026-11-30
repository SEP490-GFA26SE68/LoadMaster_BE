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
 * Ký hiệu đơn nhận chuyến ({@code C1}…) đi qua cùng bộ bỏ ký hiệu như {@code R1}: bốn dạng đứng cạnh tên thì bỏ hẳn, ký hiệu
 * còn sót được thay bằng tên tài xế, và ký hiệu chưa cấp, dính chữ hay nằm sẵn trong chữ thật thì không đụng.
 */
class RefScrubberClaimRefTest {

    private static final String REQUIREMENT_FALLBACK = "yêu cầu giao";
    private static final String CLAIM_FALLBACK = "đơn nhận chuyến";
    /** Hai đơn và một yêu cầu đã cấp ký hiệu trong lượt, kèm tên (tài xế / khách). */
    private static final Map<String, String> ISSUED = issued("C1", "Trần Minh Khoa", "C2", "Phạm Văn Tuấn", "R1",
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
                Arguments.of("Trần Minh Khoa (C1) xin nhận", "Trần Minh Khoa xin nhận"),
                Arguments.of("**Trần Minh Khoa** (C1)", "**Trần Minh Khoa**"),
                Arguments.of("Trần Minh Khoa (ref C1).", "Trần Minh Khoa."),
                Arguments.of("Trần Minh Khoa (C1, 3 điểm)", "Trần Minh Khoa (3 điểm)"),
                Arguments.of("(C2) Phạm Văn Tuấn", "Phạm Văn Tuấn"),
                Arguments.of("C1 Trần Minh Khoa xin sớm", "Trần Minh Khoa xin sớm"),
                Arguments.of("**C1:** Trần Minh Khoa", "Trần Minh Khoa"),
                Arguments.of("- C1: Trần Minh Khoa\n- C2: Phạm Văn Tuấn", "- Trần Minh Khoa\n- Phạm Văn Tuấn"),
                Arguments.of("đơn C1 (Trần Minh Khoa, TRIP-1) còn chờ", "đơn (Trần Minh Khoa, TRIP-1) còn chờ"));
    }

    @ParameterizedTest
    @MethodSource("droppedNextToTheName")
    void aClaimRefNextToItsDriverNameIsDropped(String before, String after) {
        assertThat(strip(before)).isEqualTo(after);
    }

    static Stream<Arguments> replacedByTheName() {
        return Stream.of(
                Arguments.of("C1 và C2 đang chờ duyệt", "Trần Minh Khoa và Phạm Văn Tuấn đang chờ duyệt"),
                Arguments.of("Duyệt ref C2 nhé", "Duyệt Phạm Văn Tuấn nhé"),
                Arguments.of("Duyệt **C2** nhé", "Duyệt **Phạm Văn Tuấn** nhé"),
                Arguments.of("R1 và C1 cùng chuyến", "Siêu thị Co.op và Trần Minh Khoa cùng chuyến"));
    }

    @ParameterizedTest
    @MethodSource("replacedByTheName")
    void aLeftoverClaimRefBecomesTheDriverName(String before, String after) {
        assertThat(strip(before)).isEqualTo(after);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Pallet C3 còn trống",
            "Kiện C9 ở cửa sau",
            "Mã QC1 và PK-C1 là của kho",
            "Đường /C1 không phải ký hiệu",
            "C15 là pallet, C1.5 là số",
            "Hạng mục c1 viết thường",
            "ĐC1 là mã chi nhánh"})
    void refsNobodyIssuedOrPartOfAnotherWordAreLeftAlone(String text) {
        // Chỉ C1, C2 và R1 đã cấp: C3, C9, C15, QC1, PK-C1, /C1, ĐC1, C1.5 và c1 viết thường không đụng
        assertThat(strip(text)).isEqualTo(text);
    }

    @Test
    void aClaimRefInsideATextTheToolShowedStaysWhereItIs() {
        Map<String, String> issued = issued("C1", "Trần Minh Khoa");

        String out = RefScrubber.strip("Tuyến C1 đã có người xin, Trần Minh Khoa nhận tuyến C1", issued,
                List.of("Tuyến C1 — Biên Hoà"), REQUIREMENT_FALLBACK, CLAIM_FALLBACK);

        assertThat(out).isEqualTo("Tuyến C1 đã có người xin, Trần Minh Khoa nhận tuyến C1");
    }

    @Test
    void aNamelessClaimUsesTheClaimWordAndANamelessRequirementUsesTheRequirementWord() {
        Map<String, String> issued = new LinkedHashMap<>();
        issued.put("R1", null);
        issued.put("C1", null);

        assertThat(RefScrubber.strip("Xem R1 và C1", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Xem yêu cầu giao và đơn nhận chuyến");
        // Chữ "đơn" đứng sát trước thì không lặp lại
        assertThat(RefScrubber.strip("Duyệt đơn C1 nhé", issued, List.of(), REQUIREMENT_FALLBACK, CLAIM_FALLBACK))
                .isEqualTo("Duyệt đơn nhé");
    }

    @Test
    void theFourArgumentFormKeepsWorkingForRequirementsOnly() {
        Map<String, String> issued = issued("R1", "Siêu thị Co.op");

        assertThat(RefScrubber.strip("Siêu thị Co.op (R1) và pallet C1", issued, List.of(), REQUIREMENT_FALLBACK))
                .isEqualTo("Siêu thị Co.op và pallet C1");
    }

    @Test
    void aLongRunOfClaimRefsStaysLinear() {
        String text = "C1 ".repeat(20_000) + "(C2) ".repeat(20_000);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> strip(text));
    }
}
