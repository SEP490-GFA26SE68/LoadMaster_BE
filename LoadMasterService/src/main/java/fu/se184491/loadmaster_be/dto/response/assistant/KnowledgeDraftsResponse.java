package fu.se184491.loadmaster_be.dto.response.assistant;

import java.util.List;

/** Các nháp Lumo vừa soạn và đã lưu (0 đến 6 mục, trạng thái {@code DRAFT}). */
public record KnowledgeDraftsResponse(List<KnowledgeItemResponse> created) {
}
