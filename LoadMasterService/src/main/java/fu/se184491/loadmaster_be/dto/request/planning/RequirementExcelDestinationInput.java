package fu.se184491.loadmaster_be.dto.request.planning;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record RequirementExcelDestinationInput(
        BigDecimal latitude,
        BigDecimal longitude,
        String deadline
) {
    public LocalDateTime deadlineAt() {
        if (deadline == null || deadline.isBlank()) {
            return null;
        }
        return LocalDateTime.parse(deadline);
    }
}
