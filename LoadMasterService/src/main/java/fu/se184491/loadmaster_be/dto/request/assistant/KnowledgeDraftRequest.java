package fu.se184491.loadmaster_be.dto.request.assistant;

/**
 * Nhờ Lumo soạn nháp từ câu yếu của {@code days} ngày gần nhất (1 đến 30). Thiếu hay ngoài khoảng là {@code INVALID_INPUT}:
 * service kiểm sau khi biết bảng học có sẵn hay chưa (chưa có thì 503 đứng trước).
 */
public record KnowledgeDraftRequest(Integer days) {
}
