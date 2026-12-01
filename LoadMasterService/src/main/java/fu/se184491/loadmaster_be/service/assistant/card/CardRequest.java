package fu.se184491.loadmaster_be.service.assistant.card;

/**
 * Điều mô hình xin khi soạn một thẻ, đã bỏ giá trị trống ({@code null}). {@code tripCode} đã kiểm đúng dạng {@code TRIP-…}
 * và viết hoa; {@code option} và {@code claimRef} còn nguyên chữ mô hình đưa, từng thẻ tự chuẩn hoá (bỏ khoảng trắng, viết
 * hoa) vì chỉ thẻ biết nó cần giá trị nào. Mô hình không bao giờ đưa mã số nội bộ: phương án là nhãn A·B·C, đơn nhận chuyến
 * là ký hiệu {@code DN…} do lượt cấp.
 */
public record CardRequest(String tripCode, String option, String claimRef) {
}
