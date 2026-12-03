package fu.se184491.loadmaster_be.dto.request.payroll;

import jakarta.validation.constraints.NotNull;

/** Quản lý chấm KPI tháng của một nhân viên kho (Đạt / Không đạt). */
public record WarehousePayrollLineRequest(
        @NotNull Boolean kpiAchieved
) {
}
