package fu.se184491.loadmaster_be.service.cargo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Dấu hàng của phản hồi chỗ xếp: một luật cho Planner, kho và tài xế. */
class CargoMarksTest {

    @Test
    void anUndeclaredPackageOnlyCarriesItsHandlingClass() {
        assertEquals(new CargoMarks("STANDARD", null, null, null), CargoMarks.of("STANDARD", null, null, null, null));
        // Khai "không" cũng như chưa khai: không gửi false.
        assertEquals(new CargoMarks("STANDARD", null, null, null), CargoMarks.of("STANDARD", false, 0, false, null));
    }

    /** Dễ vỡ theo loại hàng, theo loại kiện, hoặc theo mức của hồ sơ — ngưỡng 3 như bộ giải. */
    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
            "FRAGILE, null, null, true", "FRAGILE, false, 0, true", "STANDARD, true, null, true",
            "STANDARD, null, 3, true", "HIGH_VALUE, false, 5, true", "STANDARD, false, 2, null",
            "HAZARDOUS, null, null, null", "REFRIGERATED, null, 1, null"})
    void fragileFollowsTheClassTheTypeOrTheLevel(String handlingClass, Boolean typeFragile, Integer level, Boolean expected) {
        CargoMarks marks = CargoMarks.of(handlingClass, typeFragile, level, null, null);

        assertEquals(handlingClass, marks.handlingClass());
        assertEquals(expected, marks.fragile());
        assertNull(marks.keepUpright());
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {"true, true", "false, null", "null, null"})
    void keepUprightOnlyWhenTheProfileDeclaresIt(Boolean uprightOnly, Boolean expected) {
        assertEquals(expected, CargoMarks.of("STANDARD", null, null, uprightOnly, null).keepUpright());
    }

    /** Bao bì đi nguyên giá trị đã khai và không đổi dấu nào khác. */
    @Test
    void theDeclaredPackagingIsPassedOnAsIs() {
        assertEquals(new CargoMarks("STANDARD", null, null, "WOOD_CRATE"),
                CargoMarks.of("STANDARD", null, null, null, "WOOD_CRATE"));
        assertEquals(new CargoMarks("FRAGILE", true, true, "FOAM_BOX"),
                CargoMarks.of("FRAGILE", null, null, true, "FOAM_BOX"));
    }

    /** Kiện đã xoá khỏi kho kiện: chỗ xếp còn, dấu thì không. */
    @Test
    void aPlacementWithoutPackageHasNoMark() {
        assertEquals(new CargoMarks(null, null, null, null), CargoMarks.of(null, null, null, null, null));
    }
}
