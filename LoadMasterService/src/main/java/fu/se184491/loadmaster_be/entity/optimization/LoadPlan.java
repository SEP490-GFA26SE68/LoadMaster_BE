package fu.se184491.loadmaster_be.entity.optimization;

import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;


import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

@Entity
@Table(name = "load_plans", indexes = {
        @Index(name = "idx_load_plans_job_id", columnList = "job_id")
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class LoadPlan {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "job_id")
    private OptimizationJob job;

    @Column(name = "plan_name", length = 100)
    private String planName;

    @Column(name = "packed_items_count")
    private Integer packedItemsCount;

    @Column(name = "volume_utilization", precision = 7, scale = 4)
    private BigDecimal volumeUtilization;

    @Column(name = "weight_utilization", precision = 7, scale = 4)
    private BigDecimal weightUtilization;

    @Builder.Default @Column(name = "is_approved")
    private Boolean approved = false;

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "approved_by")
    private User approvedBy;

    @Builder.Default
    @Column(name = "version")
    private Integer version = 1;

    @Column(name = "parent_plan_id")
    private Long parentPlanId;

    @Column(name = "cog_x", precision = 10, scale = 3)
    private BigDecimal cogX;

    @Column(name = "cog_y", precision = 10, scale = 3)
    private BigDecimal cogY;

    @Column(name = "cog_z", precision = 10, scale = 3)
    private BigDecimal cogZ;

    @Column(name = "front_axle_load", precision = 10, scale = 2)
    private BigDecimal frontAxleLoad;

    @Column(name = "rear_axle_load", precision = 10, scale = 2)
    private BigDecimal rearAxleLoad;

    /** Số đếm của cách tối ưu cũ, không còn ghi và không còn đọc; giữ ánh xạ vì chưa có migration bỏ cột. */
    @Column(name = "rehandling_count", insertable = false, updatable = false)
    private Integer rehandlingCount;

    /**
     * Mục tiêu và nhãn (A | B | C) của phương án ứng viên. Dịch vụ tối ưu ghi; phương án cũ và phương án của lần chạy lại
     * để trống. Tên phương án hiện hành nằm trong {@link #planScore}. Java khai để ddl-auto tạo cột.
     */
    @Column(name = "objective", length = 30)
    private String objective;

    @Column(name = "candidate_label", length = 1)
    private String candidateLabel;

    /**
     * Thuật toán đã tạo ra phương án này (EP_DBLF | GA | SA | SA_V2 | EP_LUMO_R1_1 | LUMO_R1 | LUMO_R1_1 |
     * LUMO_ULTIMATE | LUMO_ULTIMATE_V2 | LUMO_R2).
     * Dịch vụ tối ưu ghi; phương án cũ để trống và đọc theo thuật toán của job (mã của job là hạng của gói).
     */
    @Column(name = "algorithm_name", length = 60)
    private String algorithmName;

    /**
     * Bản duyệt dựng từ một phương án đã chỉnh tay (dời / xoay kiện). Dịch vụ tối ưu không ghi cột này: phương án của nó để trống (null).
     */
    @Column(name = "manually_edited")
    private Boolean manuallyEdited;

    /**
     * Phương án lỗi thời: hàng, xe hoặc điểm giao của chuyến đã đổi sau khi tối ưu. Không duyệt được; null là còn hiệu lực.
     */
    @Column(name = "is_stale")
    private Boolean stale;

    /**
     * Tên phương án, chỉ số và lý do thiếu kiện (JSON khoá snake_case, {@code "schema": "r3"}). Cột giữ tên của V57; phương án
     * trước Review 3 chứa JSON khác và được đọc như không có. Entity không ghi: {@code LoadPlanWriteRepository} ghi cho bản duyệt.
     */
    @Column(name = "plan_score", columnDefinition = "jsonb", insertable = false, updatable = false)
    private String planScore;

    /** Hai cột cũ của V57, không còn ghi và không còn đọc; giữ ánh xạ vì chưa có migration bỏ cột. */
    @Column(name = "candidate_profile", length = 20, insertable = false, updatable = false)
    private String candidateProfile;

    @Column(name = "duplicate_of", length = 1, insertable = false, updatable = false)
    private String duplicateOf;
}
