package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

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

    /**
     * Mã hướng của bộ giải (0=LWH, 1=WLH, 2=LHW, 3=WHL, 4=HLW, 5=HWL) mà giá trị cho phép, như
     * {@code parse_profile_orientation}: mã hồ sơ {@code 0..5} theo thứ tự LWH, LHW, WLH, WHL, HLW, HWL nên mã hồ sơ 1
     * là mã bộ giải 2 và ngược lại. {@code null} khi giá trị trống (không giới hạn) hoặc không hợp lệ (bộ giải từ chối
     * cả lần chạy; nơi gọi kiểm bằng {@link #isValid} trước).
     */
    public static Set<Integer> solverCodes(String value) {
        if (value == null || !isValid(value) || pythonStrip(value).isEmpty()) {
            return null;
        }
        Set<Integer> codes = new TreeSet<>();
        for (String raw : value.split(",", -1)) {
            String token = pythonStrip(raw);
            Integer fromId = PROFILE_ID_TO_SOLVER.get(token);
            codes.add(fromId != null ? fromId : NAME_TO_SOLVER.get(token.toUpperCase(Locale.ROOT)));
        }
        return codes;
    }

    private static final Map<String, Integer> PROFILE_ID_TO_SOLVER =
            Map.of("0", 0, "1", 2, "2", 1, "3", 3, "4", 4, "5", 5);
    private static final Map<String, Integer> NAME_TO_SOLVER =
            Map.of("LWH", 0, "WLH", 1, "LHW", 2, "WHL", 3, "HLW", 4, "HWL", 5);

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
