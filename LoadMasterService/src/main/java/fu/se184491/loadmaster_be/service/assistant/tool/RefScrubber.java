package fu.se184491.loadmaster_be.service.assistant.tool;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bỏ ký hiệu yêu cầu giao ({@code R1}, {@code R2}…) mà mô hình lỡ viết ra cho người dùng. Ký hiệu là của máy chủ và
 * mô hình, người dùng không bao giờ cần thấy. Chỉ bỏ ký hiệu do chính lượt này cấp ({@code R<số>} viết hoa, nguyên cả
 * chữ), và chỉ bốn dạng:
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
 * Không sửa câu nào khác: {@code R1 và R2} vẫn nguyên. Ký hiệu chưa cấp ({@code R9}), hay là một phần của chữ khác
 * ({@code QR1}, {@code PK-R1}, {@code R15} khi chỉ có {@code R1}) không bao giờ bị đụng. Không có gì để bỏ thì trả đúng
 * chuỗi đã nhận. Có bỏ mà phần còn lại không còn chữ hay số nào ({@code (R7).} còn {@code .}) thì trả chuỗi rỗng, để chỗ
 * gọi coi như câu trả lời trống.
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

    private RefScrubber() {
    }

    static String strip(String text, Set<String> issued) {
        if (text == null || text.isEmpty() || issued.isEmpty()) {
            return text;
        }
        String out = stripNames(stripGroups(text, issued), issued);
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
