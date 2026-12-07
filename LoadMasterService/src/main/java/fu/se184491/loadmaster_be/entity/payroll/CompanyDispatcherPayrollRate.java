package fu.se184491.loadmaster_be.entity.payroll;

import fu.se184491.loadmaster_be.entity.company.Company;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "company_dispatcher_payroll_rates", uniqueConstraints = {
        @UniqueConstraint(name = "uk_company_dispatcher_payroll_rate_effective", columnNames = {"company_id", "effective_from"})
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CompanyDispatcherPayrollRate {

    private static final ZoneId VIETNAM_TIME_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "base_salary_vnd", nullable = false, precision = 15, scale = 2)
    private BigDecimal baseSalaryVnd;

    @Column(name = "overtime_vnd_per_hour", nullable = false, precision = 15, scale = 2)
    private BigDecimal overtimeVndPerHour;

    @Column(name = "overtime_hours_per_day", nullable = false, precision = 5, scale = 2)
    private BigDecimal overtimeHoursPerDay;

    @Builder.Default
    @ColumnDefault("0")
    @Column(name = "overtime_days_per_month", nullable = false)
    private Integer overtimeDaysPerMonth = 0;

    @Builder.Default
    @ColumnDefault("0")
    @Column(name = "kpi_amount_vnd", nullable = false, precision = 15, scale = 2)
    private BigDecimal kpiAmountVnd = BigDecimal.ZERO;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now(VIETNAM_TIME_ZONE).truncatedTo(ChronoUnit.SECONDS);
        }
    }
}
