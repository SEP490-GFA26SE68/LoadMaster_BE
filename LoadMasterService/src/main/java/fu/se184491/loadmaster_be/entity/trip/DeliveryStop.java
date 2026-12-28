package fu.se184491.loadmaster_be.entity.trip;



import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopType;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import jakarta.persistence.*;
import jakarta.validation.constraints.Positive;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "delivery_stops", uniqueConstraints = @UniqueConstraint(
        name = "uk_delivery_stop_sequence", columnNames = {"trip_id", "stop_sequence"}))
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class DeliveryStop {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "trip_id")
    private Trip trip;
    /**
     * Yêu cầu giao sinh ra điểm dừng này.
     * null nếu đây là điểm giao được thêm thủ công
     * hoặc điểm nhận hàng dọc đường cũ.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "delivery_requirement_id")
    private DeliveryRequirement deliveryRequirement;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "requirement_destination_id")
    private fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination requirementDestination;
    @Positive @Column(name = "stop_sequence")
    private Integer stopSequence;

    @Column(name = "stop_name", length = 150)
    private String stopName;

    @Column(name = "address", length = 255)
    private String address;

    @Column(name = "latitude", precision = 10, scale = 7)
    private BigDecimal latitude;

    @Column(name = "longitude", precision = 10, scale = 7)
    private BigDecimal longitude;

    @Builder.Default
    @ColumnDefault("'PENDING'")
    @Enumerated(EnumType.STRING) @Column(name = "status", length = 20, nullable = false)
    private DeliveryStopStatus status = DeliveryStopStatus.PENDING;

    @Column(name = "planned_arrival")
    private LocalDateTime plannedArrival;

    @Column(name = "actual_arrival")
    private LocalDateTime actualArrival;

    /** Giờ tài xế hoàn tất điểm; điểm chưa hoàn tất, hoặc hoàn tất trước khi có cột này, thì null. */
    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    /**
     * Loại điểm. Dòng cũ để trống là điểm giao; {@code PICKUP} chỉ còn ở dữ liệu cũ của tính năng nhận hàng dọc đường đã bỏ:
     * điểm đó không có kiện, tài xế vẫn đến và hoàn tất như điểm giao rỗng.
     */
    @Enumerated(EnumType.STRING) @Column(name = "stop_type", length = 20)
    private DeliveryStopType stopType;

    /** Loại điểm; dòng cũ không ghi loại là điểm giao. */
    public DeliveryStopType kind() {
        return stopType == null ? DeliveryStopType.DELIVERY : stopType;
    }

    /** Hạn giao của điểm: hạn riêng của địa chỉ Excel, không có thì hạn của yêu cầu. */
    public LocalDateTime customerDeadline() {
        if (requirementDestination != null && requirementDestination.getDeadline() != null) {
            return requirementDestination.getDeadline();
        }
        return deliveryRequirement == null ? null : deliveryRequirement.getDeadline();
    }

    /** Hạn để giám sát cảnh báo trễ: giờ đến kế hoạch của tuyến; chuyến không có tuyến thì hạn giao của khách. */
    public LocalDateTime monitoredDeadline() {
        return plannedArrival != null ? plannedArrival : customerDeadline();
    }
}
