package fu.se184491.loadmaster_be.service.company.Impl;

import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.dto.request.company.CompanyRequest;
import fu.se184491.loadmaster_be.dto.request.company.UpdateCompanyProfileRequest;
import fu.se184491.loadmaster_be.dto.response.company.CompanyOptionResponse;
import fu.se184491.loadmaster_be.dto.response.company.CompanyResponse;
import fu.se184491.loadmaster_be.entity.billing.CompanySubscription;
import fu.se184491.loadmaster_be.entity.billing.CreditAccount;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.service.company.CompanyService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.billing.CompanySubscriptionRepository;
import fu.se184491.loadmaster_be.repository.billing.CreditAccountRepository;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CompanyServiceImpl implements CompanyService {

    private final CompanyRepository companyRepository;
    private final CompanySubscriptionRepository companySubscriptionRepository;
    private final UserRepository userRepository;
    private final CreditAccountRepository creditAccountRepository;

    @Override
    @Transactional
    public CompanyResponse createCompany(CompanyRequest request) {
        if (companyRepository.existsByCompanyCode(request.getCompanyCode())) {
            throw new AppException(ErrorCode.COMPANY_ALREADY_EXISTS);
        }
        if (companyRepository.existsByTaxCode(request.getTaxCode())) {
            throw new AppException(ErrorCode.TAX_CODE_ALREADY_EXISTS);
        }

        Company company = Company.builder()
                .companyCode(request.getCompanyCode())
                .companyName(request.getCompanyName())
                .taxCode(request.getTaxCode())
                .billingEmail(request.getBillingEmail())
                .status(request.getStatus() != null ? request.getStatus() : CompanyStatus.ACTIVE)
                .createdAt(Instant.now())
                .build();

        Company saved = companyRepository.save(company);
        return toResponse(saved);
    }

    @Override
    @Transactional
    public CompanyResponse updateCompany(Long id, CompanyRequest request) {
        Company company = companyRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));

        if (companyRepository.existsByTaxCodeAndIdNot(request.getTaxCode(), id)) {
            throw new AppException(ErrorCode.TAX_CODE_ALREADY_EXISTS);
        }

        company.setCompanyName(request.getCompanyName());
        company.setTaxCode(request.getTaxCode());
        company.setBillingEmail(request.getBillingEmail());
        if (request.getStatus() != null) {
            company.setStatus(request.getStatus());
        }

        Company updated = companyRepository.save(company);
        return toResponse(updated);
    }

    @Override
    @Transactional(readOnly = true)
    public CompanyResponse getCompanyById(Long id) {
        Company company = companyRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));
        return toResponse(company);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<CompanyResponse> getAllCompanies(Pageable pageable) {
        return getAllCompanies(null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<CompanyResponse> getAllCompanies(
            String search,
            Pageable pageable
    ) {
        Page<Company> companyPage;

        // 1. Query companies with existing search logic
        if (search != null && !search.trim().isEmpty()) {
            String term = "%" + search.trim().toLowerCase() + "%";

            companyPage = companyRepository.findAll(
                    (root, query, cb) -> cb.or(
                            cb.like(cb.lower(root.get("companyName")), term),
                            cb.like(cb.lower(root.get("companyCode")), term),
                            cb.like(cb.lower(root.get("taxCode")), term),
                            cb.like(cb.lower(root.get("billingEmail")), term)
                    ),
                    pageable
            );
        } else {
            companyPage = companyRepository.findAll(pageable);
        }

        // 2. Collect company IDs
        Set<Long> companyIds = companyPage.getContent()
                .stream()
                .map(Company::getId)
                .collect(Collectors.toSet());

        // 3. Batch load subscriptions and plans
        Map<Long, CompanySubscription> subscriptionMap =
                companyIds.isEmpty() || companySubscriptionRepository == null
                        ? Collections.emptyMap()
                        : companySubscriptionRepository
                        .findAllByCompanyIdsWithPlan(companyIds)
                        .stream()
                        .collect(Collectors.toMap(
                                sub -> sub.getCompany().getId(),
                                Function.identity()
                        ));

        // 4. Batch load credit accounts
        Map<Long, CreditAccount> creditAccountMap =
                companyIds.isEmpty() || creditAccountRepository == null
                        ? Collections.emptyMap()
                        : creditAccountRepository
                        .findAllByCompanyIds(companyIds)
                        .stream()
                        .collect(Collectors.toMap(
                                credit -> credit.getCompany().getId(),
                                Function.identity()
                        ));

        // 5. Batch load users and group by company
        Map<Long, List<User>> usersByCompany =
                companyIds.isEmpty() || userRepository == null
                        ? Collections.emptyMap()
                        : userRepository.findByCompanyIdIn(companyIds)
                        .stream()
                        .collect(Collectors.groupingBy(
                                user -> user.getCompany().getId()
                        ));

        // 6. Map response
        return companyPage.map(company -> toResponse(
                company,
                subscriptionMap.get(company.getId()),
                creditAccountMap.get(company.getId()),
                userRepository != null
                        ? usersByCompany.getOrDefault(
                        company.getId(),
                        Collections.emptyList()
                )
                        : null
        ));
    }

    @Override
    @Transactional
    public CompanyResponse changeCompanyStatus(Long id, CompanyStatus status) {
        Company company = companyRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));
        company.setStatus(status);
        Company updated = companyRepository.save(company);
        return toResponse(updated);
    }

    @Transactional(readOnly = true)
    public List<CompanyOptionResponse> getCompanyOptions() {
        return companyRepository.findAll(
                        Sort.by(Sort.Direction.ASC, "companyName")
                ).stream()
                .map(company ->
                        new CompanyOptionResponse(
                                company.getId(),
                                company.getCompanyName()
                        )
                )
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public CompanyResponse getCompanyProfile(Long companyId) {
        if (companyId == null) {
            throw new AppException(ErrorCode.COMPANY_NOT_FOUND);
        }
        Company company = companyRepository.findById(companyId)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));
        return toResponse(company);
    }

    @Override
    @Transactional
    public CompanyResponse updateCompanyProfile(Long companyId, UpdateCompanyProfileRequest request) {
        if (companyId == null) {
            throw new AppException(ErrorCode.COMPANY_NOT_FOUND);
        }
        Company company = companyRepository.findById(companyId)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));

        if (request.getCompanyName() != null && !request.getCompanyName().isBlank()) {
            company.setCompanyName(request.getCompanyName());
        }
        if (request.getTaxCode() != null && !request.getTaxCode().isBlank()) {
            if (companyRepository.existsByTaxCodeAndIdNot(request.getTaxCode(), companyId)) {
                throw new AppException(ErrorCode.TAX_CODE_ALREADY_EXISTS);
            }
            company.setTaxCode(request.getTaxCode());
        }
        if (request.getContactEmail() != null && !request.getContactEmail().isBlank()) {
            company.setBillingEmail(request.getContactEmail());
        }

        Company updated = companyRepository.save(company);
        return toResponse(updated);
    }

    private CompanyResponse toResponse(
            Company company,
            CompanySubscription sub,
            CreditAccount credit,
            List<User> users
    ) {
        CompanyResponse.CompanyResponseBuilder builder =
                CompanyResponse.builder()
                        .id(company.getId())
                        .companyCode(company.getCompanyCode())
                        .companyName(company.getCompanyName())
                        .taxCode(company.getTaxCode())
                        .billingEmail(company.getBillingEmail())
                        .status(company.getStatus())
                        .createdAt(company.getCreatedAt());

        if (sub != null) {
            if (sub.getPlan() != null) {
                builder.planName(sub.getPlan().getName());
                builder.planCode(sub.getPlan().getPlanCode());
                builder.planTier(
                        sub.getPlan().getTier() != null
                                ? sub.getPlan().getTier().name()
                                : null
                );
            }

            if (sub.getStatus() != null) {
                builder.subscriptionStatus(sub.getStatus().name());
            }

            builder.subscriptionStartedAt(sub.getStartedAt());
            builder.subscriptionExpiresAt(sub.getExpiresAt());
        }

        if (credit != null) {
            builder.creditBalance(credit.getBalance());
        }

        if (userRepository != null && company.getId() != null) {
            if (users != null) {
                builder.userCount(users.size());

                users.stream()
                        .filter(u -> u.getUserRoleType() == UserRole.ADMIN)
                        .findFirst()
                        .or(() -> users.stream().findFirst())
                        .ifPresent(admin -> {
                            builder.adminId(admin.getId());
                            builder.adminName(admin.getFullName());
                            builder.adminEmail(admin.getEmail());
                            builder.adminPhone(admin.getPhoneNumber());
                        });
            } else {
                builder.userCount(0);
            }
        }

        return builder.build();
    }

    private CompanyResponse toResponse(Company company) {
        Long companyId = company.getId();

        CompanySubscription sub = null;
        CreditAccount credit = null;
        List<User> users = null;

        if (companyId != null) {
            if (companySubscriptionRepository != null) {
                sub = companySubscriptionRepository
                        .findByCompanyId(companyId)
                        .orElse(null);
            }

            if (creditAccountRepository != null) {
                credit = creditAccountRepository
                        .findByCompanyId(companyId)
                        .orElse(null);
            }

            if (userRepository != null) {
                users = userRepository.findByCompanyId(companyId);
            }
        }

        return toResponse(company, sub, credit, users);
    }
}
