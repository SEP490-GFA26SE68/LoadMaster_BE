package fu.se184491.loadmaster_be.dto.request;

import java.math.BigDecimal;

/**
 * Dữ liệu của một dòng trong file Excel nhập kiện.
 *
 * quantity là số kiện vật lý cần tạo.
 * Mỗi kiện được tạo sẽ có mã và QR riêng.
 *
 * Các thuộc tính xếp hàng sẽ được lưu vào
 * CargoPackagePackingProfile.
 */
public record PackageImportRow(

        // Vị trí dòng trong Excel
        int rowIndex,

        // 1. Mã kiện gốc
        String packageCode,

        // 2. Tên kiện
        String packageName,

        // 3-5. Kích thước, đơn vị cm
        BigDecimal lengthCm,
        BigDecimal widthCm,
        BigDecimal heightCm,

        // 6. Khối lượng mỗi kiện, đơn vị kg
        BigDecimal weightKg,

        // 7. Số lượng kiện vật lý
        Integer quantity,

        // 8. Điểm đến: tên hoặc địa chỉ
        String destination,

        // 9. Hướng đặt được phép
        String orientation,

        // 10. Phải giữ thẳng đứng
        Boolean uprightOnly,

        // 11. Mức độ dễ vỡ
        Integer fragilityLevel,

        // 12. Cho phép xếp chồng
        Boolean stackable,

        // 13. Tải trọng đặt phía trên tối đa, kg
        BigDecimal maxTopLoadKg,

        // 14. Số tầng xếp tối đa
        Integer maxLayers,

        // 15. Tỷ lệ hỗ trợ đáy tối thiểu (0-1)
        BigDecimal minSupportRatio,

        // 16. Độ ưu tiên
        Integer priority,

        // 17. Bắt buộc xếp
        Boolean mustLoad,

        // 18. Nhóm kiện
        String packingGroup,

        // 19. Ghi chú
        String note,

        // 20. Loại hàng: STANDARD, FRAGILE,...
        String handlingClass,

        // 21. Mã PackageType, không phải ID
        String packageTypeCode,

        // Optional per-package compression capacity, kg/m²; no type fallback at import.
        BigDecimal topLoadCapacityKgM2

) {

    /** Compatibility constructor for callers using the original 21-column import row. */
    public PackageImportRow(
            int rowIndex,
            String packageCode,
            String packageName,
            BigDecimal lengthCm,
            BigDecimal widthCm,
            BigDecimal heightCm,
            BigDecimal weightKg,
            Integer quantity,
            String destination,
            String orientation,
            Boolean uprightOnly,
            Integer fragilityLevel,
            Boolean stackable,
            BigDecimal maxTopLoadKg,
            Integer maxLayers,
            BigDecimal minSupportRatio,
            Integer priority,
            Boolean mustLoad,
            String packingGroup,
            String note,
            String handlingClass,
            String packageTypeCode
    ) {
        this(rowIndex, packageCode, packageName, lengthCm, widthCm, heightCm, weightKg, quantity,
                destination, orientation, uprightOnly, fragilityLevel, stackable, maxTopLoadKg,
                maxLayers, minSupportRatio, priority, mustLoad, packingGroup, note, handlingClass,
                packageTypeCode, null);
    }

    /**
     * Giá trị đánh dấu trường số bị sai định dạng (ví dụ nhập chữ cái vào ô số)
     * để Validator trả về RowError đúng dòng và đúng cột thay vì văng lỗi FILE_INVALID toàn cục.
     */
    public static final BigDecimal INVALID_NUMBER_SENTINEL = new BigDecimal("-999999999.999999");

    /**
     * Constructor cũ để code parser hiện tại
     * vẫn biên dịch trong lúc chuyển đổi.
     *
     * Chỉ dùng để tương thích tạm thời.
     */
    public PackageImportRow(
            int rowIndex,
            String packageCode,
            BigDecimal lengthCm,
            BigDecimal widthCm,
            BigDecimal heightCm,
            BigDecimal weightKg,
            String handlingClass,
            String destination
    ) {
        this(
                rowIndex,
                packageCode,
                null,
                lengthCm,
                widthCm,
                heightCm,
                weightKg,
                1,
                destination,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                handlingClass,
                null
        );
    }
}
