package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.dto.request.PackageImportRow;
import fu.se184491.loadmaster_be.dto.response.ImportPreviewResult;
import fu.se184491.loadmaster_be.dto.response.RowError;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.service.import_.Impl.PackageImportValidatorServiceImpl;
import fu.se184491.loadmaster_be.service.qr.Impl.AesQrTokenServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-06 Batch CSV/Excel Import &amp; Box QR Generation: row validation of {@link PackageImportValidatorServiceImpl} (called
 * with no company so the DB duplicate lookup is skipped) and the AES token of {@link AesQrTokenServiceImpl}.
 */
@ExtendWith(MockitoExtension.class)
class CommitmentF06ImportAndQrTest {

    @Mock private CargoPackageRepository cargoPackageRepository;
    @Mock private PackageTypeRepository packageTypeRepository;
    @Mock private EntityManager entityManager;
    @InjectMocks private PackageImportValidatorServiceImpl validator;

    private static BigDecimal dec(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static PackageImportRow row(int index, String code, String lengthCm, String weightKg, int quantity,
                                        String maxTopLoadKg, String destination) {
        return new PackageImportRow(index, code, "Thùng", dec(lengthCm), dec("40"), dec("40"), dec(weightKg), quantity,
                destination, null, null, null, null, dec(maxTopLoadKg), null, null, null, null, null, null, null, null);
    }

    private static Set<String> fieldsOfRow(ImportPreviewResult result, int rowIndex) {
        return result.errors().stream().filter(e -> e.rowIndex() == rowIndex)
                .map(RowError::field).collect(Collectors.toSet());
    }

    @Test
    @DisplayName("TC-F06-01 – valid rows pass validation and are returned for saving")
    void tcF06_01_validRowsPass() {
        ImportPreviewResult result = validator.validate(List.of(
                row(2, "PK-A", "60", "12.5", 3, "50", "Kho Bình Dương"),
                row(3, "PK-B", "120.25", "30", 1, null, "Quận 7")), null);

        assertEquals(2, result.totalRows());
        assertEquals(2, result.validCount());
        assertFalse(result.hasErrors());
        assertEquals(List.of(2, 3), result.validRows().stream().map(PackageImportRow::rowIndex).toList());
    }

    @Test
    @DisplayName("TC-F06-02 – invalid rows are reported with row and column; only valid rows are kept")
    void tcF06_02_invalidRowsReportRowAndColumn() {
        ImportPreviewResult result = validator.validate(List.of(
                row(2, "PK-A", "60", "12.5", 1, "50", "Kho Bình Dương"),
                row(3, "PK-B", "0", "-1", 1, "-5", " "),
                row(4, "PK-A", "60", "10", 1, null, "Quận 7")), null);

        // Mã kiện khách được trùng (mã quét do hệ thống sinh lúc xác nhận): dòng 4 cùng mã PK-A với dòng 2 vẫn hợp lệ.
        assertEquals(2, result.validCount());
        assertEquals(List.of(2, 4), result.validRows().stream().map(PackageImportRow::rowIndex).toList());
        assertEquals(Set.of("lengthCm", "weightKg", "maxTopLoadKg", "destination"), fieldsOfRow(result, 3));
        assertTrue(result.errors().stream().anyMatch(e -> e.rowIndex() == 3
                && e.errorCode() == ErrorCode.IMPORT_INVALID_MAX_TOP_LOAD));
        assertEquals(Set.of(), fieldsOfRow(result, 4));
    }

    @Test
    @DisplayName("TC-F06-03 – boundary: 2 decimals accepted, 3 rejected; 1000 physical boxes accepted, 1001 rejected")
    void tcF06_03_decimalScaleAndBatchSizeBoundaries() {
        ImportPreviewResult scale = validator.validate(List.of(
                row(2, "PK-A", "60.25", "1", 1, null, "Q1"),
                row(3, "PK-B", "60.255", "1", 1, null, "Q1")), null);
        assertEquals(List.of(2), scale.validRows().stream().map(PackageImportRow::rowIndex).toList());
        assertEquals(ErrorCode.IMPORT_DECIMAL_SCALE_EXCEEDED, scale.errors().get(0).errorCode());

        ImportPreviewResult thousand = validator.validate(List.of(row(2, "PK-A", "60", "1", 1000, null, "Q1")), null);
        assertEquals(1, thousand.validCount());

        ImportPreviewResult tooMany = validator.validate(List.of(row(2, "PK-A", "60", "1", 1001, null, "Q1")), null);
        assertEquals(0, tooMany.validCount());
        assertEquals(ErrorCode.BATCH_SIZE_LIMIT_EXCEEDED, tooMany.errors().get(0).errorCode());
    }

    @Test
    @DisplayName("TC-F06-04 – the box QR token is AES-encrypted deterministically and decrypts back; a wrong key fails")
    void tcF06_04_qrTokenRoundTripsAndWrongKeyFails() {
        AesQrTokenServiceImpl aes = new AesQrTokenServiceImpl("commitment-test-secret");
        String plain = "LM-PK-000123";

        String cipher = aes.encrypt(plain);

        assertNotEquals(plain, cipher);
        assertEquals(cipher, aes.encrypt(plain), "same token -> same ciphertext (stored and looked up by value)");
        assertEquals(plain, aes.decrypt(cipher));
        AppException wrongKey = assertThrows(AppException.class,
                () -> new AesQrTokenServiceImpl("another-secret").decrypt(cipher));
        assertEquals(ErrorCode.QR_ENCRYPTION_FAILED, wrongKey.getErrorCode());
        assertThrows(IllegalStateException.class, () -> new AesQrTokenServiceImpl(" "));
    }
}
