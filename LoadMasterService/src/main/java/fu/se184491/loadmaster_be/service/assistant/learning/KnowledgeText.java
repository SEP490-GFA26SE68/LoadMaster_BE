package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

import java.text.Normalizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chữ của kho kiến thức: làm sạch chữ người duyệt nhập (chữ này sẽ nằm trong prompt của mô hình) và che thông tin riêng
 * trong chữ lấy từ hội thoại (chữ này chỉ để người duyệt đọc, và B9 dùng lại {@link #mask} trước khi gửi câu hỏi cho mô hình).
 *
 * <p>Làm sạch ({@link #clean}): xoá hẳn ký tự định dạng vô hình ({@code \p{Cf}}: zero-width, đảo chiều chữ, BOM, gạch nối
 * mềm, ký tự thẻ), đưa về dạng dựng sẵn (NFC, nên chữ tiếng Việt tách dấu là cùng một chữ), đổi {@code <} {@code >} sang dạng
 * toàn chiều rộng {@code ＜ ＞} (không dựng được thẻ giả như {@code <NGỮ CẢNH LƯỢT NÀY>} mà "{@code < 5 tấn}" vẫn giữ nghĩa),
 * gộp mọi chuỗi khoảng trắng / ký tự điều khiển / ngắt dòng thành một dấu cách, rồi bỏ {@code #}, {@code -}, {@code *} và dấu
 * cách ở đầu chuỗi (không mở được tiêu đề hay mục danh sách mới trong prompt). Kết quả luôn nằm trên một dòng.
 */
public final class KnowledgeText {

    /** Chữ mô hình soạn nháp để trống chỗ cần người điền; mục còn chữ này ở đầu nội dung thì chưa duyệt được. */
    public static final String PLACEHOLDER = "CẦN NGƯỜI VIẾT";

    private static final Pattern FORMAT_CHARS = Pattern.compile("\\p{Cf}");
    private static final Pattern BLANKS = Pattern.compile("[\\s\\p{Z}\\p{Cc}]+");
    private static final Pattern LEADING_MARKERS = Pattern.compile("^[#\\-* ]+");

    // ---- Che thông tin riêng ----

    /** Dấu ngăn giữa các chữ số của một số điện thoại: khoảng trắng các loại, chấm, gạch (cả gạch dài), gạch chéo, ngoặc, gạch dưới. */
    private static final String SEP = "[\\s\\p{Z}\\p{Pd}./()_]";
    private static final String DIGIT = "[0-9]";
    private static final String NEXT_DIGIT = "(?:" + SEP + "{0,3}" + DIGIT + ")";

    /**
     * Độ dài tối đa được quét (ký tự, đo lại sau khi chuẩn hoá vì NFKC có thể nở chữ). Lớn hơn nhiều mốc cắt của mọi nơi gọi
     * nên chữ người duyệt thấy không đổi; phần vượt bị bỏ, đuôi ở mốc coi như bị cắt ngang.
     */
    static final int MAX_SCAN_CHARS = 8_000;

    /**
     * Ký tự của phần tên và tên miền email; {@code \w} theo Unicode nên có cả chữ có dấu tiếng Việt. Chỉ bắt đầu ở đầu một dãy
     * ký tự (hay ngay sau email vừa che, khi hai email viết dính nhau) và không lùi lại, nên dãy dài không dấu cách vẫn quét
     * một lần; phần lặp của tên miền không lùi để chạy bằng vòng lặp, không bằng đệ quy.
     */
    private static final String EMAIL_NAME = "(?:\\G|(?<![\\w.+%\\-]))[\\w.+%\\-]++@";
    private static final Pattern EMAIL = Pattern.compile(EMAIL_NAME + "[\\w\\-]++(?:\\.[\\w\\-]++)++",
            Pattern.UNICODE_CHARACTER_CLASS);

    /** Con số được giữ phải đứng trọn: trước và sau nó không còn chữ số nào nối bằng chấm, gạch hay gạch chéo. */
    private static final String NUMBER_START = "(?<![0-9][./\\-]?)";
    private static final String NUMBER_END = "(?![./\\-]?[0-9])";
    /** Dãy chữ số từ đây (kể cả qua dấu ngăn) đúng bằng một số điện thoại đầu 0: {@code 09.12.34 56 78}. */
    private static final String WHOLE_PHONE = "0" + NEXT_DIGIT + "{8,10}(?!" + SEP + "{0,3}[0-9])";
    /**
     * Ngày {@code dd/mm/yyyy} hay {@code dd/mm/yy} có thật: giữ nguyên, không để số điện thoại "ăn" vào ngày hoặc con số đứng
     * sau nó. Năm hai chữ số thì cả dãy không được là một số điện thoại.
     */
    private static final String DATE = NUMBER_START + "(?:0?[1-9]|[12][0-9]|3[01])[/.\\-](?:0?[1-9]|1[0-2])[/.\\-]"
            + "(?:19|20)[0-9]{2}" + NUMBER_END
            + "|" + NUMBER_START + "(?!" + WHOLE_PHONE + ")(?:0?[1-9]|[12][0-9]|3[01])[/.\\-](?:0?[1-9]|1[0-2])[/.\\-][0-9]{2}"
            + NUMBER_END;
    /**
     * Số tiền / khối lượng có chấm ngăn nghìn ({@code 12.000.000}, {@code 3.500}): giữ nguyên. Chữ số đầu khác 0; dãy 10 đến 12
     * chữ số bắt đầu bằng 84 thì coi là số điện thoại (che dư còn hơn lộ số).
     */
    private static final String THOUSANDS = NUMBER_START + "(?!84(?:\\.?[0-9]){8,10}" + NUMBER_END + ")"
            + "[1-9][0-9]{0,2}(?:\\.[0-9]{3})+(?:,[0-9]+)?" + NUMBER_END;
    /** {@code +NN} hay {@code 00NN} rồi 7 đến 12 chữ số nữa (mã quốc gia 1 đến 3 chữ số, tổng tối đa 15 như E.164). */
    private static final String INTERNATIONAL = "(?:\\+[0-9]{1,3}|(?<![0-9])(?<![0-9][./\\-])00" + SEP + "?[1-9][0-9]{0,2})" + NEXT_DIGIT
            + "{7,12}(?![0-9])";
    /**
     * Đầu số {@code 0} hay {@code 84} (ngoặc quanh nó được), rồi 8 đến 10 chữ số nữa; không bắt đầu giữa một dãy số dài hơn. Các
     * nhóm từ 3 chữ số nối tiếp cũng bị che: con số đứng trước có thể đã "ăn" mất nửa đầu của số điện thoại thật.
     */
    private static final String NATIONAL = "(?<![0-9])\\(?(?:0|84)\\)?" + NEXT_DIGIT + "{8,10}(?![0-9])(?:" + SEP
            + "{1,3}+[0-9]{3,}+)*+";
    private static final Pattern NUMBERS = Pattern.compile("(?<keep>" + DATE + "|" + THOUSANDS + ")|(?<phone>" + INTERNATIONAL
            + "|" + NATIONAL + ")", Pattern.UNICODE_CHARACTER_CLASS);

    /** Dãy chữ số (kèm dấu ngăn) nằm sát cuối chuỗi: nửa sau của một số bị cắt ngang. */
    private static final Pattern TAIL_NUMBER = Pattern.compile("(?<![0-9]" + SEP + "{0,3})\\+?\\(?[0-9]" + NEXT_DIGIT
            + "{2,}+" + SEP + "*+\\z", Pattern.UNICODE_CHARACTER_CLASS);
    /** Email viết dở ở cuối chuỗi: có phần tên và dấu {@code @} mà chưa có tên miền đầy đủ. */
    private static final Pattern TAIL_EMAIL = Pattern.compile(EMAIL_NAME + "[\\w.\\-]*+\\z", Pattern.UNICODE_CHARACTER_CLASS);

    private KnowledgeText() {
    }

    /** Chữ đã làm sạch; chuỗi rỗng cho {@code null}, và cũng rỗng nếu chữ gốc chỉ toàn dấu và khoảng trắng. */
    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        // Xoá ký tự vô hình trước khi gộp dấu: "a" + ZWSP + "́" phải thành "á"
        String composed = Normalizer.normalize(FORMAT_CHARS.matcher(raw).replaceAll(""), Normalizer.Form.NFC);
        String angled = composed.replace('<', '＜').replace('>', '＞');
        String flat = BLANKS.matcher(angled).replaceAll(" ");
        return LEADING_MARKERS.matcher(flat).replaceFirst("").strip();
    }

    /** {@code true} nếu nội dung (sau khi làm sạch) vẫn bắt đầu bằng {@value #PLACEHOLDER}: chưa ai viết xong. */
    public static boolean isPlaceholder(String body) {
        return clean(body).startsWith(PLACEHOLDER);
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

    /**
     * Email thành {@code <email>}, số điện thoại thành {@code <sdt>}. {@code null} cho {@code null}. Đọc chữ theo dạng
     * chuẩn trước khi dò (NFKC: {@code ＠}, chữ số toàn chiều rộng, dấu cách lạ; bỏ ký tự vô hình; chữ số của mọi hệ chữ
     * thành {@code 0-9}) nên cách viết lạ không lách được; kết quả trả về cũng ở dạng chuẩn đó. Số tiền, ngày tháng,
     * biển số và mã chuyến không bị đụng tới.
     */
    public static String mask(String raw) {
        if (raw == null) {
            return null;
        }
        String head = cut(raw, MAX_SCAN_CHARS);
        String readable = readable(head);
        String scanned = cut(readable, MAX_SCAN_CHARS);
        boolean dropped = head.length() < raw.length() || scanned.length() < readable.length();
        String text = scanned.indexOf('@') < 0 ? scanned : EMAIL.matcher(scanned).replaceAll("<email>");
        String masked = NUMBERS.matcher(text).replaceAll(match ->
                Matcher.quoteReplacement(match.group("keep") != null ? match.group() : "<sdt>"));
        return dropped ? maskTail(masked) : masked;
    }

    /**
     * {@link #mask} cho chữ mà nơi lưu đã cắt ở {@code storedChars} ký tự (câu hỏi của lượt hỏng: 1.000): chữ đã đủ dài thì
     * coi như bị cắt ngang, nên dãy chữ số và email viết dở ở cuối cũng bị che (một số điện thoại bị cắt còn vài chữ số thì
     * {@link #mask} không nhận ra). Che sau khi đọc, không đổi gì ở chữ được lưu.
     */
    public static String maskStored(String raw, int storedChars) {
        String masked = mask(raw);
        if (masked == null || raw.codePointCount(0, raw.length()) < storedChars) {
            return masked;
        }
        return maskTail(masked);
    }

    /** Che dãy chữ số và email viết dở ở cuối một chữ bị cắt ngang. */
    private static String maskTail(String masked) {
        String text = masked.indexOf('@') < 0 ? masked : TAIL_EMAIL.matcher(masked).replaceFirst("<email>");
        return TAIL_NUMBER.matcher(text).replaceFirst("<sdt>");
    }

    /** {@link #mask} rồi cắt còn {@code maxChars} ký tự (che trước, để số điện thoại vắt qua mốc cắt không lộ một phần). */
    public static String maskAndCut(String raw, int maxChars) {
        return cut(mask(raw), maxChars);
    }

    /** Cắt còn {@code maxChars} ký tự (theo code point, không chẻ đôi ký tự ngoài mặt phẳng cơ bản). */
    public static String cut(String text, int maxChars) {
        if (text == null || !tooLong(text, maxChars)) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxChars));
    }

    /** NFKC, bỏ ký tự vô hình, chữ số của mọi hệ chữ thành {@code 0-9}. */
    private static String readable(String raw) {
        String normalised = Normalizer.normalize(FORMAT_CHARS.matcher(raw).replaceAll(""), Normalizer.Form.NFKC);
        if (normalised.codePoints().noneMatch(cp -> cp > 127 && Character.isDigit(cp))) {
            return normalised;
        }
        StringBuilder out = new StringBuilder(normalised.length());
        normalised.codePoints().forEach(cp -> {
            if (cp > 127 && Character.isDigit(cp)) {
                out.append((char) ('0' + Character.digit(cp, 10)));
            } else {
                out.appendCodePoint(cp);
            }
        });
        return out.toString();
    }

    private static boolean tooLong(String text, int maxChars) {
        return text.codePointCount(0, text.length()) > maxChars;
    }
}
