package fu.se184491.loadmaster_be.service.subscription.Impl;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.billing.BillingCycle;
import fu.se184491.loadmaster_be.constant.billing.CreditTransactionType;
import fu.se184491.loadmaster_be.constant.billing.InvoiceStatus;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionTier;
import fu.se184491.loadmaster_be.dto.request.subscription.CreateContractRequest;
import fu.se184491.loadmaster_be.dto.request.subscription.UpdateContractRequest;
import fu.se184491.loadmaster_be.dto.response.subscription.ContractResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.billing.*;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.billing.*;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.service.subscription.ContractService;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional
public class ContractServiceImpl implements ContractService {

    private final CompanySubscriptionRepository companySubscriptionRepository;
    private final SubscriptionPlanRepository subscriptionPlanRepository;
    private final CompanyRepository companyRepository;
    private final InvoiceRepository invoiceRepository;
    private final CreditAccountRepository creditAccountRepository;
    private final CreditTransactionRepository creditTransactionRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private fu.se184491.loadmaster_be.repository.account.UserRepository userRepository;

    @Override
    @Transactional(readOnly = true)
    public List<ContractResponse> getContracts(
            Long companyId,
            SubscriptionStatus status,
            Long planId
    ) {
        Specification<CompanySubscription> spec = (root, query, cb) -> {
            root.fetch("company", JoinType.LEFT);
            root.fetch("plan", JoinType.LEFT);

            List<Predicate> predicates = new ArrayList<>();

            if (companyId != null) {
                predicates.add(cb.equal(
                        root.get("company").get("id"), companyId
                ));
            }

            if (status != null) {
                predicates.add(cb.equal(
                        root.get("status"), status
                ));
            }

            if (planId != null) {
                predicates.add(cb.equal(
                        root.get("plan").get("id"), planId
                ));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };

        // 1. Load contracts with company and plan
        List<CompanySubscription> contracts =
                companySubscriptionRepository.findAll(spec);

        // 2. Collect distinct company IDs
        Set<Long> companyIds = contracts.stream()
                .map(CompanySubscription::getCompany)
                .filter(Objects::nonNull)
                .map(Company::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        // 3. Batch load users
        Map<Long, List<User>> usersByCompany =
                companyIds.isEmpty() || userRepository == null
                        ? Collections.emptyMap()
                        : userRepository.findByCompanyIdIn(companyIds)
                        .stream()
                        .collect(Collectors.groupingBy(
                                user -> user.getCompany().getId()
                        ));

        // 4. Map response without per-contract queries
        return contracts.stream()
                .map(contract -> mapToResponse(
                        contract,
                        contract.getCompany() != null
                                ? usersByCompany.getOrDefault(
                                contract.getCompany().getId(),
                                Collections.emptyList()
                        )
                                : Collections.emptyList()
                ))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ContractResponse getContractById(Long id) {
        CompanySubscription subscription = companySubscriptionRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.CONTRACT_NOT_FOUND));
        return mapToResponse(subscription);
    }

    @Override
    public ContractResponse createOrActivateContract(CreateContractRequest request) {
        Company company = companyRepository.findById(request.getCompanyId())
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));

        SubscriptionPlan plan = subscriptionPlanRepository.findById(request.getPlanId())
                .orElseThrow(() -> new AppException(ErrorCode.SUBSCRIPTION_PLAN_NOT_FOUND));

        LocalDateTime now = LocalDateTime.now();
        CompanySubscription subscription = companySubscriptionRepository.findByCompanyId(company.getId())
                .orElseGet(() -> CompanySubscription.builder().company(company).build());

        LocalDateTime expiresAt = (plan.getBillingCycle() == BillingCycle.YEARLY)
                ? now.plusYears(1)
                : now.plusMonths(1);

        subscription.setPlan(plan);
        subscription.setStatus(SubscriptionStatus.ACTIVE);
        subscription.setStartedAt(now);
        subscription.setExpiresAt(expiresAt);
        subscription.setAutoRenew(request.getAutoRenew() != null ? request.getAutoRenew() : true);

        CompanySubscription savedSubscription = companySubscriptionRepository.save(subscription);

        // 1. Sinh hóa đơn tự động với trạng thái PAID
        String invoiceNumber = "INV-" + company.getId() + "-" + System.currentTimeMillis();
        String period = request.getBillingPeriod() != null
                ? request.getBillingPeriod()
                : (plan.getBillingCycle() != null ? plan.getBillingCycle().name() : "CONTRACT");

        BigDecimal amount = plan.getPrice() != null ? plan.getPrice() : BigDecimal.ZERO;

        Invoice invoice = Invoice.builder()
                .company(company)
                .companySubscription(savedSubscription)
                .invoiceNumber(invoiceNumber)
                .billingPeriod(period)
                .subtotalAmount(amount)
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(amount)
                .status(InvoiceStatus.PAID)
                .dueDate(now)
                .createdAt(Instant.now())
                .build();
        invoiceRepository.save(invoice);

        // 2. Công ty có gói thì có tài khoản credit, kể cả gói không giới hạn / không ghi credit tháng.
        creditAccountRepository.insertIfMissing(company.getId());

        // 3. Khi đổi/kích hoạt gói: reset số dư credit về 0 rồi cộng đúng số credit định mức của gói mới
        if (plan.getMonthlyCredits() != null && plan.getMonthlyCredits() > 0) {
            CreditAccount creditAccount = creditAccountRepository.findByCompanyId(company.getId())
                    .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));

            int newPlanCredits = plan.getMonthlyCredits();
            creditAccount.setBalance(newPlanCredits);
            creditAccountRepository.save(creditAccount);

            CreditTransaction transaction = CreditTransaction.builder()
                    .creditAccount(creditAccount)
                    .amount(newPlanCredits)
                    .type(CreditTransactionType.MONTHLY_GRANT)
                    // Mỗi lần kích hoạt một mã riêng (khoá duy nhất reference + type)
                    .reference("CONTRACT-" + savedSubscription.getId() + "-" + invoiceNumber)
                    .refunded(false)
                    .createdAt(now)
                    .build();
            creditTransactionRepository.save(transaction);
        }

        return mapToResponse(savedSubscription);
    }

    @Override
    public ContractResponse updateContract(Long id, UpdateContractRequest request) {
        CompanySubscription subscription = companySubscriptionRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.CONTRACT_NOT_FOUND));

        if (request.getStatus() != null) {
            subscription.setStatus(request.getStatus());
        }
        if (request.getExpiresAt() != null) {
            subscription.setExpiresAt(request.getExpiresAt());
        }
        if (request.getAutoRenew() != null) {
            subscription.setAutoRenew(request.getAutoRenew());
        }

        CompanySubscription updated = companySubscriptionRepository.save(subscription);
        if (updated.getStatus() == SubscriptionStatus.ACTIVE && updated.getCompany() != null) {
            creditAccountRepository.insertIfMissing(updated.getCompany().getId());
        }
        return mapToResponse(updated);
    }

    private ContractResponse mapToResponse(
            CompanySubscription entity,
            List<User> users
    ) {
        Optional<User> adminOpt = users.stream()
                .filter(u -> u.getUserRoleType() == UserRole.ADMIN)
                .findFirst()
                .or(() -> users.stream().findFirst());

        String adminName = adminOpt.map(User::getFullName).orElse(null);
        String adminEmail = adminOpt.map(User::getEmail).orElse(null);
        String adminPhone = adminOpt.map(User::getPhoneNumber).orElse(null);

        Integer creditsGranted = entity.getPlan() != null
                ? entity.getPlan().getMonthlyCredits()
                : null;

        return ContractResponse.builder()
                .id(entity.getId())
                .companyId(entity.getCompany() != null
                        ? entity.getCompany().getId() : null)
                .companyCode(entity.getCompany() != null
                        ? entity.getCompany().getCompanyCode() : null)
                .companyName(entity.getCompany() != null
                        ? entity.getCompany().getCompanyName() : null)
                .planId(entity.getPlan() != null
                        ? entity.getPlan().getId() : null)
                .planCode(entity.getPlan() != null
                        ? entity.getPlan().getPlanCode() : null)
                .planName(entity.getPlan() != null
                        ? entity.getPlan().getName() : null)
                .planTier(entity.getPlan() != null
                        ? entity.getPlan().getTier() : null)
                .price(entity.getPlan() != null
                        ? entity.getPlan().getPrice() : null)
                .billingCycle(entity.getPlan() != null
                        ? entity.getPlan().getBillingCycle() : null)
                .status(entity.getStatus())
                .startedAt(entity.getStartedAt())
                .expiresAt(entity.getExpiresAt())
                .autoRenew(entity.getAutoRenew())
                .adminName(adminName)
                .adminEmail(adminEmail)
                .adminPhone(adminPhone)
                .creditsGranted(creditsGranted)
                .build();
    }
    private ContractResponse mapToResponse(CompanySubscription entity) {
        List<User> users =
                userRepository != null
                        && entity.getCompany() != null
                        && entity.getCompany().getId() != null
                        ? userRepository.findByCompanyId(
                        entity.getCompany().getId()
                )
                        : Collections.emptyList();

        return mapToResponse(entity, users);
    }
}
