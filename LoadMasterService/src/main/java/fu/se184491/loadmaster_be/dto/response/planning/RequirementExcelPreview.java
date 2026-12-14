package fu.se184491.loadmaster_be.dto.response.planning;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record RequirementExcelPreview(
        int expectedPackageCount,
        List<Destination> destinations,
        List<PackageLine> packages
) {
    public record Destination(
            String stopName,
            String address,
            int packageCount,
            BigDecimal latitude,
            BigDecimal longitude,
            LocalDateTime deadline
    ) {
        public Destination(String stopName, String address, int packageCount) {
            this(stopName, address, packageCount, null, null, null);
        }
    }

    public record PackageLine(
            int rowIndex,
            String customerPackageCode,
            String packageName,
            BigDecimal lengthCm,
            BigDecimal widthCm,
            BigDecimal heightCm,
            BigDecimal weightKg,
            int quantity,
            String stopName,
            String address,
            String note
    ) {}
}
