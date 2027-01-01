package fu.se184491.loadmaster_be.dto.response.trip;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Gợi ý xe (Review 3 giai đoạn 5, _fix/r3/gd5/thiet-ke.md mục 4.1) — chung cho {@code POST /api/trips/vehicle-suggestions}
 * (trước khi có chuyến) và {@code GET /api/trips/{id}/vehicle-suggestions}.
 *
 * <p>{@code verdict}: RECOMMENDED (có xe xếp đủ ở lớp 2) · NOT_FOUND (có xe qua lớp 1, không xe nào xếp đủ — "chưa tìm ra")
 * · CANNOT_FIT (không xe rảnh nào qua lớp 1 — "chắc chắn không vừa") · NO_VEHICLE (không có xe rảnh ở kho) · UNCHECKED
 * (chưa xếp thử: cờ tắt hoặc dịch vụ tối ưu lỗi). {@code vehicles[].result}: RECOMMENDED (đúng một xe, nhỏ nhất xếp đủ) ·
 * FITS · NOT_TRIED · SHORT · EXCLUDED.</p>
 *
 * <p>{@code vehicles[].scheduleConflicts}: chuyến Nháp / Đã lập kế hoạch khác của xe xuất phát cùng ngày — chỉ cảnh báo, xe vẫn
 * chọn được. {@code scheduleUnknown}: mã các chuyến như vậy mà chưa có giờ xuất phát.</p>
 */
public record VehicleSuggestionsResponse(
        String verdict,
        boolean packingChecked,
        Cargo cargo,
        String recommendedVehicleId,
        List<Item> vehicles
) {
    public record Cargo(int count, BigDecimal totalKg, BigDecimal totalCm3) {
    }

    public record Item(
            TripVehicleConfigResponse vehicle,
            String status,
            boolean current,
            String result,
            boolean selectable,
            Integer placed,
            int total,
            List<Reason> reasons,
            List<ScheduleConflict> scheduleConflicts,
            List<String> scheduleUnknown
    ) {
    }

    /** Lý do loại / ghi chú: mã lớp 1 (CARGO_*, AXLE_CAPACITY_EXCEEDED), rảnh (VEHICLE_*), lớp 2 (PACKING_SHORT). */
    public record Reason(String code, Map<String, Object> params) {
    }
}
