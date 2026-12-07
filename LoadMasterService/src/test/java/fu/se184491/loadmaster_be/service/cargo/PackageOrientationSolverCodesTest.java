package fu.se184491.loadmaster_be.service.cargo;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Mã hướng của bộ giải đọc từ hồ sơ, như parse_profile_orientation. */
class PackageOrientationSolverCodesTest {

    @ParameterizedTest(name = "\"{0}\" → {1}")
    @CsvSource(delimiter = '#', nullValues = "null", value = {
            "0#0", "1#2", "2#1", "3#3", "4#4", "5#5",
            "0,1,2,3,4,5#0;1;2;3;4;5",
            "' LWH , wlh '#0;1",
            "LHW,HWL#2;5",
            "null#null", "'   '#null",
            "LWH|WLH#null", "0,LWH#null", "6#null",
    })
    void mapsProfileValueToSolverCodes(String value, String expected) {
        Set<Integer> codes = PackageOrientation.solverCodes(value);
        if (expected == null) {
            assertNull(codes);
        } else {
            assertEquals(expected, codes.stream().map(String::valueOf).collect(Collectors.joining(";")));
        }
    }
}
