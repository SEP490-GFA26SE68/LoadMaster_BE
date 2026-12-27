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
    /** Mục tiêu của phương án (MAX_VOLUME | AXLE_BALANCE | MIN_REHANDLING); phương án cũ: mục tiêu của job. */
    private String objective;
    /** Nhãn phương án ứng viên của lần chạy ("A" | "B" | "C"); phương án cũ và bản chạy lại: null. */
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
    private Integer rehandlingCount;
    /** Bản duyệt dựng từ phương án đã chỉnh tay (dời / xoay kiện). */
    private Boolean manuallyEdited;
    /** Phương án lỗi thời: hàng, xe hoặc điểm giao của chuyến đã đổi sau khi tối ưu; không duyệt được. */
    private Boolean stale;
    /**
     * Hồ sơ đã chọn phương án ứng viên này ("A" | "B" | "C"). Null khi cờ PLAN_SCORE_J tắt lúc chạy, phương án cũ, bản
     * dựng từ chỉnh tay hay bản chạy lại.
     */
    private String candidateProfile;
    /** Nhãn phương án trước đã chọn trùng cách xếp ("A" | "B"); null khi không trùng hoặc không có điểm J. */
    private String duplicateOf;
    /** Điểm J + phân rã theo hồ sơ; null như {@code candidateProfile}. */
    private PlanScoreResponse planScore;
    private List<PlacementDetailResponse> placements;
    private List<UnplacedPackageResponse> unplaced;
    /**
     * Vùng theo điểm giao, theo thứ tự điểm giao. Chỉ có khi vùng dựng lại từ chuyến cho ra đúng {@code rehandlingCount} đã
     * lưu; không thì null (phương án lỗi thời, chưa có số, hay đếm theo luật cũ).
     */
    private List<StopZoneResponse> stopZones;
}
