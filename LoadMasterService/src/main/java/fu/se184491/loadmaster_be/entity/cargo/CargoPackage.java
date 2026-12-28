package fu.se184491.loadmaster_be.entity.cargo;

import fu.se184491.loadmaster_be.converter.QrTokenAttributeConverter;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.order.TransportOrder;
import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.constant.cargo.PackageFlag;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackagingKind;
import jakarta.persistence.*;
import jakarta.validation.constraints.Positive;
import lombok.*;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "packages", indexes = {
        @Index(name = "idx_packages_company_id", columnList = "company_id")
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class CargoPackage {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "order_id")
    private TransportOrder order;

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "package_type_id")
    private PackageType packageType;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    @Column(name = "package_code", length = 100, unique = true)
    private String packageCode;

    /** Mã kiện gốc lúc tạo/nhập; các kiện sinh từ cùng quantity chia sẻ mã này. */
    @Column(name = "source_package_code", length = 100)
    private String sourcePackageCode;

    /** Mã kiện phía khách; được trùng. Mã quét/soạn là {@link #packageCode}. */
    @Column(name = "customer_package_code", length = 100)
    private String customerPackageCode;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "requirement_destination_id")
    private fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination requirementDestination;

    @Column(name = "package_name", length = 150)
    private String packageName;

    @Column(name = "tracking_barcode", length = 100, unique = true)
    private String trackingBarcode;

    @Convert(converter = QrTokenAttributeConverter.class)
    @Column(name = "qr_token", length = 128, unique = true, nullable = false, updatable = false)
    private String qrToken;

    @Enumerated(EnumType.STRING)
    @Column(name = "handling_class", length = 20, nullable = false)
    @Builder.Default
    private HandlingClass handlingClass = HandlingClass.STANDARD;

    /** Bao bì ngoài, khai tuỳ chọn để khung 3D vẽ mặt kiện (V79); null là chưa khai. */
    @Enumerated(EnumType.STRING)
    @Column(name = "packaging_kind", length = 20)
    private PackagingKind packagingKind;

    @Positive
    @Column(name = "actual_length", precision = 10, scale = 2)
    private BigDecimal actualLength;

    /** Package width in centimetres (imported or measured, up to 2 decimal places). */
    @Positive
    @Column(name = "actual_width", precision = 10, scale = 2)
    private BigDecimal actualWidth;

    /** Package height in centimetres (imported or measured, up to 2 decimal places). */
    @Positive
    @Column(name = "actual_height", precision = 10, scale = 2)
    private BigDecimal actualHeight;

    @Positive
    @Column(name = "actual_weight_kg", precision = 10, scale = 2)
    private BigDecimal actualWeightKg;


    /** Free-text destination (address or code) as written in the import file. */
    @Column(name = "destination", length = 255)
    private String destination;

    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    @Builder.Default
    @Column(name = "is_pinned", nullable = false)
    private Boolean isPinned = false;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 30, nullable = false)
    private PackageStatus status = PackageStatus.PENDING;

    /** Cờ của kiện kho bỏ khỏi chuyến (thiếu lúc soạn, hỏng lúc xếp); null là không cờ. Điều phối viên gỡ cờ. */
    @Enumerated(EnumType.STRING)
    @Column(name = "flag", length = 20)
    private PackageFlag flag;

    /**
     * Yêu cầu giao đã giữ kiện trước khi kho bỏ kiện khỏi chuyến: yêu cầu đó đọc là giao thiếu. Không phải khoá ngoại — yêu cầu xoá được
     * độc lập với kiện.
     */
    @Column(name = "dropped_requirement_id")
    private Long droppedRequirementId;

    @PrePersist
    public void prePersist() {
        if (this.qrToken == null || this.qrToken.trim().isEmpty()) {
            this.qrToken = UUID.randomUUID().toString();
        }
        if (this.handlingClass == null) {
            this.handlingClass = HandlingClass.STANDARD;
        }
        if (this.isPinned == null) {
            this.isPinned = false;
        }
        if (this.status == null) {
            this.status = PackageStatus.PENDING;
        }
        if ((this.sourcePackageCode == null || this.sourcePackageCode.isBlank())
                && this.packageCode != null
                && !this.packageCode.isBlank()) {
            this.sourcePackageCode = this.packageCode;
        }
    }
}
