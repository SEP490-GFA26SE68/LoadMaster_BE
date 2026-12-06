package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cùng tập chấp nhận / từ chối với {@code parse_profile_orientation} của OptimizeService
 * ({@code tests/test_packing_profile_orientation.py}), thêm vài ca của dữ liệu thật.
 */
class PackageOrientationTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            // Không giới hạn hướng (Python: None, '', '  ', '\t\n').
            "", "  ", "\t\n",
            // Mã hồ sơ 0..5.
            "0", "1", "2", "3", "4", "5", "0,1,2,3,4,5", " 2, 0,2 ", " 0 , 2 ", "0,2",
            // Tên hướng, không phân biệt hoa thường.
            "LWH", "WLH", "LHW", "WHL", "HLW", "HWL", " LWH, WLH ", "lhw, hwl", "WLH,WLH", "LWH,HWL",
    })
    void acceptsWhatOptimizeServiceReads(String value) {
        assertTrue(PackageOrientation.isValid(value), () -> "phải hợp lệ: [" + value + "]");
        assertDoesNotThrow(() -> PackageOrientation.requireValid(value));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[]", "[0,1]", "0;1", "LWH|WLH", "LWH WLH", "0,LWH", "0,,1", ",0", "0,", "6", "-1", "01", "1.0",
            "ALL", "UPRIGHT", "XYZ", ",", " , ",
    })
    void rejectsWhatOptimizeServiceRejects(String value) {
        assertFalse(PackageOrientation.isValid(value), () -> "phải bị từ chối: [" + value + "]");
        AppException error = assertThrows(AppException.class, () -> PackageOrientation.requireValid(value));
        assertEquals(ErrorCode.PACKAGE_ORIENTATION_INVALID, error.getErrorCode());
        assertEquals(400, error.getErrorCode().getHttpStatus().value());
    }

    @Test
    void lengthLimitIsOneHundredCharactersIncludingBlanks() {
        assertFalse(PackageOrientation.isValid("0".repeat(101)));
        // Python kiểm độ dài trước khi bỏ khoảng trắng: 101 dấu cách cũng bị từ chối.
        assertFalse(PackageOrientation.isValid(" ".repeat(101)));
        String hundred = "0," .repeat(49) + "1" + " ";
        assertEquals(100, hundred.length());
        assertTrue(PackageOrientation.isValid(hundred));
        assertFalse(PackageOrientation.isValid(hundred + " "));
    }

    @Test
    void stripsUnicodeSpacesLikePythonStrip() {
        // str.strip() của Python bỏ cả khoảng trắng không ngắt dòng.
        assertTrue(PackageOrientation.isValid(" 0, 2 "));
        assertFalse(PackageOrientation.isValid("​0"));
    }
}
