package fu.se184491.loadmaster_be.entity.payroll;

import fu.se184491.loadmaster_be.constant.company.Region;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Getter
@NoArgsConstructor
@Table(name = "minimum_wage_rates", uniqueConstraints =
        @UniqueConstraint(columnNames = {"region", "effective_from"}))
public class MinimumWage {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 4)
    private Region region;
    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;
    private int monthly;
    private int hourly;
    @Column(nullable = false, length = 100)
    private String decree;
    @Column(name = "synced_at")
    private Instant syncedAt;

    public MinimumWage(Region region, LocalDate effectiveFrom, int monthly, int hourly, String decree) {
        this.region = region;
        this.effectiveFrom = effectiveFrom;
        this.monthly = monthly;
        this.hourly = hourly;
        this.decree = decree;
    }
}
