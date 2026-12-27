package fu.se184491.loadmaster_be.dto.response.optimization;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LoadPlanResponse {

    private Long id;
    private Long jobId;
    private String jobUuid;
    private String planName;
    private Integer version;
    private Long parentPlanId;
    /**
     * Thời điểm phương án được tạo: lúc lần chạy của chính nó được tạo (bản chạy lại có job riêng). Null khi job không ghi giờ.
     * Danh sách phương án của chuyến trả {@link LoadPlanDetailResponse#getCreatedAt()}.
     */
    private Instant createdAt;
    private Integer packedItemsCount;
    private BigDecimal volumeUtilization;
    private BigDecimal weightUtilization;
    private Boolean approved;
    private BigDecimal cogX;
    private BigDecimal cogY;
    private BigDecimal cogZ;
    private BigDecimal frontAxleLoad;
    private BigDecimal rearAxleLoad;
    private Integer rehandlingCount;
    /** Thuật toán đã tạo ra phương án; dịch vụ tối ưu không báo thì là thuật toán của job. */
    private String algorithmName;
    /** Thuật toán của lần chạy (job) — hạng của gói. */
    private String runAlgorithm;
    private List<PackagePlacementResponse> placements;
}
