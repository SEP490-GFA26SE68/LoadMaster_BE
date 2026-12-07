package fu.se184491.loadmaster_be.dto.request.cargo;

import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Biên của các ô số trong PackageRequest (tạo, tạo hàng loạt, sửa kiện): nhỏ
 * nhất, lớn nhất, vượt một chút.
 */
class PackageRequestLimitsTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static PackageRequest base() {
        return PackageRequest.builder()
                .actualWeightKg(new BigDecimal("10"))
                .handlingClass(HandlingClass.STANDARD)
                .destination("Kho Bình Dương")
                .build();
    }

    private static BiConsumer<PackageRequest, String> setter(String field) {
        return switch (field) {
            case "actualLength" -> (r, v) -> r.setActualLength(new BigDecimal(v));
            case "actualWidth" -> (r, v) -> r.setActualWidth(new BigDecimal(v));
            case "actualHeight" -> (r, v) -> r.setActualHeight(new BigDecimal(v));
            case "actualWeightKg" -> (r, v) -> r.setActualWeightKg(new BigDecimal(v));
            case "maxTopLoadKg" -> (r, v) -> r.setMaxTopLoadKg(new BigDecimal(v));
            case "topLoadCapacityKgM2" -> (r, v) -> r.setTopLoadCapacityKgM2(new BigDecimal(v));
            case "minSupportRatio" -> (r, v) -> r.setMinSupportRatio(new BigDecimal(v));
            case "fragilityLevel" -> (r, v) -> r.setFragilityLevel(Integer.valueOf(v));
            case "priority" -> (r, v) -> r.setPriority(Integer.valueOf(v));
            case "maxLayers" -> (r, v) -> r.setMaxLayers(Integer.valueOf(v));
            default -> throw new IllegalArgumentException(field);
        };
    }

    private static Set<String> violations(String field, String value) {
        PackageRequest request = base();
        setter(field).accept(request, value);
        Set<ConstraintViolation<PackageRequest>> found = validator.validate(request);
        return found.stream().map(v -> v.getPropertyPath() + ": " + v.getMessage()).collect(Collectors.toSet());
    }

    @ParameterizedTest(name = "{0} = {1} hợp lệ")
    @CsvSource({
            "actualLength, 0.01", "actualLength, 1500",
            "actualWidth, 0.01", "actualWidth, 1500",
            "actualHeight, 0.01", "actualHeight, 1500",
            "actualWeightKg, 0.01", "actualWeightKg, 20000",
            "fragilityLevel, 0", "fragilityLevel, 5",
            "priority, 0", "priority, 1",
            "priority, 4", "priority, 5",
            "maxLayers, 1", "maxLayers, 20",
            "maxTopLoadKg, 0", "maxTopLoadKg, 50000",
            "topLoadCapacityKgM2, 0", "topLoadCapacityKgM2, 50000",
            "minSupportRatio, 0", "minSupportRatio, 1",
    })
    void acceptsBoundaries(String field, String value) {
        assertEquals(Set.of(), violations(field, value));
    }

    @ParameterizedTest(name = "{0} = {1} bị từ chối: {2}")
    @CsvSource(delimiter = '|', value = {
            "actualLength|0|Chiều dài phải lớn hơn 0 cm",
            "actualLength|1500.01|Chiều dài không quá 1500 cm",
            "actualWidth|0|Chiều rộng phải lớn hơn 0 cm",
            "actualWidth|1500.01|Chiều rộng không quá 1500 cm",
            "actualHeight|0|Chiều cao phải lớn hơn 0 cm",
            "actualHeight|1500.01|Chiều cao không quá 1500 cm",
            "actualWeightKg|0|Khối lượng kiện phải lớn hơn 0",
            "actualWeightKg|20000.01|Khối lượng kiện không quá 20000 kg",
            "fragilityLevel|-1|IMPORT_INVALID_FRAGILITY_LEVEL",
            "fragilityLevel|6|IMPORT_INVALID_FRAGILITY_LEVEL",
            "priority|-1|IMPORT_INVALID_PRIORITY",
            "priority|6|IMPORT_INVALID_PRIORITY",
            "maxLayers|0|Số tầng tối đa phải là số nguyên từ 1 đến 20",
            "maxLayers|21|Số tầng tối đa phải là số nguyên từ 1 đến 20",
            "maxTopLoadKg|-0.01|Tải trên tối đa không được âm",
            "maxTopLoadKg|50000.01|Tải trên tối đa không quá 50000 kg",
            "topLoadCapacityKgM2|-0.01|Sức chịu nén mặt trên không được âm",
            "topLoadCapacityKgM2|50000.01|Sức chịu nén mặt trên không quá 50000 kg/m²",
            "minSupportRatio|-0.01|Tỷ lệ đỡ đáy không được âm",
            "minSupportRatio|1.01|Tỷ lệ đỡ đáy không vượt quá 1",
    })
    void rejectsJustOutside(String field, String value, String message) {
        assertEquals(Set.of(field + ": " + message), violations(field, value));
    }
}
