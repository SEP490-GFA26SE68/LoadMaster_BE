package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;

import java.util.EnumSet;
import java.util.Set;

/**
 * Phạm vi công cụ của một lượt: khách, hoặc người đăng nhập với các vai trò của họ (hợp các vai trò). {@code viewer}: lượt
 * hỏi từ khung 3D có mã phương án (công cụ điều khiển khung 3D chỉ có khi đó); khách không bao giờ có.
 * {@code opensPages}: ứng dụng khách khai mở được màn ({@code supports: ["open_page"]} trong yêu cầu); công cụ mở màn chỉ
 * có khi đó, vì app di động và web bản cũ bỏ qua {@code navigate} nên mô hình sẽ nói "đang mở" mà không màn nào mở.
 * {@code showsProposals}: ứng dụng khách khai vẽ được thẻ đề xuất ({@code supports: ["proposal"]}); chỉ khi đó kết quả
 * công cụ mới mang ký hiệu để dựng thẻ và công cụ soạn thẻ mới được mời mô hình dùng; app di động và web bản cũ nhận đúng
 * kết quả cũ, không có công cụ đó.
 */
public record ToolScope(Set<UserRole> roles, boolean guest, boolean viewer, boolean opensPages,
                        boolean showsProposals) {

    public ToolScope {
        roles = roles == null || roles.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(roles));
        viewer = viewer && !guest;
    }

    public ToolScope(Set<UserRole> roles, boolean guest, boolean viewer) {
        this(roles, guest, viewer, false, false);
    }

    public ToolScope(Set<UserRole> roles, boolean guest) {
        this(roles, guest, false, false, false);
    }

    public static ToolScope ofGuest() {
        return new ToolScope(Set.of(), true);
    }

    public static ToolScope of(UserRole... roles) {
        return new ToolScope(Set.of(roles), false);
    }

    /** Cùng vai trò, hỏi từ khung 3D. */
    public ToolScope withViewer() {
        return new ToolScope(roles, guest, true, opensPages, showsProposals);
    }

    /** Cùng vai trò, từ ứng dụng khách mở được màn. */
    public ToolScope withOpenPages() {
        return new ToolScope(roles, guest, viewer, true, showsProposals);
    }

    /** Cùng vai trò, từ ứng dụng khách vẽ được thẻ đề xuất. */
    public ToolScope withProposals() {
        return new ToolScope(roles, guest, viewer, opensPages, true);
    }
}
