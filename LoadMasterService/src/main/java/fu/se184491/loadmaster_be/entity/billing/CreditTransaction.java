package fu.se184491.loadmaster_be.entity.billing;

import fu.se184491.loadmaster_be.constant.billing.CreditTransactionType;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "credit_transactions", indexes = {
        @Index(name = "idx_credit_account_id", columnList = "credit_account_id"),
        @Index(name = "idx_credit_reference", columnList = "reference")
}, uniqueConstraints = {
        // Một tham chiếu chỉ ghi một lần cho mỗi loại giao dịch (trừ, hoàn, nạp, cấp theo kỳ); null không bị ràng buộc.
        @UniqueConstraint(name = "uk_credit_tx_reference_type", columnNames = {"reference", "type"})
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreditTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "credit_account_id", nullable = false)
    private CreditAccount creditAccount;

    @Column(name = "amount", nullable = false)
    private Integer amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", length = 20, nullable = false)
    private CreditTransactionType type;

    @Column(name = "reference", length = 100)
    private String reference;

    @Builder.Default
    @Column(name = "refunded", nullable = false)
    private Boolean refunded = false;

    @Builder.Default
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        } else {
            createdAt = createdAt.truncatedTo(ChronoUnit.SECONDS);
        }
    }
}
