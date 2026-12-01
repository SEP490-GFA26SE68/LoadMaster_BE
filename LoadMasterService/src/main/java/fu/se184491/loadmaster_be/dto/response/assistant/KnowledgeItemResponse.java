package fu.se184491.loadmaster_be.dto.response.assistant;

import java.time.Instant;

/**
 * Một mục kiến thức. Không có mã người tạo hay người duyệt: chỉ giờ. {@code decidedAt} trống khi mục chưa được duyệt hay
 * từ chối, hoặc vừa bị sửa và về nháp.
 */
public record KnowledgeItemResponse(
        long id,
        String status,
        String audience,
        String title,
        String body,
        String evalQuestion,
        String evalExpect,
        int sourceCount,
        Instant createdAt,
        Instant decidedAt,
        Instant updatedAt) {
}
