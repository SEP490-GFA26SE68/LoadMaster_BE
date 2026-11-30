package fu.se184491.loadmaster_be.constant.assistant;

/**
 * Trạng thái một mục của kho kiến thức do người duyệt: nháp, đã duyệt (duy nhất trạng thái này đi vào prompt của trợ lý),
 * bị từ chối, hoặc đã ngừng dùng. Sửa một mục ở bất kỳ trạng thái nào đưa nó về {@link #DRAFT}.
 */
public enum KnowledgeStatus {
    DRAFT,
    APPROVED,
    REJECTED,
    RETIRED
}
