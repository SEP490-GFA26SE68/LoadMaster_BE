package fu.se184491.loadmaster_be.service.assistant.tool.action;

import com.fasterxml.jackson.annotation.JsonInclude;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.output.LinkCatalog;
import fu.se184491.loadmaster_be.service.assistant.output.LinkTarget;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Gắn liên kết tới một màn vào câu trả lời ({@code suggest_link}). Mô hình chỉ chọn đích trong {@link LinkTarget};
 * đường dẫn và nhãn do {@link LinkCatalog} dựng theo vai trò của người hỏi, nên mô hình không bao giờ tự viết URL. Màn
 * người hỏi đang ở không được gắn lại ({@code ALREADY_OPEN}). Mọi người hỏi, kể cả khách. Mở màn ngay
 * ({@code open_page}) là {@link OpenPageTool}, dùng chung cách dựng liên kết ({@link #resolve}) và phép kiểm "đang ở
 * màn đó" ({@link #isOnScreen}) của lớp này.
 */
@Component
@RequiredArgsConstructor
public class LinkTool implements AssistantTool {

    public static final String NAME = "suggest_link";

    /** Trạng thái trong {@link Result#status()} của {@code suggest_link} và {@code open_page}. */
    public static final String ADDED = "ADDED";
    public static final String OPENING = "OPENING";
    public static final String ALREADY_OPEN = "ALREADY_OPEN";
    public static final String NOT_AVAILABLE = "NOT_AVAILABLE";
    public static final String LIMIT_REACHED = "LIMIT_REACHED";

    static final String TARGET_PARAM = """
            Màn cần mở: PRICING bảng giá; TRIAL_SIGNUP đăng ký dùng thử (khách chưa có tài khoản); TRIPS \
            danh sách chuyến; TRIP_DETAIL chi tiết một chuyến; OPTIMIZATION_SETUP thiết lập tối ưu xếp hàng \
            của một chuyến; PLANNER phương án xếp hàng 3D của một chuyến; COMPARE so sánh các phương án của \
            một chuyến; MONITORING giám sát xe đang chạy; REQUIREMENTS yêu cầu giao; PACKAGES kho kiện; \
            BILLING gói và credit của công ty; PAYROLL bảng lương của công ty (quản lý tính và chốt); \
            PAYSLIP phiếu lương của chính người hỏi (điều phối viên, nhân viên kho); PROFILE hồ sơ cá nhân; \
            DRIVER_TRIPS chuyến của tài xế; WAREHOUSE màn làm việc của nhân viên kho; PACKAGE_LOOKUP tra \
            cứu kiện theo mã; TRIP_CLAIMS phiếu tài xế xin nhận chuyến (điều phối viên duyệt); FLEET đội \
            xe; SUPPORT_DESK yêu cầu hỗ trợ của mọi công ty (hỗ trợ khách hàng); GUEST_CONTACTS liên hệ của \
            khách từ trang giới thiệu; COMPANIES danh sách công ty của nền tảng; TRIAL_REQUESTS đơn đăng ký \
            dùng thử chờ duyệt""";

    static final String TRIP_CODE_PARAM = """
            Mã chuyến dạng TRIP-… cho TRIP_DETAIL, OPTIMIZATION_SETUP, PLANNER, COMPARE; bỏ trống là chuyến \
            người dùng đang xem (dòng "Mã chuyến đang xem"); lấy từ kết quả công cụ hoặc ngữ cảnh lượt, không \
            tự đặt""";

    private final CurrentUserService currentUser;
    private final TripLookupHelper trips;

    /**
     * Kết quả của {@code suggest_link} và {@code open_page}: {@code ADDED} / {@code OPENING} kèm nhãn của màn;
     * {@code ALREADY_OPEN} (người hỏi đang ở đúng màn đó, kèm nhãn); {@code NOT_AVAILABLE}; {@code LIMIT_REACHED}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Result(String status, String label) {
    }

    @Override
    public Set<UserRole> roles() {
        return EnumSet.allOf(UserRole.class);
    }

    @Override
    public boolean guest() {
        return true;
    }

    @Tool(name = NAME, description = """
            Gắn một liên kết tới màn của ứng dụng (hoặc bảng giá, trang đăng ký) dưới câu trả lời; hệ thống dựng \
            đường dẫn và nhãn. Dùng khi người dùng cần mở một màn để xem hay làm việc. Không bao giờ tự viết URL \
            hay đường dẫn trong câu trả lời. ADDED: liên kết đã gắn, chỉ cần nhắc tên màn. NOT_AVAILABLE: người hỏi \
            không mở được màn đó (thiếu mã chuyến, hoặc không có chuyến mang mã đó), đừng nhắc tới liên kết. ALREADY_OPEN: người hỏi đang ở \
            đúng màn đó, nói vậy. Tối đa 3 liên kết mỗi câu trả lời (LIMIT_REACHED).""")
    public Result suggestLink(
            @ToolParam(description = TARGET_PARAM) LinkTarget target,
            @ToolParam(required = false, description = TRIP_CODE_PARAM) String tripCode,
            ToolContext context) {
        AssistantTurn turn = AssistantTurn.of(context);
        Optional<AssistantLink> link = resolve(target, tripCode, turn);
        if (link.isEmpty()) {
            return new Result(NOT_AVAILABLE, null);
        }
        if (isOnScreen(target, link.get(), turn)) {
            return new Result(ALREADY_OPEN, link.get().label());
        }
        return turn.addLink(link.get()) ? new Result(ADDED, link.get().label()) : new Result(LIMIT_REACHED, null);
    }

    /**
     * Mã chuyến trống là chuyến người dùng đang xem. Đích ngoài quyền, thiếu mã chuyến hay mã sai dạng thì không có liên
     * kết. Mã mô hình nêu mà khác chuyến đang xem (đã tra trong công ty của người hỏi lúc dựng lượt) phải là chuyến có thật
     * của công ty người hỏi: không có chuyến mang mã đó, hay của công ty khác, thì cũng không có liên kết; đường dẫn mang
     * mã của chuyến tra được, không phải chữ mô hình gõ. Quyền và dạng kiểm bằng {@link LinkCatalog} trước, chỉ khi qua cả
     * hai mới tra cơ sở dữ liệu: khách, vai trò nền tảng, đích không cần mã chuyến không bao giờ chạm tới nó.
     */
    Optional<AssistantLink> resolve(LinkTarget target, String tripCode, AssistantTurn turn) {
        String named = tripCode == null || tripCode.isBlank() ? null : tripCode.strip();
        String current = turn.currentTripCode();
        if (named == null || named.equalsIgnoreCase(current)) {
            return LinkCatalog.resolve(target, current, turn.scope(), turn.locale());
        }
        Optional<AssistantLink> link = LinkCatalog.resolve(target, named, turn.scope(), turn.locale());
        if (link.isEmpty() || !LinkCatalog.needsTrip(target)) {
            return link;
        }
        try {
            Trip trip = trips.requireTrip(named.toUpperCase(Locale.ROOT), currentUser.getCurrentCompanyId());
            return trip == null ? Optional.empty()
                    : LinkCatalog.resolve(target, trip.getTripCode(), turn.scope(), turn.locale());
        } catch (AppException e) {
            return Optional.empty();
        }
    }

    /**
     * Màn Kho có hai dạng dưới một đường dẫn (/kho và /kho?chuyen=…) mà máy chủ chỉ thấy đường dẫn, nên không bao giờ
     * coi là đã mở.
     */
    static boolean isOnScreen(LinkTarget target, AssistantLink link, AssistantTurn turn) {
        return target != LinkTarget.WAREHOUSE && link.to().equals(turn.currentPath());
    }
}
