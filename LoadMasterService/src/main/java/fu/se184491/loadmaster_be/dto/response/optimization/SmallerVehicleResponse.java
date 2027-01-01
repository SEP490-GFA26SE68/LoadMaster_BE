package fu.se184491.loadmaster_be.dto.response.optimization;

import fu.se184491.loadmaster_be.dto.response.trip.ScheduleConflict;

import java.util.List;

/**
 * Lớp 3 của gợi ý xe (Review 3 giai đoạn 5, chỉ job Ultimate): một xe nhỏ hơn xe của chuyến cũng xếp đủ mọi kiện.
 * Chỉ là gợi ý — kết quả chính của job vẫn tính trên xe của chuyến.
 *
 * @param vehicleId    mã xe nhỏ hơn
 * @param vehicleName  tên xe
 * @param licensePlate biển số
 * @param placed       số kiện xếp được trên xe đó
 * @param total        tổng số kiện
 * @param scheduleConflicts chuyến Nháp / Đã lập kế hoạch khác của xe đó xuất phát cùng ngày (cảnh báo)
 * @param scheduleUnknown   mã chuyến như vậy mà chưa có giờ xuất phát
 */
public record SmallerVehicleResponse(String vehicleId, String vehicleName, String licensePlate,
                                     Integer placed, Integer total,
                                     List<ScheduleConflict> scheduleConflicts, List<String> scheduleUnknown) {

    public SmallerVehicleResponse(String vehicleId, String vehicleName, String licensePlate, Integer placed,
                                  Integer total) {
        this(vehicleId, vehicleName, licensePlate, placed, total, List.of(), List.of());
    }
}
