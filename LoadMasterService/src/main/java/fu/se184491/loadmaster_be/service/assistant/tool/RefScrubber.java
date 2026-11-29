package fu.se184491.loadmaster_be.service.assistant.tool;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bỏ ký hiệu yêu cầu giao ({@code R1}, {@code R2}…) mà mô hình lỡ viết ra cho người dùng. Ký hiệu là của máy chủ và
 * mô hình, người dùng không bao giờ cần thấy. Chỉ bỏ ký hiệu do chính lượt này cấp ({@code R<số>} viết hoa, nguyên cả
 * chữ), và bốn dạng đầu tiên bỏ hẳn:
 * <ol>
 *   <li>ký hiệu đứng riêng trong ngoặc: {@code Cái Răng (R7)} thành {@code Cái Răng}, bỏ cả khoảng trắng đứng trước
 *       (kể cả khi nằm trong ký hiệu đậm hay nghiêng của markdown: {@code **Cái Răng** (R7)});</li>
 *   <li>ký hiệu cùng mục khác trong ngoặc: {@code (R1, khẩn)} và {@code (khẩn, R1)} thành {@code (khẩn)}; hết mục thì
 *       bỏ cả ngoặc ({@code (R1, R2)});</li>
 *   <li>ký hiệu đứng đầu tên khách, theo sau là chữ hoa cùng dấu phân cách tuỳ chọn ({@code :}, {@code -},
 *       {@code –}, {@code —}, {@code .}): {@code R1 Siêu thị}, {@code R1: Siêu thị}, {@code **R1** Siêu thị} thành
 *       {@code Siêu thị}. Dấu chấm chỉ tính khi ký hiệu mở đầu một dòng hay một mục liệt kê, để câu "…là R1. Mình…" không
 *       bị ăn mất chữ;</li>
 *   <li>ký hiệu đứng ngay trước ngoặc mở mà bên trong bắt đầu bằng chữ hoa (thường là tên khách): {@code yêu cầu R1
 *       (Siêu thị Co.op, hạn 26/11) đã quá hạn} thành {@code yêu cầu (Siêu thị Co.op, hạn 26/11) đã quá hạn}; ký hiệu và
 *       khoảng trắng theo sau bị bỏ, ngoặc giữ nguyên. Ngoặc mở đầu bằng chữ thường hay số ({@code R1 (khẩn)}) không tính,
 *       vì không chắc đó là phần bổ nghĩa cho ký hiệu.</li>
 * </ol>
 * Sau bốn dạng đó, bước cuối thay mọi ký hiệu đã cấp còn sót, đứng nguyên chữ (không dính chữ, số, gạch nối hay gạch dưới
 * hai bên; {@code R1.5} là số thập phân, không tính), bằng tên khách của yêu cầu đó ({@code R1 và R2 đã đủ kiện} thành
 * {@code Siêu thị Co.op và Điện máy Xanh đã đủ kiện}); yêu cầu không có tên thì thành chữ chung ({@code yêu cầu giao}).
 * Chữ {@code ref} / {@code Ref} / {@code ký hiệu} đứng ngay trước (cách bằng khoảng trắng) bị bỏ cùng. Ngay sau ký hiệu
 * mà là dấu phân cách rồi lại chính tên khách đó (không phân biệt hoa thường) thì chỉ giữ tên một lần:
 * {@code **R1:** Siêu thị Co.op} thành {@code **Siêu thị Co.op**}, không lặp tên và không còn dấu đậm lẻ. Tên chép nguyên
 * văn bằng {@link StringBuilder}, nên {@code $} hay {@code \} trong tên không bao giờ thành nhóm hay ký tự thoát của
 * regex. Ký hiệu nằm sẵn trong tên khách hay điểm đến của một dòng đã cấp ký hiệu ({@code Kho R1}) là chữ thật của dòng
 * đó: ở bước này nó giữ nguyên, kẻo thay làm hỏng chính cái tên mô hình viết lại.
 *
 * <p>Ký hiệu chưa cấp ({@code R9}), hay là một phần của chữ khác ({@code QR1}, {@code PK-R1}, {@code R15} khi chỉ có
 * {@code R1}) không bao giờ bị đụng. Không có gì để đổi thì trả đúng chuỗi đã nhận. Có đổi mà phần còn lại không còn chữ
 * hay số nào ({@code (R7).} còn {@code .}) thì trả chuỗi rỗng, để chỗ gọi coi như câu trả lời trống. Thời gian tuyến tính
 * theo độ dài chữ (tên khách có độ dài giới hạn).
 */
final class RefScrubber {

    /**
     * Một cặp ngoặc đơn một dòng, kèm khoảng trắng đứng trước và ký hiệu đậm / nghiêng ngay trước / sau nó. Chỉ bắt đầu
     * ở khoảng trắng đầu tiên của một dãy ({@code (?<![ \t])}): nếu không, mỗi khoảng trắng trong dãy dài không có ngoặc
     * theo sau lại quét hết phần còn lại của dãy, tốn thời gian theo bình phương độ dài.
     */
    private static final Pattern GROUP = Pattern.compile(
            "(?<![ \\t])(?<pre>[ \\t]*)(?<wrap>\\*{1,2}|_{1,2})?\\((?<content>[^()\\n]*)\\)(?<wrapEnd>\\*{1,2}|_{1,2})?");

    /** Một mục trong ngoặc chỉ gồm ký hiệu (có thể bọc đậm hay nghiêng). */
    private static final Pattern ITEM_REF = Pattern.compile("^(?:\\*{1,2}|_{1,2})?R(\\d+)(?:\\*{1,2}|_{1,2})?$");

    /** Mục trong ngoặc cách nhau bởi dấu phẩy và khoảng trắng; "1,5" của số thập phân không phải chỗ cách. */
    private static final Pattern ITEM_SEPARATOR = Pattern.compile(",\\s+");

    /**
     * Ký hiệu đứng đầu tên hay đứng trước ngoặc kể tên: không dính chữ, số, gạch nối hay gạch dưới đứng trước. Theo sau là
     * một trong hai: phân cách ({@code sep}) rồi chữ hoa; hoặc khoảng trắng tuỳ chọn rồi ngoặc mở mà bên trong bắt đầu
     * bằng chữ hoa ({@code sep} trống, ngoặc không nằm trong phần bị bỏ).
     */
    private static final Pattern NAME_REF = Pattern.compile(
            "(?<![\\p{L}\\p{N}_-])(?<open>\\*{1,2}|_{1,2})?R(?<num>\\d+)(?<close>\\*{1,2}|_{1,2})?"
                    + "(?:(?<sep>[ \\t]*[:\\-–—][ \\t]*|[ \\t]+|[ \\t]*\\.[ \\t]+)(?=\\p{Lu})"
                    + "|[ \\t]*(?=\\(\\p{Lu}))");

    /** Phần đứng trước ký hiệu trên cùng dòng chỉ là dấu liệt kê hay số thứ tự. */
    private static final Pattern LINE_PREFIX = Pattern.compile("^[ \\t]*(?:[-*+\u2022]|\\d+[.)])?[ \\t]*$");

    /**
     * Ký hiệu đứng nguyên chữ ở bước cuối: không dính chữ, số, gạch nối hay gạch dưới ở hai bên, và {@code R1.5} (số thập
     * phân) không tính. Số dùng {@code ++} để không lùi từng chữ số khi phần sau không khớp.
     */
    private static final Pattern TOKEN = Pattern.compile(
            "(?<![\\p{L}\\p{N}_-])R(\\d++)(?![\\p{L}\\p{N}_-])(?!\\.\\d)");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /** Chữ đứng trước ký hiệu như một nhãn ({@code ref R3}); không phân biệt hoa thường. */
    private static final String[] LABELS = {"ref", "ký hiệu"};

    private RefScrubber() {
    }

    /**
     * @param customers  mọi ký hiệu đã cấp trong lượt, kèm tên khách của yêu cầu ({@code null} hay trống: không có tên)
     * @param shownTexts tên khách và điểm đến của các dòng đã cấp ký hiệu: ký hiệu nằm sẵn trong đó thì không bị thay
     * @param fallback   chữ thay cho ký hiệu của yêu cầu không có tên khách (theo ngôn ngữ của lượt)
     */
    static String strip(String text, Map<String, String> customers, Collection<String> shownTexts, String fallback) {
        Set<String> issued = customers.keySet();
        if (text == null || text.isEmpty() || issued.isEmpty()) {
            return text;
        }
        String out = replaceRemaining(stripNames(stripGroups(text, issued), issued), customers, shownTexts, fallback);
        if (out.equals(text)) {
            return text;
        }
        // Còn lại toàn dấu câu ("(R7)." thành ".") thì không còn gì để đọc: trống, để chỗ gọi dùng câu thay thế
        return hasLetterOrDigit(out) ? out : "";
    }

    private static String stripGroups(String text, Set<String> issued) {
        Matcher matcher = GROUP.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            List<String> kept = new ArrayList<>();
            boolean removedAny = false;
            for (String item : ITEM_SEPARATOR.split(matcher.group("content"), -1)) {
                if (isIssuedRef(item.strip(), issued)) {
                    removedAny = true;
                } else if (!item.isBlank()) {
                    kept.add(item.strip());
                }
            }
            if (!removedAny) {
                continue;
            }
            String pre = matcher.group("pre");
            String wrap = matcher.group("wrap");
            String wrapEnd = matcher.group("wrapEnd");
            // Khoảng trắng sau ngoặc ở đầu dòng đã bị bỏ qua thì ngoặc kế tiếp có thể bắt đầu trước chỗ đã cắt
            if (matcher.start() > last) {
                out.append(text, last, matcher.start());
            }
            last = Math.max(last, matcher.end());
            if (!kept.isEmpty()) {
                out.append(pre).append(wrap == null ? "" : wrap).append('(').append(String.join(", ", kept))
                        .append(')').append(wrapEnd == null ? "" : wrapEnd);
                continue;
            }
            // Hết mục: bỏ cả ngoặc. Ký hiệu đậm / nghiêng chỉ bỏ khi bọc đúng cặp quanh ngoặc; còn lại là của chữ khác
            boolean wrapsOnlyTheGroup = wrap != null && wrap.equals(wrapEnd);
            if (!wrapsOnlyTheGroup) {
                out.append(wrap == null ? "" : wrap).append(wrapEnd == null ? "" : wrapEnd);
            }
            // Ngoặc đứng đầu dòng thì khoảng trắng theo sau cũng bỏ, để dòng không bắt đầu bằng khoảng trắng thừa
            boolean atLineStart = out.isEmpty() || out.charAt(out.length() - 1) == '\n';
            if (atLineStart) {
                while (last < text.length() && (text.charAt(last) == ' ' || text.charAt(last) == '\t')) {
                    last++;
                }
            }
        }
        if (last == 0) {
            return text;
        }
        return out.append(text, last, text.length()).toString();
    }

    private static String stripNames(String text, Set<String> issued) {
        Matcher matcher = NAME_REF.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            String open = matcher.group("open");
            String close = matcher.group("close");
            String sep = matcher.group("sep");
            boolean droppable = issued.contains("R" + matcher.group("num"))
                    && (close == null || close.equals(open))
                    && (sep == null || !sep.contains(".") || startsLine(text, matcher.start()));
            if (!droppable) {
                continue;
            }
            out.append(text, last, matcher.start());
            // Mở ký hiệu đậm mà không đóng quanh ký hiệu ("**R1 Siêu thị**") là của cả tên: giữ lại
            if (open != null && close == null) {
                out.append(open);
            }
            last = matcher.end();
        }
        if (last == 0) {
            return text;
        }
        return out.append(text, last, text.length()).toString();
    }

    /** Tên khách lặp lại ngay sau một ký hiệu đã thay: đến đâu thì hết, và dấu đậm / nghiêng đóng nằm giữa (nếu có). */
    private record Echo(int end, String close) {
    }

    /**
     * Bước cuối: thay ký hiệu đã cấp còn sót bằng tên khách. Một lượt quét, ghép kết quả bằng {@link StringBuilder} (tên
     * khách không bao giờ đi qua chuỗi thay thế của {@link Matcher}).
     */
    private static String replaceRemaining(String text, Map<String, String> customers, Collection<String> shownTexts,
                                           String fallback) {
        Matcher matcher = TOKEN.matcher(text);
        StringBuilder out = null;
        Set<String> untouchable = null;
        Map<String, String> display = null;
        int last = 0;
        while (matcher.find()) {
            String ref = "R" + matcher.group(1);
            if (!customers.containsKey(ref)) {
                continue;
            }
            if (untouchable == null) {
                untouchable = refsInsideNames(customers, shownTexts);
                display = displayNames(customers);
            }
            if (untouchable.contains(ref) || matcher.start() < last) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(text.length() + 64);
            }
            int start = matcher.start();
            String name = display.get(ref);
            out.append(text, last, labelStart(text, last, start)).append(name != null ? name : fallback);
            last = matcher.end();
            Echo echo = name == null ? null : echoOf(text, last, name, start);
            if (echo != null) {
                // Dấu đậm / nghiêng đóng chỉ giữ khi đã có dấu mở ngay trước ký hiệu, để không để lại dấu lẻ
                if (!echo.close().isEmpty() && start >= echo.close().length()
                        && text.startsWith(echo.close(), start - echo.close().length())) {
                    out.append(echo.close());
                }
                last = echo.end();
            }
        }
        return out == null ? text : out.append(text, last, text.length()).toString();
    }

    /** Ký hiệu đã cấp nằm sẵn như một chữ đứng nguyên trong tên khách hay điểm đến của dòng nào đó. */
    private static Set<String> refsInsideNames(Map<String, String> customers, Collection<String> shownTexts) {
        Set<String> found = new HashSet<>();
        for (String name : customers.values()) {
            collectTokens(name, found);
        }
        for (String shown : shownTexts) {
            collectTokens(shown, found);
        }
        return found;
    }

    private static void collectTokens(String text, Set<String> into) {
        if (text == null) {
            return;
        }
        Matcher matcher = TOKEN.matcher(text);
        while (matcher.find()) {
            into.add("R" + matcher.group(1));
        }
    }

    /** Tên khách gọn trên một dòng; {@code null} khi trống (dùng chữ chung). */
    private static Map<String, String> displayNames(Map<String, String> customers) {
        Map<String, String> display = new HashMap<>();
        customers.forEach((ref, name) -> {
            String line = name == null ? "" : WHITESPACE.matcher(name).replaceAll(" ").strip();
            display.put(ref, line.isEmpty() ? null : line);
        });
        return display;
    }

    /**
     * Chỉ số đầu của chữ {@code ref} / {@code ký hiệu} đứng ngay trước ký hiệu (cách ít nhất một khoảng trắng, đứng nguyên
     * chữ, và nằm trong phần chưa chép từ {@code floor}); không có nhãn thì {@code tokenStart}.
     */
    private static int labelStart(String text, int floor, int tokenStart) {
        int k = tokenStart;
        while (k > floor && isBlank(text.charAt(k - 1))) {
            k--;
        }
        if (k == tokenStart) {
            return tokenStart;
        }
        for (String label : LABELS) {
            int from = k - label.length();
            if (from >= floor && text.regionMatches(true, from, label, 0, label.length())
                    && (from == 0 || !isWordChar(text.charAt(from - 1)))) {
                return from;
            }
        }
        return tokenStart;
    }

    /**
     * Tên khách lặp lại ngay sau ký hiệu: khoảng trắng, một dấu phân cách ({@code :}, {@code -}, {@code –}, {@code —},
     * hay {@code .} khi ký hiệu mở đầu dòng), có thể có ký hiệu đậm / nghiêng đóng nằm giữa, rồi chính tên đó, không phân
     * biệt hoa thường và hết chữ. Không lặp thì {@code null}.
     */
    private static Echo echoOf(String text, int from, String name, int tokenStart) {
        int n = text.length();
        int i = skipBlanks(text, from);
        boolean separated = false;
        if (i < n && isSeparator(text, i, tokenStart)) {
            i++;
            separated = true;
        }
        int marker = markerLength(text, i);
        String close = text.substring(i, i + marker);
        i = skipBlanks(text, i + marker);
        if (!separated && i < n && isSeparator(text, i, tokenStart)) {
            i = skipBlanks(text, i + 1);
        }
        if (!text.regionMatches(true, i, name, 0, name.length())) {
            return null;
        }
        int end = i + name.length();
        return end < n && isWordChar(text.charAt(end)) ? null : new Echo(end, close);
    }

    private static boolean isSeparator(String text, int index, int tokenStart) {
        char c = text.charAt(index);
        return c == ':' || c == '-' || c == '–' || c == '—' || (c == '.' && opensLine(text, tokenStart));
    }

    /** Độ dài ký hiệu đậm / nghiêng ({@code **}, {@code *}, {@code __}, {@code _}) tại {@code index}; 0 nếu không có. */
    private static int markerLength(String text, int index) {
        if (index >= text.length()) {
            return 0;
        }
        char c = text.charAt(index);
        if (c != '*' && c != '_') {
            return 0;
        }
        return index + 1 < text.length() && text.charAt(index + 1) == c ? 2 : 1;
    }

    /**
     * Ký hiệu ở {@code index} mở đầu một dòng hay một mục liệt kê (như {@link #LINE_PREFIX}); quét lùi nên chỉ tốn theo
     * phần khoảng trắng và dấu liệt kê đứng ngay trước nó, không theo cả dòng.
     */
    private static boolean opensLine(String text, int index) {
        int i = index;
        while (i > 0 && isBlank(text.charAt(i - 1))) {
            i--;
        }
        if (i == 0 || text.charAt(i - 1) == '\n') {
            return true;
        }
        char c = text.charAt(i - 1);
        if (c == '-' || c == '*' || c == '+' || c == '•') {
            i--;
        } else if ((c == '.' || c == ')') && i >= 2 && isAsciiDigit(text.charAt(i - 2))) {
            i -= 2;
            while (i > 0 && isAsciiDigit(text.charAt(i - 1))) {
                i--;
            }
        } else {
            return false;
        }
        while (i > 0 && isBlank(text.charAt(i - 1))) {
            i--;
        }
        return i == 0 || text.charAt(i - 1) == '\n';
    }

    private static int skipBlanks(String text, int index) {
        int i = index;
        while (i < text.length() && isBlank(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\t';
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean hasLetterOrDigit(String text) {
        return text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    private static boolean isIssuedRef(String item, Set<String> issued) {
        Matcher matcher = ITEM_REF.matcher(item);
        return matcher.matches() && issued.contains("R" + matcher.group(1));
    }

    private static boolean startsLine(String text, int index) {
        int lineStart = text.lastIndexOf('\n', index - 1) + 1;
        return LINE_PREFIX.matcher(text.substring(lineStart, index)).matches();
    }
}
