package fu.se184491.loadmaster_be.service.assistant.model;

/**
 * Màn người dùng đang mở, do trình duyệt gửi lên. Chưa kiểm: chỉ {@link AssistantPage#of} đọc {@code path} (làm sạch rồi
 * mới vào prompt, vào công cụ liên kết và vào phép tra chuyến đang mở); {@code title} không dùng ở đâu.
 */
public record PageContext(String path, String title) {
}
