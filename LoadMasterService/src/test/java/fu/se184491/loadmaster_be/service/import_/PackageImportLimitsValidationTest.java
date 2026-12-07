package fu.se184491.loadmaster_be.service.import_;

import fu.se184491.loadmaster_be.dto.request.PackageImportRow;
import fu.se184491.loadmaster_be.dto.response.ImportPreviewResult;
import fu.se184491.loadmaster_be.dto.response.RowError;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.service.import_.Impl.PackageImportValidatorServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * Biên của các ô số khi nhập file: giá trị ngoài khoảng là lỗi của dòng, kèm
 * tên ô và mã của ô đó.
 */
class PackageImportLimitsValidationTest {

    private final PackageImportValidatorServiceImpl validator = new PackageImportValidatorServiceImpl(
            mock(CargoPackageRepository.class), mock(PackageTypeRepository.class), mock(EntityManager.class));

    private static BigDecimal dec(String value) {
        return new BigDecimal(value);
    }

    /** Một dòng hợp lệ, chỉ đổi đúng ô được kiểm. */
    private static PackageImportRow row(String field, String value) {
        BigDecimal length = dec("40"), width = dec("40"), height = dec("40"), weight = dec("10");
        BigDecimal maxTopLoad = null, minSupport = null;
        Integer fragility = null, maxLayers = null, priority = null;
        switch (field) {
            case "lengthCm" -> length = dec(value);
            case "widthCm" -> width = dec(value);
            case "heightCm" -> height = dec(value);
            case "weightKg" -> weight = dec(value);
            case "maxTopLoadKg" -> maxTopLoad = dec(value);
            case "minSupportRatio" -> minSupport = dec(value);
            case "fragilityLevel" -> fragility = Integer.valueOf(value);
            case "maxLayers" -> maxLayers = Integer.valueOf(value);
            case "priority" -> priority = Integer.valueOf(value);
            default -> throw new IllegalArgumentException(field);
        }
        return new PackageImportRow(2, "PK-A", "Thùng", length, width, height, weight, 1, "Kho Bình Dương",
                null, null, fragility, null, maxTopLoad, maxLayers, minSupport, priority, null, null, null, null, null);
    }

    @ParameterizedTest(name = "{0} = {1} hợp lệ")
    @CsvSource({
            "lengthCm, 0.01", "lengthCm, 1500", "widthCm, 0.01", "widthCm, 1500", "heightCm, 0.01", "heightCm, 1500",
            "weightKg, 0.01", "weightKg, 20000",
            "fragilityLevel, 0", "fragilityLevel, 5",
            "priority, 0", "priority, 1",
            "priority, 4", "priority, 5",
            "maxLayers, 1", "maxLayers, 20",
            "maxTopLoadKg, 0", "maxTopLoadKg, 50000",
            "minSupportRatio, 0", "minSupportRatio, 1",
    })
    void acceptsBoundaries(String field, String value) {
        ImportPreviewResult result = validator.validate(List.of(row(field, value)), null);
        assertEquals(List.of(), result.errors());
        assertEquals(1, result.validCount());
    }

    @ParameterizedTest(name = "{0} = {1} → {2}")
    @CsvSource({
            "lengthCm, 0, IMPORT_INVALID_LENGTH", "lengthCm, 1500.01, IMPORT_INVALID_LENGTH",
            "widthCm, 0, IMPORT_INVALID_WIDTH", "widthCm, 1500.01, IMPORT_INVALID_WIDTH",
            "heightCm, 0, IMPORT_INVALID_HEIGHT", "heightCm, 1500.01, IMPORT_INVALID_HEIGHT",
            "weightKg, 0, IMPORT_INVALID_WEIGHT", "weightKg, 20000.01, IMPORT_INVALID_WEIGHT",
            "fragilityLevel, -1, IMPORT_INVALID_FRAGILITY_LEVEL", "fragilityLevel, 6, IMPORT_INVALID_FRAGILITY_LEVEL",
            "priority, -1, IMPORT_INVALID_PRIORITY",
            "priority, 6, IMPORT_INVALID_PRIORITY",
            "maxLayers, 0, IMPORT_INVALID_MAX_LAYERS", "maxLayers, 21, IMPORT_INVALID_MAX_LAYERS",
            "maxTopLoadKg, -0.01, IMPORT_INVALID_MAX_TOP_LOAD", "maxTopLoadKg, 50000.01, IMPORT_INVALID_MAX_TOP_LOAD",
            "minSupportRatio, -0.01, IMPORT_INVALID_MIN_SUPPORT_RATIO",
            "minSupportRatio, 1.01, IMPORT_INVALID_MIN_SUPPORT_RATIO",
    })
    void rejectsJustOutsideAsRowError(String field, String value, ErrorCode code) {
        ImportPreviewResult result = validator.validate(List.of(row(field, value)), null);
        assertEquals(0, result.validCount());
        assertEquals(List.of(new RowError(2, field, code)), result.errors());
    }
}
