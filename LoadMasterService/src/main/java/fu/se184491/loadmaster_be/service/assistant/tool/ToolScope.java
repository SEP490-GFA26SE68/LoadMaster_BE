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
 * {@code showsCards}: ứng dụng khách khai vẽ được thẻ điều phối ({@code supports: ["proposal_v2"]}); chỉ khi đó đơn nhận
 * chuyến mới mang ký hiệu {@code DN1…} và công cụ soạn thẻ điều phối mới có. Vẽ được thẻ điều phối thì vẽ được cả thẻ đề
 * xuất, nên {@code showsCards} luôn kéo theo {@code showsProposals}.
 */
public record ToolScope(Set<UserRole> roles, boolean guest, boolean viewer, boolean opensPages,
                        boolean showsProposals, boolean showsCards) {

    public ToolScope {
        roles = roles == null || roles.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(roles));
        viewer = viewer && !guest;
        showsProposals = showsProposals || showsCards;
    }

    public ToolScope(Set<UserRole> roles, boolean guest, boolean viewer, boolean opensPages, boolean showsProposals) {
        this(roles, guest, viewer, opensPages, showsProposals, false);
    }

    public ToolScope(Set<UserRole> roles, boolean guest, boolean viewer) {
        this(roles, guest, viewer, false, false, false);
    }

    public ToolScope(Set<UserRole> roles, boolean guest) {
        this(roles, guest, false, false, false, false);
    }

    public static ToolScope ofGuest() {
        return new ToolScope(Set.of(), true);
    }

    public static ToolScope of(UserRole... roles) {
        return new ToolScope(Set.of(roles), false);
    }

    /** Cùng vai trò, hỏi từ khung 3D. */
    public ToolScope withViewer() {
        return new ToolScope(roles, guest, true, opensPages, showsProposals, showsCards);
    }

    /** Cùng vai trò, từ ứng dụng khách mở được màn. */
    public ToolScope withOpenPages() {
        return new ToolScope(roles, guest, viewer, true, showsProposals, showsCards);
    }

    /** Cùng vai trò, từ ứng dụng khách vẽ được thẻ đề xuất. */
    public ToolScope withProposals() {
        return new ToolScope(roles, guest, viewer, opensPages, true, showsCards);
    }

    /** Cùng vai trò, từ ứng dụng khách vẽ được thẻ điều phối (kéo theo thẻ đề xuất). */
    public ToolScope withCards() {
        return new ToolScope(roles, guest, viewer, opensPages, true, true);
    }
}
