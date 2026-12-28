package fu.se184491.loadmaster_be.service.assistant.prompt;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.service.assistant.card.CardLabels;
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
 *
 * <p>Khách của trang công khai có luật riêng ({@code rules-guest.md}: tư vấn mọi chuyện vận chuyển) kèm kiến thức vận tải;
 * người đã đăng nhập giữ {@code rules.md} (chỉ nói về LoadMaster, số đọc bằng công cụ).
 */
@Component
public class AssistantPromptBuilder {

    static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private static final Pattern TRIP_CODE = Pattern.compile("^TRIP-[A-Z0-9-]{1,40}$");
    private static final Pattern NUMERIC_ID = Pattern.compile("^[0-9]{1,19}$");
    private static final Pattern PACKAGE_CODE = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern CARD_REF = Pattern.compile("^R[0-9]{1,4}$");
    /** Nhãn phương án A, B, C…: đúng một chữ in hoa (như ứng dụng đọc). */
    private static final Pattern OPTION_LABEL = Pattern.compile("^[A-Z]$");
    /**
     * Ký tự điều khiển (ASCII lẫn C1 như U+0085), dấu ngắt dòng và ngắt đoạn Unicode, hai dấu góc: bị thay bằng khoảng trắng
     * khi gộp một dòng. {@code \p{Cc}} chứ không phải {@code \p{Cntrl}}, vì {@code \p{Cntrl}} chỉ là ASCII.
     */
    private static final Pattern UNSAFE_CHARS = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}<>]+");
    /**
     * Ký tự định dạng Unicode ({@code \p{Cf}}): đổi chiều chữ (U+202E, U+2066…), độ rộng bằng không (U+200B, U+200D), dấu nối
     * mềm, BOM. Không thấy được nhưng đổi cách chữ hiện ra hay lọt qua phép so chuỗi: bỏ hẳn (không thành khoảng trắng).
     */
    private static final Pattern FORMAT_CHARS = Pattern.compile("\\p{Cf}+");

    /** Ứng dụng không biết lời gọi API đã tới nơi chưa (mất mạng, quá giờ): kết quả thật phải đọc lại bằng công cụ. */
    private static final String UNKNOWN_RESULT = "chưa rõ đã thực hiện chưa, cần đọc lại bằng công cụ";
    /** Lý do đứng trước kết quả chưa rõ: người dùng hỏi "vì sao" thì mô hình nói được, không bảo là không có lý do. */
    private static final String NETWORK_LOST = "mất kết nối, " + UNKNOWN_RESULT;
    private static final String TIMED_OUT = "quá giờ chờ, " + UNKNOWN_RESULT;
    private static final String NETWORK_ERROR = "NETWORK_ERROR";
    private static final String TIMEOUT = "TIMEOUT";

    /**
     * Mã lỗi của các API mà thẻ gọi (đưa yêu cầu vào chuyến, tối ưu tuyến, duyệt phương án, duyệt đơn nhận chuyến, chạy tối ưu
     * 3D) và của ứng dụng đổi sang chữ. Mã ứng dụng báo về chỉ được dùng để tra bảng này: mã lạ là {@link #OTHER_ERROR}, mã
     * thô không bao giờ vào prompt. Hai mã ứng dụng tự gặp ({@code NETWORK_ERROR}, {@code TIMEOUT}) là "chưa rõ kết quả".
     */
    private static final Map<String, String> ERROR_TEXTS = Map.ofEntries(
            Map.entry("INVALID_DELIVERY_REQUIREMENT_TRANSITION", "yêu cầu không còn chờ xếp chuyến"),
            Map.entry("DELIVERY_REQUIREMENT_NOT_FOUND", "không tìm thấy yêu cầu"),
            Map.entry("REQUIREMENT_PACKAGES_INCOMPLETE", "chưa nhận đủ kiện"),
            Map.entry("REQUIREMENT_PACKAGES_INELIGIBLE", "kiện chưa đủ điều kiện xếp chuyến"),
            Map.entry("REQUIREMENT_PACKAGE_ALREADY_ASSIGNED", "kiện đã thuộc chuyến khác"),
            Map.entry("PACKAGE_FLAGGED", "kiện đang mang cờ"),
            Map.entry("TRIP_NOT_EDITABLE", "chuyến không còn sửa được"),
            Map.entry("TRIP_NOT_FOUND", "không tìm thấy chuyến"),
            Map.entry(NETWORK_ERROR, NETWORK_LOST),
            Map.entry(TIMEOUT, TIMED_OUT),
            // Lần chạy tối ưu 3D kết thúc không có phương án (mã là trạng thái của lần chạy hay mã lỗi của API)
            Map.entry("NO_SOLUTION", "không tìm được phương án xếp"),
            Map.entry("FAILED", "lần tối ưu bị lỗi"),
            Map.entry("CANCELLED", "lần tối ưu bị huỷ"),
            Map.entry("INSUFFICIENT_CREDITS", "không đủ credit"),
            // 402 của API tối ưu không kèm mã: ứng dụng báo PAYMENT_REQUIRED
            Map.entry("PAYMENT_REQUIRED", "không đủ credit"),
            // Thẻ tuyến, duyệt phương án xếp hàng, duyệt đơn nhận chuyến
            Map.entry("TRIP_HAS_NO_STOPS", "chuyến chưa có điểm giao"),
            Map.entry("ROUTE_PLAN_ALREADY_APPROVED", "phương án tuyến này đã được duyệt"),
            Map.entry("PLAN_ALREADY_APPROVED", "phương án xếp hàng này đã được duyệt"),
            Map.entry("PLAN_STALE", "phương án xếp hàng đã lỗi thời"),
            Map.entry("PLAN_INCOMPLETE", "phương án xếp hàng còn kiện chưa xếp"),
            Map.entry("PLAN_TRIP_NOT_PLANNED", "chuyến không còn ở trạng thái Đã lập kế hoạch"),
            Map.entry("TRIP_CLAIM_ALREADY_DECIDED", "đơn nhận chuyến đã được xử lý"),
            Map.entry("TRIP_CLAIM_TRIP_TAKEN", "chuyến đã có tài xế"),
            Map.entry("TRIP_CLAIM_TRIP_NOT_OPEN", "chuyến không còn mở nhận tài xế"),
            // Nhận lệnh chạy tối ưu 3D (quyền gói, thuật toán, chống chạy trùng) và engine từ chối
            Map.entry("OPTIMIZATION_ENTITLEMENT_REQUIRED", "gói của công ty chưa có hoặc đã hết hạn"),
            Map.entry("OPTIMIZATION_TIER_INVALID", "cấu hình thuật toán của gói không hợp lệ"),
            Map.entry("OPTIMIZATION_SERVICE_UNAVAILABLE", "dịch vụ tối ưu xếp hàng đang không khả dụng"),
            Map.entry("OPTIMIZATION_IDEMPOTENCY_CONFLICT", "mã yêu cầu đã dùng cho một lần chạy khác"),
            Map.entry("PACKING_PROFILE_ORIENTATION_INVALID", "cấu hình xoay kiện không hợp lệ nên lần tối ưu bị từ chối"));
    private static final String OTHER_ERROR = "lỗi khác";
    /**
     * Lời dặn đặt ngay cạnh trạng thái "chưa bấm": mô hình thấy một thẻ chưa bấm thì hay nhắc "nhớ bấm Xác nhận" cuối câu trả
     * lời cho một câu hỏi không dính tới thẻ (luật ở {@code rules.md} một mình không đủ); đặt lời dặn ở chỗ nó đọc trạng thái
     * thì mới giữ được.
     */
    private static final String ONLY_ON_REQUEST = "chỉ nhắc khi họ hỏi về thẻ này";
    private static final String UNPRESSED = "người dùng chưa bấm Xác nhận (" + ONLY_ON_REQUEST + ")";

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
        String knowledge = read("assistant/knowledge.md");
        this.publicSystemText = read("assistant/rules-guest.md") + "\n\n" + knowledge + "\n\n"
                + read("assistant/knowledge-transport.md");
        this.appSystemText = read("assistant/rules.md") + "\n\n" + knowledge + "\n\n"
                + read("assistant/knowledge-app.md");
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
        boolean singleTask = ActionProposal.isSingleTask(card.type());
        boolean assign = card.type() == null || ActionProposal.ASSIGN_REQUIREMENTS.equals(card.type());
        List<CardState.CardItem> items = singleTask ? List.of()
                : card.items().stream().limit(ActionProposal.MAX_ITEMS).toList();
        String trip = matching(TRIP_CODE, card.tripCode());
        String what;
        String outcome;
        if (singleTask) {
            what = CardLabels.describe(card.type(), matching(OPTION_LABEL, card.option()), quoted(card.driver()), trip);
            outcome = taskOutcomeText(card);
        } else {
            what = assign
                    ? "đưa " + items.size() + " yêu cầu giao vào " + (trip == null ? "một chuyến" : "chuyến " + trip)
                    : "một thẻ đề xuất";
            outcome = outcomeText(card, items);
        }
        line(out, "Thẻ gần nhất", what + "; ứng dụng báo: " + outcome);
        if (!items.isEmpty() && assign) {
            boolean unknown = successUnknown(card, items);
            line(out, "Yêu cầu trên thẻ", items.stream().map(item -> itemText(card, item, unknown))
                    .collect(Collectors.joining("; ")));
        }
        // Chuỗi bước chỉ còn sống khi thẻ còn mở hoặc đã xong: web chỉ tự đi tiếp sau thẻ DONE (assistant-chain.ts), nên thẻ bị
        // bỏ qua, lỗi hay chỉ xong một phần là chuỗi đã dừng, và "các bước còn lại" không còn là việc mô hình nên tự soạn tiếp
        boolean chainAlive = CardState.OPEN.equals(card.status()) || CardState.DONE.equals(card.status());
        List<String> remaining = chainAlive ? CardLabels.nextSteps(card.nextSteps(), card.type()) : List.of();
        if (!remaining.isEmpty()) {
            line(out, "Các bước còn lại của kế hoạch", remaining.stream().map(CardLabels::stepName)
                    .collect(Collectors.joining(", ")));
        }
    }

    /**
     * Số yêu cầu thành công theo lời ứng dụng, trong khoảng 0..(số dòng − số dòng đã báo lỗi); thẻ xong mà không báo số là
     * mọi dòng chưa lỗi. Ứng dụng nói nhiều thành công hơn số dòng còn lại thì bị kẹp: không thể "3/3" khi một dòng đã lỗi.
     */
    private static int okOf(CardState card, List<CardState.CardItem> items) {
        int total = items.size();
        long failed = items.stream().filter(item -> failureCode(card, item) != null).count();
        int reported = card.okCount() == null ? (CardState.DONE.equals(card.status()) ? total : 0) : card.okCount();
        return (int) Math.max(0, Math.min(reported, total - failed));
    }

    /** Trạng thái của thẻ bằng chữ; kết cục là lời người dùng báo qua ứng dụng, không phải điều máy chủ tự kiểm. */
    private static String outcomeText(CardState card, List<CardState.CardItem> items) {
        int total = items.size();
        int ok = okOf(card, items);
        return switch (card.status()) {
            case CardState.DONE, CardState.PARTIAL -> total == 0 ? "đã xác nhận"
                    : "đã xác nhận, " + ok + "/" + total + " thành công";
            case CardState.FAILED -> "đã xác nhận nhưng không yêu cầu nào vào được";
            case CardState.DISMISSED -> "người dùng đã bỏ qua";
            default -> UNPRESSED;
        };
    }

    /**
     * Kết cục của thẻ một việc bằng chữ. Kết quả không chắc (mất mạng, quá giờ, báo "xong" mà không có thành công nào) thì nói
     * thẳng là phải đọc lại bằng công cụ. Thẻ chạy tối ưu 3D chưa bấm có thể đã bấm mà chưa báo về hay đang chạy.
     */
    private static String taskOutcomeText(CardState card) {
        boolean optimization = ActionProposal.RUN_OPTIMIZATION.equals(card.type());
        String code = taskFailureCode(card);
        return switch (card.status()) {
            case CardState.DONE, CardState.PARTIAL -> taskSucceeded(card, code)
                    ? "đã xác nhận, thực hiện xong"
                    : "đã xác nhận, chưa rõ kết quả, cần đọc lại bằng công cụ";
            case CardState.FAILED -> {
                if (NETWORK_ERROR.equals(code) || TIMEOUT.equals(code)) {
                    yield optimization && TIMEOUT.equals(code)
                            ? "đã xác nhận, lần tối ưu quá giờ, đọc lại bằng công cụ"
                            : "đã xác nhận, " + ERROR_TEXTS.get(code);
                }
                String failed = optimization ? "đã xác nhận, lần tối ưu không thành"
                        : "đã xác nhận nhưng không thực hiện được";
                yield code == null ? failed : failed + " (lỗi: " + ERROR_TEXTS.getOrDefault(code, OTHER_ERROR) + ")";
            }
            case CardState.DISMISSED -> "người dùng đã bỏ qua";
            default -> optimization ? "người dùng chưa bấm, hoặc đã bấm và lần chạy đang diễn ra (công cụ chỉ thấy phương án khi chạy "
                    + "xong; " + ONLY_ON_REQUEST + ")"
                    : UNPRESSED;
        };
    }

    /** Ứng dụng báo thành công cho thẻ một việc: ít nhất một thành công (hay thẻ xong không kèm số) và không kèm lỗi. */
    private static boolean taskSucceeded(CardState card, String failureCode) {
        boolean counted = card.okCount() == null ? CardState.DONE.equals(card.status()) : card.okCount() >= 1;
        return counted && failureCode == null;
    }

    /** Mã lỗi đầu tiên ứng dụng báo cho thẻ một việc ({@code ""} khi báo lỗi mà không kèm mã), {@code null} khi không có. */
    private static String taskFailureCode(CardState card) {
        return card.failures().stream().findFirst().map(failure -> failure.code() == null ? "" : failure.code())
                .orElse(null);
    }

    /**
     * Số thành công ít hơn số dòng chưa báo lỗi: ứng dụng không nói dòng nào trong số đó vào được, nên dòng nào cũng không
     * được ghi "thành công" (dấu từng dòng không được mâu thuẫn với số đếm).
     */
    private static boolean successUnknown(CardState card, List<CardState.CardItem> items) {
        long failed = items.stream().filter(item -> failureCode(card, item) != null).count();
        return okOf(card, items) < items.size() - failed;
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
     * ngắt đoạn của Unicode, {@code <} {@code >} thành khoảng trắng; ký tự định dạng không thấy được bị bỏ hẳn) để không mở
     * được dòng hay khối mới; dài quá 120 ký tự thì cắt.
     */
    private static String oneLine(String value) {
        if (value == null) {
            return null;
        }
        String flat = UNSAFE_CHARS.matcher(FORMAT_CHARS.matcher(value).replaceAll("")).replaceAll(" ").trim();
        return flat.length() > 120 ? flat.substring(0, 120) : flat;
    }

    /**
     * Tên (khách, điểm đến, tài xế) đúng như prompt hiển thị: nháy kép bị bỏ rồi {@link #oneLine}; trống thì {@code null}.
     * Chữ này cũng là chữ nạp lại cho bộ lọc ký hiệu của lượt ({@code AssistantTurn#seedRef}): mô hình chỉ thấy chữ này nên
     * chỉ có thể chép lại chữ này, và bộ lọc phải so với đúng nó.
     */
    public static String shownName(String value) {
        String flat = oneLine(value == null ? null : value.replace("\"", ""));
        return flat == null || flat.isBlank() ? null : flat;
    }

    /** {@link #shownName} đặt trong cặp nháy kép; trống thì {@code null}. */
    public static String quoted(String value) {
        String flat = shownName(value);
        return flat == null ? null : "\"" + flat + "\"";
    }

    private static String read(String path) {
        try (var in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Thiếu tài nguyên của trợ lý: " + path, e);
        }
    }
}
