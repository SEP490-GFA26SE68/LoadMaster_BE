package fu.se184491.loadmaster_be.dto.response.cargo;

import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.constant.cargo.PackageFlag;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackagingKind;
import lombok.*;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PackageResponse {

    // Thông tin định danh và liên kết
    private Long id;
    private Long orderId;
    private Long packageTypeId;
    private String packageTypeName;
    private String packageTypeCode;

    private String packageCode;
    /** Mã kiện phía khách; được trùng. */
    private String customerPackageCode;
    /** Mã kiện gốc lúc tạo; nhóm đồng loại chia sẻ mã này. */
    private String sourcePackageCode;
    /** Số kiện cùng mã gốc trong công ty; 1 là kiện lẻ. */
    private Integer sourceGroupSize;
    private String packageName;
    private String trackingBarcode;
    private String qrToken;

    // Kích thước và khối lượng (tối đa 2 chữ số sau dấu phẩy)
    private BigDecimal actualLength;
    private BigDecimal actualWidth;
    private BigDecimal actualHeight;
    private BigDecimal actualWeightKg;

    // Thông tin giao hàng
    private HandlingClass handlingClass;
    /** Bao bì ngoài đã khai; null là chưa khai. */
    private PackagingKind packagingKind;
    private String destination;
    private String note;
    private PackageStatus status;
    /** Cờ kho đặt khi bỏ kiện khỏi chuyến (NOT_FOUND, DAMAGED); null là không cờ. */
    private PackageFlag flag;
    private Boolean isPinned;

    // Thông số xếp hàng
    private String orientation;
    private Boolean uprightOnly;
    private Integer fragilityLevel;
    private Boolean stackable;
    private BigDecimal maxTopLoadKg;
    private BigDecimal topLoadCapacityKgM2;
    private Integer maxLayers;
    private BigDecimal minSupportRatio;
    private Integer priority;
    private Boolean mustLoad;
    private String packingGroup;

    // Thông tin yêu cầu giao chứa kiện này
    private Long deliveryRequirementId;

    // Khách hàng sở hữu hàng
    private String customerName;

    // Tiến độ tiếp nhận hàng của yêu cầu
    private Integer receivedPackageCount;
    private Integer expectedPackageCount;
}
