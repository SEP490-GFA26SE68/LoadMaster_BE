package fu.se184491.loadmaster_be.dto.response.optimization;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Một phương án xếp hàng kèm kiện đã xếp và kiện không xếp được.
 * Trọng tâm (cogX/Y/Z): cm. Tải trục: kg. Tỷ lệ sử dụng: 0..1.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LoadPlanDetailResponse {
    private Long id;
    private Long tripId;
    /** Xe mà phương án được tính cho (xe của chuyến lúc chạy tối ưu); trống ở phương án cũ không suy ra được xe. */
    private Long vehicleId;
    private Long jobId;
    private String jobUuid;
    private String jobStatus;
    /**
     * Loại phương án: GON_NHAT (gọn nhất) | GOM_DIEM_GIAO (gom theo điểm giao) | VUNG_NHAT (vững nhất). Phương án cũ: null.
     */
    private String planType;
    /** Mục tiêu đã lưu của phương án; phương án cũ: mục tiêu của job. Loại phương án đọc ở {@code planType}. */
    private String objective;
    /** Thứ tự phương án trong lần chạy ("A" | "B" | "C", một lần chạy ra 1–3 phương án); phương án cũ và bản chạy lại: null. */
    private String candidateLabel;
    /** Thuật toán đã tạo ra phương án (EP_DBLF | GA | SA | EP_LUMO_R1_1 | LUMO_R1…); phương án cũ: thuật toán của job. */
    private String algorithmName;
    /** Thuật toán của lần chạy (job) — hạng của gói: EP_DBLF | EP_DBLF_GA | EP_DBLF_GA_AI. */
    private String runAlgorithm;
    private Long computationMs;
    private String planName;
    private Integer version;
    private Long parentPlanId;
    /**
     * Thời điểm phương án được tạo. Phương án của lần chạy: lúc lần chạy đó được tạo ({@code optimization_jobs.created_at}).
     * Bản sao do duyệt (dời / xoay / đổi ghim — dùng chung job với bản gốc): lúc duyệt ra bản đó, đọc ở nhật ký
     * {@code PLAN_APPROVED} đầu tiên của chính nó. Null khi không có nguồn thật (bản sao không còn nhật ký, job cũ không ghi
     * giờ) — không bao giờ lấy giờ của job thay cho giờ của bản sao.
     */
    private Instant createdAt;
    private Integer packedItemsCount;
    /** Đã xếp đủ kiện của chuyến; false thì không duyệt được. Phương án cũ: null (xem {@code unplaced}). */
    private Boolean complete;
    /** true: cách tốt nhất theo tiêu chí của phương án này đã thuộc phương án khác của lần chạy, đây là cách kế tiếp. */
    private Boolean alternative;
    private BigDecimal volumeUtilization;
    private BigDecimal weightUtilization;
    private Boolean approved;
    private Long approvedById;
    private String approvedByName;
    private BigDecimal cogX;
    private BigDecimal cogY;
    private BigDecimal cogZ;
    private BigDecimal frontAxleLoad;
    private BigDecimal rearAxleLoad;
    /** Bản duyệt dựng từ phương án đã chỉnh tay (dời / xoay kiện). */
    private Boolean manuallyEdited;
    /** Phương án lỗi thời: hàng, xe hoặc điểm giao của chuyến đã đổi sau khi tối ưu; không duyệt được. */
    private Boolean stale;
    /** Bảng chỉ số của phương án; null ở phương án cũ, bản dựng từ chỉnh tay và bản chạy lại. */
    private PlanMetricsResponse planMetrics;
    /** Vì sao còn kiện chưa xếp; null khi đủ kiện hoặc dịch vụ tối ưu không phân loại. */
    private PlanUnfitResponse unfit;
    private List<PlacementDetailResponse> placements;
    private List<UnplacedPackageResponse> unplaced;
}
