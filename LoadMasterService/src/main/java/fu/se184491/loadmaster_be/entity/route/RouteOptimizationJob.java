package fu.se184491.loadmaster_be.entity.route;

import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Entity
@Table(name = "route_optimization_jobs", indexes = {
        @Index(name = "idx_route_optimization_jobs_trip_id", columnList = "trip_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RouteOptimizationJob {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_uuid", length = 36, nullable = false, unique = true)
    private String jobUuid;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "trip_id", nullable = false)
    private Trip trip;

    @Column(name = "company_id", nullable = false)
    private Long companyId;

    @Column(name = "requested_by_user_id")
    private Long requestedByUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 16, nullable = false)
    private RouteOptimizationJobStatus status;

    @Column(name = "stop_fingerprint", length = 64, nullable = false)
    private String stopFingerprint;

    @Builder.Default
    @Column(name = "attempt_count", nullable = false)
    private Integer attemptCount = 0;

    @Column(name = "next_attempt_at")
    private LocalDateTime nextAttemptAt;

    @Column(name = "failure_code", length = 64)
    private String failureCode;

    @Column(name = "run_id", length = 36)
    private String runId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;

    @PrePersist
    void fillTimestamps() {
        LocalDateTime now = LocalDateTime.now(VN);
        if (createdAt == null) {
            createdAt = now;
        }
        if (updatedAt == null) {
            updatedAt = now;
        }
        if (attemptCount == null) {
            attemptCount = 0;
        }
    }

    @PreUpdate
    void touchUpdatedAt() {
        updatedAt = LocalDateTime.now(VN);
    }
}
