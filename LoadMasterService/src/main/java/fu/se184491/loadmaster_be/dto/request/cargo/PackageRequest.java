package fu.se184491.loadmaster_be.dto.request.cargo;

import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.service.cargo.PackageLimits;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.*;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.util.List;
import java.util.HashSet;
import jakarta.validation.constraints.AssertTrue;
import com.fasterxml.jackson.annotation.JsonIgnore;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PackageRequest {

    public static final String ORIENTATION_PATTERN = "(?i)\\s*(?:[0-5](?:\\s*,\\s*[0-5])*|(?:LWH|LHW|WLH|WHL|HLW|HWL)(?:\\s*,\\s*(?:LWH|LHW|WLH|WHL|HLW|HWL))*)?\\s*";

    // Thông tin liên kết hiện có
    private Long orderId;

    private Long packageTypeId;

    @Positive
    private Long deliveryRequirementId;

    // Mã và tên kiện
    @Size(max = 100, message = "PACKAGE_CODE_TOO_LONG")
    private String packageCode;

    @Size(max = 150)
    private String packageName;

    // Số lượng kiện vật lý cần tạo
    @Builder.Default
    @NotNull
    @Min(value = 1, message = "Số lượng phải lớn hơn hoặc bằng 1")
    @Max(value = 1000, message = "Tối đa 1000 kiện mỗi lần")
    @JsonDeserialize(using = PackageIntegerDeserializer.class)
    private Integer quantity = 1;

    @Positive(message = "Chiều dài phải lớn hơn 0 cm")
    @DecimalMax(value = PackageLimits.MAX_DIMENSION_CM, message = "Chiều dài không quá 1500 cm")
    @Digits(integer = 8, fraction = 2)
    private BigDecimal actualLength;

    @Positive(message = "Chiều rộng phải lớn hơn 0 cm")
    @DecimalMax(value = PackageLimits.MAX_DIMENSION_CM, message = "Chiều rộng không quá 1500 cm")
    @Digits(integer = 8, fraction = 2)
    private BigDecimal actualWidth;

    @Positive(message = "Chiều cao phải lớn hơn 0 cm")
    @DecimalMax(value = PackageLimits.MAX_DIMENSION_CM, message = "Chiều cao không quá 1500 cm")
    @Digits(integer = 8, fraction = 2)
    private BigDecimal actualHeight;

    @NotNull(message = "Khối lượng kiện không được để trống")
    @Positive(message = "Khối lượng kiện phải lớn hơn 0")
    @DecimalMax(value = PackageLimits.MAX_WEIGHT_KG, message = "Khối lượng kiện không quá 20000 kg")
    @Digits(integer = 8, fraction = 2)
    private BigDecimal actualWeightKg;

    @NotNull(message = "Loại hàng không được để trống")
    private HandlingClass handlingClass;

    /**
     * Bao bì ngoài, tuỳ chọn: tên của {@code PackagingKind}. Là chuỗi để giá trị lạ thành 400 có mã
     * {@code PACKAGE_PACKAGING_KIND_INVALID} thay vì lỗi đọc JSON.
     */
    private String packagingKind;

    @NotBlank(message = "Điểm đến không được để trống")
    @Size(max = 255)
    private String destination;

    private Boolean isPinned;

    // Ghi chú
    private String note;

    // Thông số xếp hàng riêng của từng kiện
    @Size(max = 100)
    @Pattern(regexp = ORIENTATION_PATTERN, message = "IMPORT_INVALID_ORIENTATION")
    private String orientation;

    private Boolean uprightOnly;

    @Min(value = PackageLimits.MIN_FRAGILITY_LEVEL, message = "IMPORT_INVALID_FRAGILITY_LEVEL")
    @Max(value = PackageLimits.MAX_FRAGILITY_LEVEL, message = "IMPORT_INVALID_FRAGILITY_LEVEL")
    @JsonDeserialize(using = PackageIntegerDeserializer.class)
    private Integer fragilityLevel;
    private Boolean stackable;

    @DecimalMin(value = "0.0", message = "Tải trên tối đa không được âm")
    @DecimalMax(value = PackageLimits.MAX_TOP_LOAD, message = "Tải trên tối đa không quá 50000 kg")
    @Digits(integer = 8, fraction = 2)
    private BigDecimal maxTopLoadKg;

    // σ riêng của kiện, kg/m² (spec H7); ghi đè σ của loại kiện. Tuỳ chọn.
    @DecimalMin(value = "0.0", message = "Sức chịu nén mặt trên không được âm")
    @DecimalMax(value = PackageLimits.MAX_TOP_LOAD_CAPACITY_KG_M2,
        message = "Sức chịu nén mặt trên không quá 50000 kg/m²")
    @Digits(integer = 10, fraction = 2)
    private BigDecimal topLoadCapacityKgM2;

    @Min(value = PackageLimits.MIN_LAYERS, message = "Số tầng tối đa phải là số nguyên từ 1 đến 20")
    @Max(value = PackageLimits.MAX_LAYERS, message = "Số tầng tối đa phải là số nguyên từ 1 đến 20")
    @JsonDeserialize(using = PackageIntegerDeserializer.class)
    private Integer maxLayers;

    @DecimalMin(value = "0.0", message = "Tỷ lệ đỡ đáy không được âm")
    @DecimalMax(value = "1.0", message = "Tỷ lệ đỡ đáy không vượt quá 1")
    @Digits(integer = 1, fraction = 4)
    private BigDecimal minSupportRatio;

    @Min(value = PackageLimits.MIN_PRIORITY, message = "IMPORT_INVALID_PRIORITY")
    @Max(value = PackageLimits.MAX_PRIORITY, message = "IMPORT_INVALID_PRIORITY")
    @JsonDeserialize(using = PackageIntegerDeserializer.class)
    private Integer priority;

    private Boolean mustLoad;

    @Size(max = 100)
    private String packingGroup;
    /**
     * Explicit clearing is opt-in; legacy null values still mean preserve on
     * update.
     */
    @Size(max = 12)
    private List<String> clearFields;

    @AssertTrue(message = "INVALID_INPUT")
    @JsonIgnore
    public boolean isPackingClearValid() {
        if (clearFields == null)
            return true;
        if (clearFields.size() > 12 || new HashSet<>(clearFields).size() != clearFields.size())
            return false;
        return clearFields.stream().allMatch(field -> field != null && switch (field) {
            case "orientation" -> orientation == null;
            case "uprightOnly" -> uprightOnly == null;
            case "fragilityLevel" -> fragilityLevel == null;
            case "stackable" -> stackable == null;
            case "maxTopLoadKg" -> maxTopLoadKg == null;
            case "topLoadCapacityKgM2" -> topLoadCapacityKgM2 == null;
            case "maxLayers" -> maxLayers == null;
            case "minSupportRatio" -> minSupportRatio == null;
            case "priority" -> priority == null;
            case "mustLoad" -> mustLoad == null;
            case "packingGroup" -> packingGroup == null;
            case "packagingKind" -> packagingKind == null;
            default -> false;
        });
    }

    /** Also enforce the contract for direct service callers before any writes. */
    public void validatePackingClearFields() {
        if (!isPackingClearValid())
            throw new IllegalArgumentException("INVALID_INPUT");
    }
}
