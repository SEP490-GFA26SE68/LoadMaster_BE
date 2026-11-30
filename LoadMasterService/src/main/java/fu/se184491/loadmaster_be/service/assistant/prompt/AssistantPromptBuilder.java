package fu.se184491.loadmaster_be.service.assistant.prompt;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.service.assistant.learning.ApprovedKnowledge;
import fu.se184491.loadmaster_be.service.assistant.memory.CardState;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantCaller;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantPage;
import fu.se184491.loadmaster_be.service.assistant.model.PageContext;
import fu.se184491.loadmaster_be.service.assistant.model.ViewerContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Hai phần của prompt. {@link #systemText} là luật + kiến thức, không đổi giữa các lượt nên được đệm. {@link #turnContext}
 * là khối dữ liệu của lượt này, dựng bằng code từ trường đã kiểm, đi trong lượt người dùng — không bao giờ ở phần hệ
 * thống. Chữ trình duyệt gửi mà không kiểm được ({@code page.title}) không vào prompt.
 */
@Component
public class AssistantPromptBuilder {

    static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private static final Pattern TRIP_CODE = Pattern.compile("^TRIP-[A-Z0-9-]{1,40}$");
    private static final Pattern NUMERIC_ID = Pattern.compile("^[0-9]{1,19}$");
    private static final Pattern PACKAGE_CODE = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern CARD_REF = Pattern.compile("^R[0-9]{1,4}$");
    /** Ký tự điều khiển, dấu ngắt dòng và ngắt đoạn Unicode, hai dấu góc: bị thay bằng khoảng trắng khi gộp một dòng. */
    private static final Pattern UNSAFE_CHARS = Pattern.compile("[\\p{Cntrl}\\p{Zl}\\p{Zp}<>]+");

    /**
     * Mã lỗi của API đưa yêu cầu vào chuyến (và hai lỗi ứng dụng tự gặp) đổi sang chữ. Mã ứng dụng báo về chỉ được dùng để
     * tra bảng này: mã lạ là {@link #OTHER_ERROR}, mã thô không bao giờ vào prompt.
     */
    private static final Map<String, String> ERROR_TEXTS = Map.of(
            "INVALID_DELIVERY_REQUIREMENT_TRANSITION", "yêu cầu không còn chờ xếp chuyến",
            "DELIVERY_REQUIREMENT_NOT_FOUND", "không tìm thấy yêu cầu",
            "REQUIREMENT_PACKAGES_INCOMPLETE", "chưa nhận đủ kiện",
            "REQUIREMENT_PACKAGES_INELIGIBLE", "kiện chưa đủ điều kiện xếp chuyến",
            "REQUIREMENT_PACKAGE_ALREADY_ASSIGNED", "kiện đã thuộc chuyến khác",
            "PACKAGE_FLAGGED", "kiện đang mang cờ",
            "TRIP_NOT_EDITABLE", "chuyến không còn sửa được",
            "TRIP_NOT_FOUND", "không tìm thấy chuyến",
            "NETWORK_ERROR", "lỗi kết nối",
            "TIMEOUT", "quá thời gian chờ");
    private static final String OTHER_ERROR = "lỗi khác";

    private final String publicSystemText;
    private final String appSystemText;
    /** {@code null}: không có kho kiến thức đã duyệt (test dựng tay), system text chỉ có luật và kiến thức cố định. */
    private final ApprovedKnowledge approvedKnowledge;
    /** Chữ đã nối khối kiến thức của lần gần nhất theo kênh, dựng lại chỉ khi khối đổi (không nối chuỗi mỗi lượt). */
    private volatile Joined joinedPublic;
    private volatile Joined joinedApp;

    private record Joined(String block, String text) {
    }

    public AssistantPromptBuilder() {
        this(null);
    }

    @Autowired
    public AssistantPromptBuilder(ApprovedKnowledge approvedKnowledge) {
        String rules = read("assistant/rules.md");
        String knowledge = read("assistant/knowledge.md");
        this.publicSystemText = rules + "\n\n" + knowledge;
        this.appSystemText = publicSystemText + "\n\n" + read("assistant/knowledge-app.md");
        this.approvedKnowledge = approvedKnowledge;
    }

    /**
     * Luật + kiến thức cố định của kênh, rồi (nếu có) khối kiến thức đã duyệt ở CUỐI. Phần đứng trước khối không bao giờ đổi
     * nên điểm đệm prompt của mô hình vẫn có tác dụng; chữ chỉ đổi khi người duyệt duyệt, ngừng dùng hay sửa một mục. Không
     * có mục nào (hay kho chưa dùng được) thì y như chưa có tính năng này.
     */
    public String systemText(AssistantChannel channel) {
        boolean app = channel == AssistantChannel.APP;
        String base = app ? appSystemText : publicSystemText;
        String block = knowledgeBlock(channel);
        if (block.isEmpty()) {
            return base;
        }
        Joined cached = app ? joinedApp : joinedPublic;
        if (cached != null && cached.block().equals(block)) {
            return cached.text();
        }
        Joined joined = new Joined(block, base + "\n\n" + block);
        if (app) {
            joinedApp = joined;
        } else {
            joinedPublic = joined;
        }
        return joined.text();
    }

    /**
     * Chữ system của kênh với một khối kiến thức do nơi gọi dựng (không phải khối đã duyệt hiện có): cho "hỏi thử" một mục
     * chưa được duyệt. Nối cùng cách như {@link #systemText}, nên phần đứng trước khối y hệt một lượt hỏi thật của kênh.
     */
    public String systemTextWith(AssistantChannel channel, String block) {
        String base = channel == AssistantChannel.APP ? appSystemText : publicSystemText;
        return block == null || block.isEmpty() ? base : base + "\n\n" + block;
    }

    /** Khối kiến thức đã duyệt dành cho kênh ({@code APP} gồm cả mục công khai); rỗng khi không có. */
    private String knowledgeBlock(AssistantChannel channel) {
        return approvedKnowledge == null ? "" : approvedKnowledge.block(channel);
    }

    /** Khối NGỮ CẢNH LƯỢT NÀY khi chưa tra được chuyến đang mở; trường sai dạng bị bỏ, không báo lỗi. */
    public String turnContext(AssistantCaller caller, PageContext page, ViewerContext viewer, String locale, Instant now) {
        return turnContext(caller, AssistantPage.of(page), viewer, null, locale, now);
    }

    /**
     * Khối NGỮ CẢNH LƯỢT NÀY. {@code currentTripCode} là mã chuyến đã tra trong công ty của người hỏi: có thì nó là mã
     * chuyến đang xem và thay cho số trong địa chỉ. Không có (không tra được, của công ty khác, khách chưa đăng nhập) thì
     * không có dòng mã chuyến và địa chỉ chuyến bị cắt tới {@code /chuyen}: cả số trong địa chỉ lẫn mã chuyến khung 3D
     * gửi kèm đều là chữ trình duyệt gửi, chưa được xác nhận thì không vào prompt.
     */
    public String turnContext(AssistantCaller caller, AssistantPage page, ViewerContext viewer, String currentTripCode,
                              String locale, Instant now) {
        return turnContext(caller, page, viewer, currentTripCode, null, locale, now);
    }

    /**
     * Như trên, kèm thẻ gần nhất của hội thoại ({@code lastCard}, trống khi hội thoại chưa có thẻ): hai dòng nói thẻ gồm gì
     * và ứng dụng đã báo gì về nó, để lượt này biết việc nối tiếp. Chữ do máy chủ dựng từ {@link CardState}: mã lỗi đổi
     * bằng bảng cố định, tên khách gộp một dòng, không mã số nào.
     */
    public String turnContext(AssistantCaller caller, AssistantPage page, ViewerContext viewer, String currentTripCode,
                              CardState lastCard, String locale, Instant now) {
        String tripCode = matching(TRIP_CODE, currentTripCode);
        StringBuilder out = new StringBuilder("<NGỮ CẢNH LƯỢT NÀY>\n");
        line(out, "Hôm nay", DATE.format(now.atZone(VIETNAM)));
        line(out, "Ngôn ngữ giao diện", normalizeLocale(locale));
        if (caller == null) {
            line(out, "Người hỏi", "khách chưa đăng nhập, ở trang công khai");
        } else {
            line(out, "Vai trò", roleLabel(caller.role()));
            line(out, "Công ty", oneLine(caller.companyName()));
            line(out, "Gói", oneLine(caller.planName()));
        }
        if (page != null) {
            line(out, "Màn đang mở", tripCode != null ? page.pathFor(tripCode) : page.pathWithoutTrip());
        }
        line(out, "Mã chuyến đang xem", tripCode);
        if (viewer != null) {
            line(out, "Mã phương án đang xem", matching(NUMERIC_ID, viewer.loadPlanId()));
            line(out, "Mã kiện đang chọn", matching(PACKAGE_CODE, viewer.selectedPackageCode()));
        }
        if (lastCard != null) {
            cardLines(out, lastCard);
        }
        return out.append("</NGỮ CẢNH LƯỢT NÀY>").toString();
    }

    private static void cardLines(StringBuilder out, CardState card) {
        List<CardState.CardItem> items = card.items().stream().limit(ActionProposal.MAX_ITEMS).toList();
        String trip = matching(TRIP_CODE, card.tripCode());
        String what = card.type() == null || ActionProposal.ASSIGN_REQUIREMENTS.equals(card.type())
                ? "đưa " + items.size() + " yêu cầu giao vào " + (trip == null ? "một chuyến" : "chuyến " + trip)
                : "một thẻ đề xuất";
        line(out, "Thẻ gần nhất", what + "; ứng dụng báo: " + outcomeText(card, items.size()));
        if (!items.isEmpty() && (card.type() == null || ActionProposal.ASSIGN_REQUIREMENTS.equals(card.type()))) {
            boolean unknown = successUnknown(card, items);
            line(out, "Yêu cầu trên thẻ", items.stream().map(item -> itemText(card, item, unknown))
                    .collect(Collectors.joining("; ")));
        }
    }

    /** Số yêu cầu thành công theo lời ứng dụng, trong khoảng 0..{@code total}; thẻ xong mà không báo số là tất cả. */
    private static int okOf(CardState card, int total) {
        return card.okCount() == null ? (CardState.DONE.equals(card.status()) ? total : 0)
                : Math.max(0, Math.min(card.okCount(), total));
    }

    /** Trạng thái của thẻ bằng chữ; kết cục là lời người dùng báo qua ứng dụng, không phải điều máy chủ tự kiểm. */
    private static String outcomeText(CardState card, int total) {
        int ok = okOf(card, total);
        return switch (card.status()) {
            case CardState.DONE, CardState.PARTIAL -> total == 0 ? "đã xác nhận"
                    : "đã xác nhận, " + ok + "/" + total + " thành công";
            case CardState.FAILED -> "đã xác nhận nhưng không yêu cầu nào vào được";
            case CardState.DISMISSED -> "người dùng đã bỏ qua";
            default -> "người dùng chưa bấm Xác nhận";
        };
    }

    /**
     * Số thành công ít hơn số dòng chưa báo lỗi: ứng dụng không nói dòng nào trong số đó vào được, nên dòng nào cũng không
     * được ghi "thành công" (dấu từng dòng không được mâu thuẫn với số đếm).
     */
    private static boolean successUnknown(CardState card, List<CardState.CardItem> items) {
        long failed = items.stream().filter(item -> failureCode(card, item) != null).count();
        return okOf(card, items.size()) < items.size() - failed;
    }

    /** Mã lỗi ứng dụng báo cho dòng này ({@code ""} khi báo lỗi mà không kèm mã), {@code null} khi dòng không có lỗi. */
    private static String failureCode(CardState card, CardState.CardItem item) {
        String ref = matching(CARD_REF, item.ref());
        return ref == null ? null : card.failures().stream().filter(failure -> ref.equals(failure.ref()))
                .map(failure -> failure.code() == null ? "" : failure.code()).findFirst().orElse(null);
    }

    /**
     * {@code R1 "Siêu thị A"}, kèm {@code (thành công)}, {@code (chưa rõ)} hay {@code (lỗi: …)} khi ứng dụng đã báo kết
     * cục. {@code unknown}: xem {@link #successUnknown}. Tên khách nằm trong cặp nháy kép (nháy kép bên trong đã bỏ) để một
     * cái tên cài chữ không viết thêm được một đoạn như {@code ; R2 … (thành công)}.
     */
    private static String itemText(CardState card, CardState.CardItem item, boolean unknown) {
        StringBuilder text = new StringBuilder();
        String ref = matching(CARD_REF, item.ref());
        if (ref != null) {
            text.append(ref);
        }
        String name = quoted(item.customerName());
        if (name == null) {
            name = quoted(item.destination());
        }
        if (name != null) {
            text.append(text.isEmpty() ? "" : " ").append(name);
        }
        String code = failureCode(card, item);
        switch (card.status()) {
            case CardState.DONE, CardState.PARTIAL -> text.append(code != null
                    ? " (lỗi: " + ERROR_TEXTS.getOrDefault(code, OTHER_ERROR) + ")"
                    : unknown ? " (chưa rõ)" : " (thành công)");
            case CardState.FAILED -> text.append(code == null ? " (lỗi)"
                    : " (lỗi: " + ERROR_TEXTS.getOrDefault(code, OTHER_ERROR) + ")");
            default -> {
            }
        }
        return text.toString();
    }

    public static String normalizeLocale(String locale) {
        return "en".equalsIgnoreCase(locale) ? "en" : "vi";
    }

    static String roleLabel(UserRole role) {
        if (role == null) {
            return null;
        }
        return switch (role) {
            case SYSTEM_ADMIN -> "Quản trị hệ thống";
            case SYSTEM_MANAGER -> "Quản lý nền tảng";
            case SYSTEM_SUPPORTER -> "Hỗ trợ khách hàng";
            case ADMIN -> "Quản trị công ty";
            case MANAGER -> "Quản lý công ty";
            case DISPATCHER -> "Điều phối viên";
            case DRIVER -> "Tài xế";
            case WAREHOUSE_WORKER -> "Nhân viên kho";
        };
    }

    private static void line(StringBuilder out, String label, String value) {
        if (value != null && !value.isBlank()) {
            out.append("- ").append(label).append(": ").append(value).append('\n');
        }
    }

    private static String matching(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches() ? value : null;
    }

    /**
     * Tên công ty, tên gói, tên khách: chữ người dùng nhập, nên gộp thành một dòng (ký tự điều khiển, dấu ngắt dòng và
     * ngắt đoạn của Unicode, {@code <} {@code >} thành khoảng trắng) để không mở được dòng hay khối mới; dài quá 120 ký tự thì cắt.
     */
    private static String oneLine(String value) {
        if (value == null) {
            return null;
        }
        String flat = UNSAFE_CHARS.matcher(value).replaceAll(" ").trim();
        return flat.length() > 120 ? flat.substring(0, 120) : flat;
    }

    /** {@link #oneLine} rồi đặt trong cặp nháy kép, nháy kép bên trong bị bỏ; trống thì {@code null}. */
    private static String quoted(String value) {
        String flat = oneLine(value == null ? null : value.replace("\"", ""));
        return flat == null || flat.isBlank() ? null : "\"" + flat + "\"";
    }

    private static String read(String path) {
        try (var in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Thiếu tài nguyên của trợ lý: " + path, e);
        }
    }
}
