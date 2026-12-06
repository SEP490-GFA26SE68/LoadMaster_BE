package fu.se184491.loadmaster_be.service.import_;

import fu.se184491.loadmaster_be.dto.request.PackageImportRow;
import fu.se184491.loadmaster_be.dto.response.ImportPreviewResult;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.service.import_.Impl.PackageImportValidatorServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Ô hướng đặt sai định dạng là lỗi của dòng (xem trước và xác nhận cùng dùng validate), không phải lỗi 500. */
class PackageImportOrientationValidationTest {

    private final PackageImportValidatorServiceImpl validator = new PackageImportValidatorServiceImpl(
            mock(CargoPackageRepository.class), mock(PackageTypeRepository.class), mock(EntityManager.class));

    private static PackageImportRow row(int index, String code, String orientation) {
        BigDecimal forty = new BigDecimal("40");
        return new PackageImportRow(index, code, "Thùng", forty, forty, forty, new BigDecimal("10"), 1,
                "Kho Bình Dương", orientation, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void invalidOrientationIsARowErrorAndValidOnesPass() {
        ImportPreviewResult result = validator.validate(List.of(
                row(2, "PK-A", "LWH|WLH"),
                row(3, "PK-B", " 0 , 2 "),
                row(4, "PK-C", "0,LWH"),
                row(5, "PK-D", null),
                row(6, "PK-E", "0".repeat(101)),
                row(7, "PK-F", "lwh, hwl")), null);

        assertEquals(List.of(3, 5, 7), result.validRows().stream().map(PackageImportRow::rowIndex).toList());
        assertEquals(List.of(2, 4, 6), result.errors().stream()
                .filter(e -> "orientation".equals(e.field()))
                .peek(e -> assertEquals(ErrorCode.IMPORT_INVALID_ORIENTATION, e.errorCode()))
                .map(e -> e.rowIndex()).toList());
    }
}
