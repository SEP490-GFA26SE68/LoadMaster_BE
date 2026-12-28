package fu.se184491.loadmaster_be.dto.request.trip;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public record TripCreateRequest(

        @NotBlank(message = "Tên chuyến không được để trống")
        @Size(max = 150)
        String tripName,

        @NotNull(message = "Thời gian xuất phát không được để trống")
        LocalDateTime departureTime,

        @NotNull(message = "Vui lòng chọn xe")
        @Positive
        Long vehicleId,

        @Positive
        Long driverId,

        @NotNull(message = "Vui lòng chọn kho xuất phát")
        @Positive
        Long originWarehouseId,
        @NotNull @Positive Long destinationWarehouseId,

        // Review 3 giai đoạn 5 (G7): các yêu cầu giao đưa vào chuyến ngay khi tạo, theo thứ tự giao. Vắng = như trước.
        @Size(max = 200)
        List<Long> requirementIds
) {
    public TripCreateRequest(String tripName, LocalDateTime departureTime, Long vehicleId, Long driverId, Long originWarehouseId) {
        this(tripName, departureTime, vehicleId, driverId, originWarehouseId, null, null);
    }

    public TripCreateRequest(String tripName, LocalDateTime departureTime, Long vehicleId, Long driverId,
                             Long originWarehouseId, Long destinationWarehouseId) {
        this(tripName, departureTime, vehicleId, driverId, originWarehouseId, destinationWarehouseId, null);
    }
}
