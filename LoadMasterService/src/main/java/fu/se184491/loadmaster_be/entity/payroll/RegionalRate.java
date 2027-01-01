package fu.se184491.loadmaster_be.entity.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Getter
@Setter
@Table(name = "regional_payroll_rates", uniqueConstraints =
        @UniqueConstraint(columnNames = {"company_id", "region", "effective_from"}))
public class RegionalRate {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "company_id", nullable = false)
    private Long companyId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 4)
    private Region region;
    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;
    @Column(nullable = false, precision = 18, scale = 0)
    private BigDecimal monthly;
    @Column(name = "effective_until")
    private LocalDate effectiveUntil;
    @Column(precision = 18, scale = 0)
    private BigDecimal hourly;
}
