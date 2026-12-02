package fu.se184491.loadmaster_be.dto.request.assistant;

/**
 * Thân của {@code POST /knowledge/{id}/approve}: {@code updatedAt} là chuỗi y nguyên của bản người duyệt đã đọc. Thiếu hay sai
 * dạng là {@code INVALID_INPUT} (kiểm ở service); bản trong bảng đã đổi là {@code ASSISTANT_KNOWLEDGE_STATE}.
 */
public record KnowledgeVersionRequest(String updatedAt) {
}
