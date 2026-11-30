package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;

import java.util.Set;

/**
 * Bean chứa công cụ của trợ lý. Mỗi phương thức mang {@code @Tool} (tên snake_case, mô tả cho mô hình) là một công cụ;
 * ai được dùng khai một lần cho cả bean. Công cụ chạy trên luồng của request nên đọc người hỏi từ
 * {@code SecurityContext} như mọi service, không nhận mã người dùng hay công ty làm tham số. Lỗi nghiệp vụ ném
 * {@code AppException}: vòng gọi trả mã cho mô hình.
 */
public interface AssistantTool {

    /** Vai trò được dùng mọi công cụ của bean. */
    Set<UserRole> roles();

    /** Khách chưa đăng nhập (trang công khai) có được dùng không. */
    default boolean guest() {
        return false;
    }

    /** Chỉ có trong lượt hỏi từ khung 3D ({@link ToolScope#viewer()}): công cụ điều khiển phương án đang xem. */
    default boolean needsViewer() {
        return false;
    }

    /**
     * Chỉ có khi ứng dụng khách khai mở được màn ({@link ToolScope#opensPages()}): công cụ mở màn không được mời mô hình
     * dùng khi ứng dụng bỏ qua {@code navigate}.
     */
    default boolean needsOpenPage() {
        return false;
    }

    /**
     * Chỉ có khi ứng dụng khách khai vẽ được thẻ đề xuất ({@link ToolScope#showsProposals()}): công cụ soạn thẻ không
     * được mời mô hình dùng khi ứng dụng bỏ qua {@code proposal}, vì người dùng sẽ nghe "đã soạn thẻ" mà không thấy thẻ.
     */
    default boolean needsProposal() {
        return false;
    }

    /**
     * Chỉ có khi ứng dụng khách khai vẽ được thẻ điều phối ({@link ToolScope#showsCards()}, {@code supports:
     * ["proposal_v2"]}): công cụ soạn thẻ tuyến, tối ưu 3D, duyệt phương án hay duyệt tài xế không được mời mô hình dùng khi
     * ứng dụng không vẽ được các thẻ đó. Một công cụ cần thẻ điều phối có thể dùng chung tên với một công cụ không cần (bản
     * cũ): ứng dụng có {@code proposal_v2} thấy bản cần thẻ, ứng dụng không có thấy bản cũ nguyên lược đồ
     * ({@link AssistantToolRegistry}).
     */
    default boolean needsCards() {
        return false;
    }
}
