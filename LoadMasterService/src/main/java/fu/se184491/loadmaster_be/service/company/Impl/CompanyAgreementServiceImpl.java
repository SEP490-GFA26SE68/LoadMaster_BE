package fu.se184491.loadmaster_be.service.company.Impl;

import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.company.AgreementStatus;
import fu.se184491.loadmaster_be.constant.company.AgreementType;
import fu.se184491.loadmaster_be.dto.request.company.SignAgreementRequest;
import fu.se184491.loadmaster_be.dto.response.company.CompanyAgreementResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyAgreement;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyAgreementRepository;
import fu.se184491.loadmaster_be.service.company.CompanyAgreementService;
import fu.se184491.loadmaster_be.service.company.TrialAgreementEnforcementJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
@Slf4j
public class CompanyAgreementServiceImpl implements CompanyAgreementService {

    private final CompanyAgreementRepository agreementRepository;
    private final UserRepository userRepository;

    public static final String STANDARD_TRIAL_TERMS = """
            # THỎA THUẬN SỬ DỤNG DỊCH VỤ THỬ NGHIỆM NỀN TẢNG LOADMASTER
            
            **Điều 1: Mục đích & Đối tượng áp dụng**
            1.1. Thỏa thuận này áp dụng đối với các Doanh nghiệp đăng ký trải nghiệm giải pháp tối ưu hóa vận tải và quản lý kho vận trên nền tảng SaaS LoadMaster.
            1.2. Bên đăng ký xác nhận là người đại diện hợp pháp của Doanh nghiệp theo thông tin đã cung cấp.
            
            **Điều 2: Thời hạn & Quy định thử nghiệm**
            2.1. Doanh nghiệp được cấp quyền trải nghiệm hệ thống trong thời gian dùng thử tiêu chuẩn (14 ngày).
            2.2. **Quy định bắt buộc:** Trong vòng 03 ngày (72 giờ) kể từ khi được kích hoạt tài khoản, Quản trị viên Doanh nghiệp (Company Admin) bắt buộc phải thực hiện ký xác nhận Thỏa thuận này.
            2.3. Hết thời hạn 03 ngày, nếu Doanh nghiệp chưa hoàn tất ký thỏa thuận điện tử, hệ thống sẽ tự động tạm khóa tài khoản quản trị để bảo đảm an toàn thông tin và tính pháp lý của nền tảng, kể cả khi thời hạn gói dùng thử vẫn còn hiệu lực.
            
            **Điều 3: Hạn mức sử dụng & Trách nhiệm dữ liệu**
            3.1. Nền tảng cấp hạn mức Credits dùng thử để thực hiện các tác vụ tối ưu hóa xếp dỡ (3D packing) và định tuyến giao hàng.
            3.2. Doanh nghiệp cam kết không sử dụng nền tảng cho các mục đích vi phạm pháp luật, không can thiệp trái phép vào hệ thống hoặc lạm dụng tài nguyên tính toán.
            3.3. Dữ liệu chuyến hàng, phương tiện và hàng hóa của Doanh nghiệp được bảo mật tuyệt đối theo chính sách bảo mật của LoadMaster.
            
            **Điều 4: Hiệu lực thỏa thuận**
            Thỏa thuận này có hiệu lực kể từ thời điểm Người đại diện Doanh nghiệp bấm xác nhận ký điện tử trên hệ thống.
            """;

    @Override
    public CompanyAgreement createTrialAgreement(Company company, User adminUser, LocalDateTime approvedAt) {
        LocalDateTime deadline = approvedAt.plusDays(3);
        String code = "AGR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        CompanyAgreement agreement = CompanyAgreement.builder()
                .company(company)
                .user(adminUser)
                .agreementType(AgreementType.TRIAL_TERMS)
                .agreementCode(code)
                .title("Thỏa thuận Sử dụng Dịch vụ Thử nghiệm LoadMaster")
                .content(STANDARD_TRIAL_TERMS)
                .status(AgreementStatus.PENDING)
                .deadlineAt(deadline)
                .companyName(company.getCompanyName())
                .companyCode(company.getCompanyCode())
                .taxCode(company.getTaxCode())
                .signerName(adminUser != null ? adminUser.getFullName() : null)
                .signerEmail(adminUser != null ? adminUser.getEmail() : null)
                .signerPhone(adminUser != null ? adminUser.getPhoneNumber() : null)
                .build();

        return agreementRepository.save(agreement);
    }

    @Override
    public CompanyAgreement createOfficialServiceAgreement(Company company, User adminUser, LocalDateTime approvedAt) {
        String code = "AGR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String content = """
            **THỎA THUẬN CUNG CẤP VÀ SỬ DỤNG DỊCH VỤ CHÍNH THỨC LOADMASTER**
            
            **Điều 1: Phạm vi dịch vụ**
            LoadMaster cung cấp giải pháp chuyển đổi số logistics, tối ưu hóa xếp hàng 3D, lập kế hoạch lộ trình và quản trị vận tải cho Doanh nghiệp theo gói cước chính thức đã đăng ký.
            
            **Điều 2: Quyền và nghĩa vụ của Doanh nghiệp**
            2.1. Doanh nghiệp được kích hoạt đầy đủ các tính năng của gói dịch vụ chính thức, hạn mức credit hàng tháng và hỗ trợ kỹ thuật theo cam kết dịch vụ (SLA).
            2.2. Doanh nghiệp chịu trách nhiệm quản lý tài khoản người dùng, phân quyền nhân viên và bảo mật thông tin đăng nhập trong tổ chức.
            
            **Điều 3: Bảo mật thông tin**
            Mọi dữ liệu đơn hàng, lộ trình, phương tiện và nhân sự của Doanh nghiệp được bảo mật tuyệt đối theo tiêu chuẩn an toàn thông tin của LoadMaster.
            
            **Điều 4: Hiệu lực thỏa thuận**
            Thỏa thuận này có hiệu lực chính thức kể từ thời điểm Doanh nghiệp thanh toán kích hoạt gói cước thành công.
            """;

        LocalDateTime deadline = approvedAt.plusDays(365);
        CompanyAgreement agreement = CompanyAgreement.builder()
                .company(company)
                .user(adminUser)
                .agreementType(AgreementType.SERVICE_CONTRACT)
                .agreementCode(code)
                .title("Thỏa thuận Sử dụng Dịch vụ Chính thức LoadMaster")
                .content(content)
                .status(AgreementStatus.SIGNED)
                .deadlineAt(deadline)
                .signedAt(approvedAt)
                .companyName(company.getCompanyName())
                .companyCode(company.getCompanyCode())
                .taxCode(company.getTaxCode())
                .signerName(adminUser != null ? adminUser.getFullName() : null)
                .signerEmail(adminUser != null ? adminUser.getEmail() : null)
                .signerPhone(adminUser != null ? adminUser.getPhoneNumber() : null)
                .build();

        return agreementRepository.save(agreement);
    }

    @Override
    @Transactional(readOnly = true)
    public CompanyAgreementResponse getMyAgreement(User currentUser) {
        if (currentUser.getCompany() == null || currentUser.getCompany().getId() == null) {
            throw new AppException(ErrorCode.AGREEMENT_NOT_FOUND, "Người dùng chưa thuộc doanh nghiệp nào");
        }

        CompanyAgreement agreement = agreementRepository
                .findFirstByCompanyIdOrderByCreatedAtDescIdDesc(currentUser.getCompany().getId())
                .orElseThrow(() -> new AppException(ErrorCode.AGREEMENT_NOT_FOUND));

        return toResponse(agreement);
    }

    @Override
    public CompanyAgreementResponse signAgreement(User currentUser, SignAgreementRequest request, String clientIp, String signerDevice) {
        if (currentUser.getCompany() == null || currentUser.getCompany().getId() == null) {
            throw new AppException(ErrorCode.AGREEMENT_NOT_FOUND, "Người dùng chưa thuộc doanh nghiệp nào");
        }

        CompanyAgreement agreement = agreementRepository
                .findFirstByCompanyIdOrderByCreatedAtDescIdDesc(currentUser.getCompany().getId())
                .orElseThrow(() -> new AppException(ErrorCode.AGREEMENT_NOT_FOUND));

        if (agreement.getStatus() == AgreementStatus.SIGNED) {
            throw new AppException(ErrorCode.AGREEMENT_ALREADY_SIGNED);
        }

        LocalDateTime now = LocalDateTime.now();

        // Quá 30 ngày kể từ lúc thỏa thuận thật sự thành EXPIRED thì không ký được nữa (cùng mốc với
        // TrialAgreementEnforcementJob). Bản ghi cũ chưa có expiredAt thì tính từ hạn 72 giờ.
        LocalDateTime expiredFrom = agreement.getExpiredAt() != null
                ? agreement.getExpiredAt()
                : agreement.getDeadlineAt();
        LocalDateTime hardDeleteLimit = expiredFrom.plusDays(TrialAgreementEnforcementJob.HARD_DELETE_AFTER_DAYS);
        if (now.isAfter(hardDeleteLimit)) {
            log.warn("User {} attempted to sign agreement {} past 30-day limit {}", currentUser.getId(), agreement.getId(), hardDeleteLimit);
            agreement.setStatus(AgreementStatus.EXPIRED);
            if (agreement.getExpiredAt() == null) {
                agreement.setExpiredAt(now);
            }
            agreementRepository.save(agreement);

            currentUser.setStatus(UserStatus.FLAGGED);
            currentUser.preUpdate();
            userRepository.save(currentUser);

            throw new AppException(ErrorCode.AGREEMENT_DEADLINE_EXPIRED);
        }

        // Nếu user đang bị FLAGGED thì mở khóa phục hồi về ACTIVE khi ký
        if (currentUser.getStatus() == UserStatus.FLAGGED) {
            currentUser.setStatus(UserStatus.ACTIVE);
            currentUser.preUpdate();
            userRepository.save(currentUser);
            log.info("User {} un-flagged to ACTIVE upon signing agreement {}", currentUser.getId(), agreement.getId());
        }

        agreement.setStatus(AgreementStatus.SIGNED);
        agreement.setSignedAt(now);
        agreement.setUser(currentUser);
        if (request != null && request.signerName() != null && !request.signerName().isBlank()) {
            agreement.setSignerName(request.signerName().trim());
        } else if (currentUser.getFullName() != null) {
            agreement.setSignerName(currentUser.getFullName());
        }
        if (request != null && request.signerPhone() != null && !request.signerPhone().isBlank()) {
            agreement.setSignerPhone(request.signerPhone().trim());
        } else if (currentUser.getPhoneNumber() != null) {
            agreement.setSignerPhone(currentUser.getPhoneNumber());
        }
        if (request != null && request.signerEmail() != null && !request.signerEmail().isBlank()) {
            agreement.setSignerEmail(request.signerEmail().trim());
        } else {
            agreement.setSignerEmail(currentUser.getEmail());
        }
        agreement.setIpAddress(clientIp);
        if (signerDevice != null && !signerDevice.isBlank()) {
            agreement.setSignerDevice(signerDevice.trim());
        }

        CompanyAgreement saved = agreementRepository.save(agreement);
        log.info("Agreement {} signed successfully by user {} for company {}", saved.getId(), currentUser.getId(), currentUser.getCompany().getId());

        return toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public CompanyAgreementResponse getCompanyAgreement(Long companyId) {
        CompanyAgreement agreement = agreementRepository
                .findFirstByCompanyIdOrderByCreatedAtDescIdDesc(companyId)
                .orElseThrow(() -> new AppException(ErrorCode.AGREEMENT_NOT_FOUND));

        return toResponse(agreement);
    }

    private CompanyAgreementResponse toResponse(CompanyAgreement a) {
        LocalDateTime now = LocalDateTime.now();
        boolean isExpired = a.getStatus() == AgreementStatus.PENDING && a.getDeadlineAt().isBefore(now);
        long hoursRemaining = 0;
        if (a.getStatus() == AgreementStatus.PENDING && !isExpired) {
            hoursRemaining = Math.max(0, Duration.between(now, a.getDeadlineAt()).toHours());
        }

        return CompanyAgreementResponse.builder()
                .id(a.getId())
                .companyId(a.getCompany() != null ? a.getCompany().getId() : null)
                .companyName(a.getCompanyName())
                .companyCode(a.getCompanyCode())
                .taxCode(a.getTaxCode())
                .userId(a.getUser() != null ? a.getUser().getId() : null)
                .agreementType(a.getAgreementType())
                .agreementCode(a.getAgreementCode())
                .title(a.getTitle())
                .content(a.getContent())
                .status(isExpired ? AgreementStatus.EXPIRED : a.getStatus())
                .deadlineAt(a.getDeadlineAt())
                .signedAt(a.getSignedAt())
                .signerName(a.getSignerName())
                .signerEmail(a.getSignerEmail())
                .signerPhone(a.getSignerPhone())
                .ipAddress(a.getIpAddress())
                .signerDevice(a.getSignerDevice())
                .isExpired(isExpired)
                .hoursRemaining(hoursRemaining)
                .createdAt(a.getCreatedAt())
                .build();
    }
}
