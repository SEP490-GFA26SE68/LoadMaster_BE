package fu.se184491.loadmaster_be.dto.response.optimization;

/**
 * Lớp 3 của gợi ý xe (Review 3 giai đoạn 5, chỉ job Ultimate): một xe nhỏ hơn xe của chuyến cũng xếp đủ mọi kiện.
 * Chỉ là gợi ý — kết quả chính của job vẫn tính trên xe của chuyến.
 *
 * @param vehicleId    mã xe nhỏ hơn
 * @param vehicleName  tên xe
 * @param licensePlate biển số
 * @param placed       số kiện xếp được trên xe đó
 * @param total        tổng số kiện
 */
public record SmallerVehicleResponse(String vehicleId, String vehicleName, String licensePlate,
                                     Integer placed, Integer total) {
}
