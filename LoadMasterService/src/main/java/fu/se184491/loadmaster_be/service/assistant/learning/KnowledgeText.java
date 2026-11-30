package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

import java.util.regex.Pattern;

/**
 * Chữ của kho kiến thức: làm sạch chữ người duyệt nhập (chữ này sẽ nằm trong prompt của mô hình) và che thông tin riêng
 * trong chữ lấy từ hội thoại (chữ này chỉ để người duyệt đọc).
 *
 * <p>Làm sạch ({@link #clean}): bỏ {@code <} {@code >} (không dựng được thẻ giả như {@code <NGỮ CẢNH LƯỢT NÀY>}), gộp
 * mọi chuỗi khoảng trắng / ký tự điều khiển / ký tự định dạng vô hình (zero-width, đảo chiều chữ, BOM, ngắt dòng và ngắt
 * đoạn Unicode) thành một dấu cách, rồi bỏ {@code #}, {@code -}, {@code *} và dấu cách ở đầu chuỗi (không mở được tiêu đề
 * hay mục danh sách mới trong prompt). Kết quả luôn nằm trên một dòng.
 */
public final class KnowledgeText {

    private static final Pattern ANGLE_BRACKETS = Pattern.compile("[<>]");
    /** {@code \s} chỉ có khoảng trắng ASCII: thêm khoảng trắng Unicode ({@code \p{Z}}), điều khiển ({@code \p{Cc}}) và định dạng ({@code \p{Cf}}). */
    private static final Pattern BLANKS = Pattern.compile("[\\s\\p{Z}\\p{Cc}\\p{Cf}]+");
    private static final Pattern LEADING_MARKERS = Pattern.compile("^[#\\-* ]+");

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.]+");
    /**
     * Đầu số {@code 0}, {@code 84} hay {@code +84} rồi 8 đến 10 chữ số, giữa các chữ số có thể có một dấu cách, chấm hoặc
     * gạch ngang. Không bắt đầu giữa một dãy số dài hơn và không kết thúc giữa một dãy số dài hơn (mã đơn, số thứ tự).
     */
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(?:\\+?84|0)(?:[ .\\-]?\\d){8,10}(?!\\d)");

    private KnowledgeText() {
    }

    /** Chữ đã làm sạch; chuỗi rỗng cho {@code null}, và cũng rỗng nếu chữ gốc chỉ toàn dấu và khoảng trắng. */
    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String flat = BLANKS.matcher(ANGLE_BRACKETS.matcher(raw).replaceAll("")).replaceAll(" ");
        return LEADING_MARKERS.matcher(flat).replaceFirst("").strip();
    }

    /**
     * {@link #clean} cho trường bắt buộc: trống hoặc dài quá {@code maxChars} ký tự (đếm sau khi làm sạch, theo ký tự chứ
     * không theo đơn vị UTF-16) là {@code INVALID_INPUT}.
     */
    public static String required(String raw, int maxChars) {
        String text = clean(raw);
        if (text.isEmpty() || tooLong(text, maxChars)) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        return text;
    }

    /** Như {@link #required} nhưng trống thì là {@code null}; chỉ dài quá mới là {@code INVALID_INPUT}. */
    public static String optional(String raw, int maxChars) {
        String text = clean(raw);
        if (text.isEmpty()) {
            return null;
        }
        if (tooLong(text, maxChars)) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        return text;
    }

    /** Email thành {@code <email>}, số điện thoại thành {@code <sdt>}. {@code null} cho {@code null}. */
    public static String mask(String raw) {
        if (raw == null) {
            return null;
        }
        return PHONE.matcher(EMAIL.matcher(raw).replaceAll("<email>")).replaceAll("<sdt>");
    }

    /** {@link #mask} rồi cắt còn {@code maxChars} ký tự (che trước, để số điện thoại vắt qua mốc cắt không lộ một phần). */
    public static String maskAndCut(String raw, int maxChars) {
        String masked = mask(raw);
        if (masked == null || !tooLong(masked, maxChars)) {
            return masked;
        }
        return masked.substring(0, masked.offsetByCodePoints(0, maxChars));
    }

    private static boolean tooLong(String text, int maxChars) {
        return text.codePointCount(0, text.length()) > maxChars;
    }
}
