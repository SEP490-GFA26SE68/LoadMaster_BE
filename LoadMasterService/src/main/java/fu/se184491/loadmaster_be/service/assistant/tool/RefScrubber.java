package fu.se184491.loadmaster_be.service.assistant.tool;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bỏ ký hiệu yêu cầu giao ({@code R1}, {@code R2}…) và đơn nhận chuyến ({@code DN1}, {@code DN2}…) mà mô hình lỡ viết ra cho
 * người dùng. Ký hiệu là của máy chủ và mô hình, người dùng không bao giờ cần thấy. Chỉ bỏ ký hiệu do chính lượt này cấp
 * ({@code R<số>} hay {@code DN<số>} viết hoa, nguyên cả chữ): {@code DN3} chưa cấp trong lượt hay mã cửa, kệ, pallet kiểu
 * {@code C1}, {@code C2} (không bao giờ là ký hiệu, dù đơn nào đã được cấp) không bao giờ bị đụng. Hai loại ký hiệu xử lý
 * như nhau, chỉ khác chữ thay thế và chữ chung đứng sát trước khi không có tên (xem {@code fallback}, {@link #GENERIC_REQUIREMENT},
 * {@link #GENERIC_CLAIM}). Bốn dạng đầu tiên bỏ hẳn:
 * <ol>
 *   <li>ký hiệu đứng riêng trong ngoặc, có thể kèm nhãn {@code ref} / {@code ký hiệu}: {@code Cái Răng (R7)} và
 *       {@code Cái Răng (ref R7)} thành {@code Cái Răng}, bỏ cả khoảng trắng đứng trước (kể cả khi nằm trong ký hiệu đậm
 *       hay nghiêng của markdown: {@code **Cái Răng** (R7)});</li>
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
 * Bước cuối xử lý ký hiệu đã cấp còn sót, một lượt quét. Một "ký hiệu" gồm {@code R<số>}, nhãn {@code ref} /
 * {@code ký hiệu} đứng trước (trong hay ngoài dấu bọc), dấu bọc đậm / nghiêng đúng cặp quanh nó ({@code *}, {@code **},
 * {@code _}, {@code __}) và dấu phân cách trong dấu bọc ({@code **ref R1:**}). Dính chữ, số, gạch nối, gạch dưới, đứng
 * sau {@code /} hay là số thập phân ({@code R1.5}) thì không phải ký hiệu. Với mỗi ký hiệu:
 * <ol>
 *   <li>tên khách đứng ngay sau (bỏ qua tối đa 6 khoảng trắng, dấu phân cách, ngoặc, nháy hay dấu bọc) thì bỏ ký hiệu cùng
 *       khoảng trắng và dấu phân cách liền sau nó;</li>
 *   <li>tên khách đứng ngay trước thì bỏ ký hiệu cùng khoảng trắng và dấu phân cách liền trước nó;</li>
 *   <li>không thì thay chữ của ký hiệu (nhãn và {@code R<số>}) bằng tên khách; dấu bọc và dấu phân cách của chính ký hiệu
 *       đó ở lại quanh tên;</li>
 *   <li>yêu cầu không có tên thì thay bằng chữ chung ({@code yêu cầu giao}), hoặc chỉ bỏ ký hiệu khi chữ đứng ngay trước
 *       đã là "yêu cầu".</li>
 * </ol>
 * Mọi chữ khác giữ nguyên như mô hình viết, nên dấu đậm / nghiêng không bao giờ bị lẻ vì bước này: chỉ dấu bọc đúng cặp của
 * chính ký hiệu mới bị đụng tới. Tên chép nguyên văn bằng {@link StringBuilder}, nên {@code $} hay {@code \} trong tên không
 * thành nhóm hay ký tự thoát của regex. Ký hiệu nằm sẵn trong tên khách hay điểm đến của một dòng bất kỳ mà công cụ đã đưa
 * ra ({@code Kho R1}) là chữ thật của dòng đó: ở bước này nó giữ nguyên.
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

    /**
     * Dạng của một ký hiệu: {@code R<số>} (yêu cầu giao) hay {@code DN<số>} (đơn nhận chuyến). Không có dạng nào khác: chữ
     * {@code C<số>} (cửa C2, kệ C1, pallet C10) là chữ thật của dữ liệu, không bao giờ là ký hiệu.
     */
    private static final String REF = "(?:R|DN)\\d+";
    private static final String REF_POSSESSIVE = "(?:R|DN)\\d++";
    /** Tiền tố của ký hiệu đơn nhận chuyến; ký hiệu khác tiền tố này là của yêu cầu giao. */
    private static final String CLAIM_PREFIX = "DN";

    /** Nhãn tuỳ chọn đứng trước ký hiệu ({@code ref R1}, {@code Ký hiệu R1}): chữ, rồi khoảng trắng; không phân biệt hoa thường. */
    private static final String LABEL = "(?:(?iu:ref|ký hiệu)[ \\t]+)?";

    /** Một mục trong ngoặc chỉ gồm ký hiệu (có thể có nhãn, trong hay ngoài dấu bọc đậm hay nghiêng). */
    private static final Pattern ITEM_REF = Pattern.compile(
            "^" + LABEL + "(?:\\*{1,2}|_{1,2})?" + LABEL + "(" + REF + ")(?:\\*{1,2}|_{1,2})?$");

    /** Mục trong ngoặc cách nhau bởi dấu phẩy và khoảng trắng; "1,5" của số thập phân không phải chỗ cách. */
    private static final Pattern ITEM_SEPARATOR = Pattern.compile(",\\s+");

    /**
     * Ký hiệu đứng đầu tên hay đứng trước ngoặc kể tên: không dính chữ, số, gạch nối hay gạch dưới đứng trước. Theo sau là
     * một trong hai: phân cách ({@code sep}) rồi chữ hoa; hoặc khoảng trắng tuỳ chọn rồi ngoặc mở mà bên trong bắt đầu
     * bằng chữ hoa ({@code sep} trống, ngoặc không nằm trong phần bị bỏ).
     */
    private static final Pattern NAME_REF = Pattern.compile(
            "(?<![\\p{L}\\p{N}_-])(?<open>\\*{1,2}|_{1,2})?(?<ref>" + REF + ")(?<close>\\*{1,2}|_{1,2})?"
                    + "(?:(?<sep>[ \\t]*[:\\-–—][ \\t]*|[ \\t]+|[ \\t]*\\.[ \\t]+)(?=\\p{Lu})"
                    + "|[ \\t]*(?=\\(\\p{Lu}))");

    /** Phần đứng trước ký hiệu trên cùng dòng chỉ là dấu liệt kê hay số thứ tự. */
    private static final Pattern LINE_PREFIX = Pattern.compile("^[ \\t]*(?:[-*+\u2022]|\\d+[.)])?[ \\t]*$");

    /**
     * Ký hiệu ở bước cuối, một trong hai dạng: có dấu bọc đúng cặp ({@code ref **R1 –**}: nhãn tuỳ chọn, dấu bọc {@code w}
     * là 1 đến 3 dấu {@code *} hay {@code _} hoặc một backtick, {@code R<số>} (nhóm {@code a}), dấu phân cách {@code sep}
     * trong dấu bọc, có thể cách ra bằng khoảng trắng, dấu đóng giống dấu mở), hoặc trần ({@code ref R1}, số ở nhóm
     * {@code b}). Dấu bọc phải tối đa: thêm {@code *}, {@code _} hay backtick ngay trước dấu mở hay ngay sau dấu đóng thì
     * đó không phải dấu bọc của ký hiệu (xem {@link #flanked}). Không dính chữ, số, gạch nối hay gạch dưới hai bên, không
     * đứng sau {@code /}, và {@code R1.5} (số thập phân) không tính.
     */
    private static final Pattern TOKEN = Pattern.compile("(?<![\\p{L}\\p{N}_/-])(?:" + LABEL
            + "(?<![*_`])(?<w>\\*{1,3}|_{1,3}|`)" + LABEL + "(?<a>" + REF_POSSESSIVE
            + ")(?<sep>(?:[ \\t]*[:\\-–—])?)\\k<w>(?![*_`])|"
            + LABEL + "(?<b>" + REF_POSSESSIVE + "))(?![\\p{L}\\p{N}_-]|\\.\\d)");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /**
     * Chữ đứng ngay trước ký hiệu yêu cầu giao ({@code R…}) không có tên: đã là "yêu cầu" thì không thêm chữ chung nữa.
     * Chữ của loại ký hiệu kia ("đơn") không phải chữ chung của nó: "Duyệt đơn R2" vẫn thành "Duyệt đơn yêu cầu giao".
     */
    private static final String[] GENERIC_REQUIREMENT = {"yêu cầu giao", "yêu cầu", "requirement"};

    /** Như {@link #GENERIC_REQUIREMENT} cho ký hiệu đơn nhận chuyến ({@code DN…}) không có tên. */
    private static final String[] GENERIC_CLAIM = {"đơn nhận chuyến", "đơn nhận", "đơn", "trip claim", "claim"};

    /** Khoảng trắng và dấu phân cách bị bỏ cùng ký hiệu khi tên khách đứng sát nó. */
    private static final String SEPARATORS = " \t:-–—";

    /** Được bỏ qua (tối đa {@link #SKIP} ký tự) giữa ký hiệu và tên khách, nhưng không bị xoá; xuống dòng thì không. */
    private static final String AROUND = " \t:-–—*_(|\"“`'‘";
    private static final String AROUND_BEFORE = AROUND + ")”’";
    private static final int SKIP = 6;

    private RefScrubber() {
    }

    /** Như {@link #strip(String, Map, Collection, String, String)}, dùng cùng một chữ thay cho cả hai loại ký hiệu. */
    static String strip(String text, Map<String, String> customers, Collection<String> shownTexts, String fallback) {
        return strip(text, customers, shownTexts, fallback, fallback);
    }

    /**
     * @param customers     mọi ký hiệu đã cấp trong lượt ({@code R1}, {@code DN1}…), kèm tên khách của yêu cầu hay tên tài xế
     *                      của đơn ({@code null} hay trống: không có tên)
     * @param shownTexts    tên khách, điểm đến, tên chuyến, ghi chú của mọi dòng công cụ đã đưa ra: ký hiệu nằm sẵn trong đó
     *                      thì không bị thay
     * @param fallback      chữ thay cho ký hiệu {@code R…} không có tên khách (theo ngôn ngữ của lượt)
     * @param claimFallback chữ thay cho ký hiệu {@code DN…} không có tên tài xế
     */
    static String strip(String text, Map<String, String> customers, Collection<String> shownTexts, String fallback,
                        String claimFallback) {
        Set<String> issued = customers.keySet();
        if (text == null || text.isEmpty() || issued.isEmpty()) {
            return text;
        }
        String out = replaceRemaining(stripNames(stripGroups(text, issued), issued), customers, shownTexts, fallback,
                claimFallback);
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
            boolean droppable = issued.contains(matcher.group("ref"))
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

    /** Bước cuối (xem Javadoc của lớp): một lượt quét, ghép kết quả bằng {@link StringBuilder}. */
    private static String replaceRemaining(String text, Map<String, String> customers, Collection<String> shownTexts,
                                           String fallback, String claimFallback) {
        Set<String> untouchable = refsInsideNames(customers, shownTexts);
        Matcher matcher = TOKEN.matcher(text);
        StringBuilder out = null;
        int last = 0;
        while (matcher.find()) {
            String ref = refOf(matcher);
            if (!customers.containsKey(ref) || untouchable.contains(ref)
                    || (matcher.group("b") != null && flanked(text, matcher.start(), matcher.end()))) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(text.length() + 64);
            }
            boolean claim = ref.startsWith(CLAIM_PREFIX);
            last = replace(text, last, matcher, oneLine(customers.get(ref)), claim ? claimFallback : fallback,
                    claim ? GENERIC_CLAIM : GENERIC_REQUIREMENT, out);
        }
        return out == null ? text : out.append(text, last, text.length()).toString();
    }

    /**
     * Chép chữ từ {@code last} tới ký hiệu rồi xử lý ký hiệu theo bốn luật của lớp; trả chỗ đã chép tới.
     *
     * @param generic chữ chung của loại ký hiệu này ({@link #GENERIC_REQUIREMENT} hay {@link #GENERIC_CLAIM})
     */
    private static int replace(String text, int last, Matcher token, String name, String fallback, String[] generic,
                               StringBuilder out) {
        int start = token.start();
        int end = token.end();
        if (name != null && nameNear(text, last, end, name, true)) {
            while (end < text.length() && SEPARATORS.indexOf(text.charAt(end)) >= 0) {
                end++;
            }
            out.append(text, last, start);
            return end;
        }
        if (name != null && nameNear(text, last, start, name, false)) {
            int cut = start;
            while (cut > last && SEPARATORS.indexOf(text.charAt(cut - 1)) >= 0) {
                cut--;
            }
            out.append(text, last, cut);
            return end;
        }
        if (name == null && afterGenericWord(text, last, start, generic)) {
            out.append(text, last, start > last && isBlank(text.charAt(start - 1)) ? start - 1 : start);
            return end;
        }
        String wrap = token.group("w") == null ? "" : token.group("w");
        String sep = token.group("sep") == null ? "" : token.group("sep");
        out.append(text, last, start).append(wrap).append(name != null ? name : fallback).append(sep).append(wrap);
        return end;
    }

    /**
     * Tên khách nằm sát {@code at} ({@code after}: sau nó; ngược lại: trước nó), qua tối đa {@link #SKIP} ký tự được bỏ
     * qua, không phân biệt hoa thường, hết chữ hai đầu và nằm trong phần chưa chép từ {@code floor}.
     */
    private static boolean nameNear(String text, int floor, int at, String name, boolean after) {
        String skippable = after ? AROUND : AROUND_BEFORE;
        int i = at;
        for (int skipped = 0; skipped < SKIP; skipped++) {
            int next = after ? i : i - 1;
            if (next < floor || next >= text.length() || skippable.indexOf(text.charAt(next)) < 0) {
                break;
            }
            i += after ? 1 : -1;
        }
        int from = after ? i : i - name.length();
        int to = from + name.length();
        return from >= floor && to <= text.length() && text.regionMatches(true, from, name, 0, name.length())
                && (from == 0 || !Character.isLetterOrDigit(text.charAt(from - 1)))
                && (to == text.length() || !Character.isLetterOrDigit(text.charAt(to)));
    }

    /** Một trong các chữ chung của loại ký hiệu ({@code generic}) đứng ngay trước ký hiệu ({@code start}), cách tối đa một khoảng trắng. */
    private static boolean afterGenericWord(String text, int floor, int start, String[] generic) {
        int k = start > floor && isBlank(text.charAt(start - 1)) ? start - 1 : start;
        for (String word : generic) {
            int from = k - word.length();
            if (from >= floor && text.regionMatches(true, from, word, 0, word.length())
                    && (from == 0 || !Character.isLetterOrDigit(text.charAt(from - 1)))) {
                return true;
            }
        }
        return false;
    }

    /** Ký hiệu đã cấp nằm sẵn như một chữ đứng nguyên trong tên khách hay điểm đến của dòng nào đó. */
    private static Set<String> refsInsideNames(Map<String, String> customers, Collection<String> shownTexts) {
        Set<String> found = new HashSet<>();
        for (Collection<String> texts : List.of(customers.values(), shownTexts)) {
            for (String text : texts) {
                Matcher matcher = TOKEN.matcher(text == null ? "" : text);
                while (matcher.find()) {
                    found.add(refOf(matcher));
                }
            }
        }
        return found;
    }

    /**
     * Ký hiệu trần có dấu {@code *} hay backtick liền trước mà cùng dấu đó lại đóng ngay sau nó (qua khoảng trắng và dấu
     * phân cách): đó là dấu bọc của chính nó nhưng không đúng cặp tối đa ({@code Co.op**R1**}, {@code **R1:**co.op}), xoá
     * ký hiệu sẽ để lại dấu lẻ nên giữ nguyên cả chỗ đó. ({@code **R1 xong**}: dấu đóng không sát ký hiệu, vẫn thay tên.)
     */
    private static boolean flanked(String text, int start, int end) {
        char mark = start > 0 ? text.charAt(start - 1) : ' ';
        int k = end;
        while (k < text.length() && isBlank(text.charAt(k))) {
            k++;
        }
        if (k < text.length() && ":-–—".indexOf(text.charAt(k)) >= 0) {
            k++;
        }
        return (mark == '*' || mark == '`') && k < text.length() && text.charAt(k) == mark;
    }

    /** Ký hiệu ({@code R<số>} hay {@code DN<số>}) của một chỗ khớp {@link #TOKEN}. */
    private static String refOf(Matcher token) {
        return token.group("a") != null ? token.group("a") : token.group("b");
    }

    /** Tên khách gọn trên một dòng; {@code null} khi trống (dùng chữ chung). */
    private static String oneLine(String name) {
        String line = name == null ? "" : WHITESPACE.matcher(name).replaceAll(" ").strip();
        return line.isEmpty() ? null : line;
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == '\t';
    }

    private static boolean hasLetterOrDigit(String text) {
        return text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    private static boolean isIssuedRef(String item, Set<String> issued) {
        Matcher matcher = ITEM_REF.matcher(item);
        return matcher.matches() && issued.contains(matcher.group(1));
    }

    private static boolean startsLine(String text, int index) {
        int lineStart = text.lastIndexOf('\n', index - 1) + 1;
        return LINE_PREFIX.matcher(text.substring(lineStart, index)).matches();
    }
}
