package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

import java.util.Locale;
import java.util.Set;

/**
 * Định dạng hướng đặt của thông số xếp hàng riêng ({@code cargo_package_packing_profiles.orientation}).
 *
 * <p>Chép đúng {@code parse_profile_orientation} của OptimizeService
 * ({@code app/dto/optimization/engine/packing_profile_orientation.py}): giá trị mà bên đó từ chối thì cả lần tối ưu
 * bị từ chối ({@code PACKING_PROFILE_ORIENTATION_INVALID}). Ở đây chỉ kiểm định dạng, không đổi mã hướng.</p>
 *
 * <ul>
 *   <li>{@code null} hoặc toàn khoảng trắng: không giới hạn hướng — hợp lệ.</li>
 *   <li>Dài quá 100 ký tự (tính cả khoảng trắng): không hợp lệ.</li>
 *   <li>Còn lại: danh sách ngăn bằng dấu phẩy, khoảng trắng quanh từng mục được bỏ qua; hoặc mọi mục là mã
 *       {@code 0..5}, hoặc mọi mục là tên {@code LWH, WLH, LHW, WHL, HLW, HWL} (không phân biệt hoa thường).
 *       Trộn hai loại, mục rỗng hay ký tự ngăn khác (ví dụ {@code LWH|WLH}) đều không hợp lệ.</li>
 * </ul>
 */
public final class PackageOrientation {

    /** Độ dài tối đa của cột, như {@code len(value) > 100} của Python (đếm theo code point). */
    public static final int MAX_LENGTH = 100;

    private static final Set<String> PROFILE_IDS = Set.of("0", "1", "2", "3", "4", "5");
    private static final Set<String> NAMES = Set.of("LWH", "WLH", "LHW", "WHL", "HLW", "HWL");

    private PackageOrientation() {
    }

    /** {@code true} khi OptimizeService đọc được giá trị này. */
    public static boolean isValid(String value) {
        if (value == null) {
            return true;
        }
        if (value.codePointCount(0, value.length()) > MAX_LENGTH) {
            return false;
        }
        if (pythonStrip(value).isEmpty()) {
            return true;
        }
        String[] tokens = value.split(",", -1);
        boolean allIds = true;
        boolean allNames = true;
        for (String raw : tokens) {
            String token = pythonStrip(raw);
            allIds &= PROFILE_IDS.contains(token);
            allNames &= NAMES.contains(token.toUpperCase(Locale.ROOT));
        }
        return allIds || allNames;
    }

    /** Ném {@link ErrorCode#PACKAGE_ORIENTATION_INVALID} khi giá trị không hợp lệ. */
    public static void requireValid(String value) {
        if (!isValid(value)) {
            throw new AppException(ErrorCode.PACKAGE_ORIENTATION_INVALID);
        }
    }

    /** {@code str.strip()} của Python: bỏ mọi ký tự mà {@code str.isspace()} coi là khoảng trắng ở hai đầu. */
    private static String pythonStrip(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isPythonSpace(value.charAt(start))) {
            start++;
        }
        while (end > start && isPythonSpace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isPythonSpace(char c) {
        return Character.isWhitespace(c)
                || Character.getType(c) == Character.SPACE_SEPARATOR
                || c == '\u0085';
    }
}
