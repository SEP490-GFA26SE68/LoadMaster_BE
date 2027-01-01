package fu.se184491.loadmaster_be.service.payroll.impl;

import fu.se184491.loadmaster_be.client.BrevoClient;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.payroll.PayrollPeriodStatus;
import fu.se184491.loadmaster_be.dto.request.payroll.CompanyDispatcherPayrollRateRequest;
import fu.se184491.loadmaster_be.dto.request.payroll.DispatcherBaseSalaryRequest;
import fu.se184491.loadmaster_be.dto.request.payroll.DispatcherPayrollLineRequest;
import fu.se184491.loadmaster_be.dto.request.payroll.DispatcherPayrollPenaltyRequest;
import fu.se184491.loadmaster_be.dto.response.payroll.CompanyDispatcherPayrollRateResponse;
import fu.se184491.loadmaster_be.dto.response.payroll.DispatcherBaseSalaryResponse;
import fu.se184491.loadmaster_be.dto.response.payroll.DispatcherPayrollPeriodResponse;
import fu.se184491.loadmaster_be.dto.response.payroll.DispatcherPayrollStatementResponse;
import fu.se184491.loadmaster_be.dto.response.payroll.DispatcherPayrollSummaryResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.payroll.CompanyDispatcherPayrollRate;
import fu.se184491.loadmaster_be.entity.payroll.DispatcherBaseSalaryOverride;
import fu.se184491.loadmaster_be.entity.payroll.DispatcherPayroll;
import fu.se184491.loadmaster_be.entity.payroll.DispatcherPayrollPeriod;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.AfterCommit;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.payroll.CompanyDispatcherPayrollRateRepository;
import fu.se184491.loadmaster_be.repository.payroll.DispatcherBaseSalaryOverrideRepository;
import fu.se184491.loadmaster_be.repository.payroll.DispatcherPayrollPeriodRepository;
import fu.se184491.loadmaster_be.repository.payroll.DispatcherPayrollRepository;
import fu.se184491.loadmaster_be.service.payroll.DispatcherPayrollService;
import fu.se184491.loadmaster_be.service.payroll.PayrollMath;
import fu.se184491.loadmaster_be.service.payroll.RegionalRateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
@Transactional
public class DispatcherPayrollServiceImpl implements DispatcherPayrollService {

    private static final ZoneId VIETNAM_TIME_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final CompanyDispatcherPayrollRateRepository rateRepository;
    private final RegionalRateService regionalRates;
    private final CompanyRepository companyRepository;
    private final DispatcherBaseSalaryOverrideRepository baseSalaryOverrideRepository;
    private final DispatcherPayrollPeriodRepository periodRepository;
    private final DispatcherPayrollRepository dispatcherPayrollRepository;
    private final UserRepository userRepository;
    private final BrevoClient brevoClient;

    @Override
    @Transactional(readOnly = true)
    public List<CompanyDispatcherPayrollRateResponse> getRates(Long companyId) {
        List<CompanyDispatcherPayrollRate> rates = rateRepository.findByCompanyIdOrderByEffectiveFromDesc(companyId);
        if (rates.isEmpty()) return List.of();
        Map<LocalDate, PayrollPeriodStatus> statusByStart = periodRepository
                .findByCompanyIdAndPeriodStartIn(
                        companyId, rates.stream().map(CompanyDispatcherPayrollRate::getEffectiveFrom).toList())
                .stream()
                .collect(Collectors.toMap(
                        DispatcherPayrollPeriod::getPeriodStart, DispatcherPayrollPeriod::getStatus, (first, ignored) -> first));
        return rates.stream()
                .map(rate -> rateResponse(rate, statusByStart.get(rate.getEffectiveFrom())))
                .toList();
    }

    @Override
    public CompanyDispatcherPayrollRateResponse createRate(Long companyId, CompanyDispatcherPayrollRateRequest request) {
        lockCompanyForPayrollUpdate(companyId);
        LocalDate effectiveFrom = request.effectiveFrom();
        if (effectiveFrom.getDayOfMonth() != 1) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_PERIOD);
        }
        Optional<CompanyDispatcherPayrollRate> existingRate = rateRepository.findByCompanyIdAndEffectiveFrom(companyId, effectiveFrom);
        boolean hasExistingRate = rateRepository.existsByCompanyId(companyId);
        LocalDate earliestAllowed = hasExistingRate
                ? YearMonth.now(VIETNAM_TIME_ZONE).plusMonths(1).atDay(1)
                : YearMonth.now(VIETNAM_TIME_ZONE).atDay(1);
        if (existingRate.isEmpty() && effectiveFrom.isBefore(earliestAllowed)) {
            throw new AppException(ErrorCode.PAYROLL_RATE_EFFECTIVE_DATE_TOO_EARLY);
        }
        if (existingRate.isEmpty()) {
            periodRepository.findByCompanyIdAndPeriodStart(companyId, effectiveFrom)
                    .filter(period -> period.getStatus() == PayrollPeriodStatus.LOCKED)
                    .ifPresent(period -> { throw new AppException(ErrorCode.PAYROLL_PERIOD_LOCKED); });
        }
        List<DispatcherPayrollPeriod> affectedDrafts = existingRate.isPresent()
                ? periodRepository.findByCompanyIdAndPayrollRateIdAndStatusOrderByPeriodStartAsc(
                        companyId, existingRate.get().getId(), PayrollPeriodStatus.DRAFT)
                : List.of();

        CompanyDispatcherPayrollRate rate = existingRate
                .orElseGet(() -> CompanyDispatcherPayrollRate.builder()
                        .company(companyReference(companyId))
                        .effectiveFrom(effectiveFrom)
                        .build());
        rate.setBaseSalaryVnd(PayrollMath.legacyRoleSalary(effectiveFrom, rate.getBaseSalaryVnd(), request.baseSalaryVnd()));
        // Preserve the legacy value only for unassigned accounts and pre-regional periods.
        rate.setOvertimeVndPerHour(PayrollMath.legacyRoleSalary(
                effectiveFrom, rate.getOvertimeVndPerHour(), request.overtimeVndPerHour()));
        rate.setOvertimeHoursPerDay(request.overtimeHoursPerDay());
        rate.setOvertimeDaysPerMonth(request.overtimeDaysPerMonth());
        rate.setKpiAmountVnd(request.kpiAmountVnd());

        CompanyDispatcherPayrollRate savedRate = rateRepository.save(rate);
        for (DispatcherPayrollPeriod draft : affectedDrafts) {
            calculatePeriod(companyId, YearMonth.from(draft.getPeriodStart()).toString());
        }
        return rateResponse(savedRate, periodRepository.findByCompanyIdAndPeriodStart(companyId, savedRate.getEffectiveFrom())
                .map(DispatcherPayrollPeriod::getStatus).orElse(null));
    }

    @Override
    public DispatcherBaseSalaryResponse setDispatcherBaseSalary(
            Long companyId, Long dispatcherId, DispatcherBaseSalaryRequest request) {
        if (request.effectiveFrom().getDayOfMonth() != 1) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_PERIOD);
        }
        if (request.effectiveFrom().isBefore(YearMonth.now(VIETNAM_TIME_ZONE).plusMonths(1).atDay(1))) {
            throw new AppException(ErrorCode.PAYROLL_RATE_EFFECTIVE_DATE_TOO_EARLY);
        }
        User dispatcher = userRepository.findById(dispatcherId)
                .filter(user -> isCompanyDispatcher(user, companyId))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        Optional<DispatcherBaseSalaryOverride> current = baseSalaryOverrideRepository
                .findFirstByDispatcherIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                        dispatcherId, request.effectiveFrom());
        BigDecimal legacy = rateRepository
                .findFirstByCompanyIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(companyId, request.effectiveFrom())
                .map(CompanyDispatcherPayrollRate::getBaseSalaryVnd)
                .orElse(BigDecimal.ZERO);
        BigDecimal companyBase = regionalRates.validateIndividualSalary(
                companyId, dispatcher.getRegion(), request.effectiveFrom(), legacy, request.baseSalaryVnd());
        BigDecimal before = current.map(DispatcherBaseSalaryOverride::getBaseSalaryVnd)
                .map(raise -> raise.max(companyBase)).orElse(companyBase).setScale(0, RoundingMode.HALF_UP);

        DispatcherBaseSalaryOverride override = current
                .filter(existing -> existing.getEffectiveFrom().equals(request.effectiveFrom()))
                .orElseGet(() -> DispatcherBaseSalaryOverride.builder()
                        .company(companyReference(companyId))
                        .dispatcher(dispatcher)
                        .effectiveFrom(request.effectiveFrom())
                        .build());
        override.setBaseSalaryVnd(request.baseSalaryVnd());
        override = baseSalaryOverrideRepository.save(override);

        BigDecimal after = override.getBaseSalaryVnd().max(companyBase).setScale(0, RoundingMode.HALF_UP);
        if (after.compareTo(before) > 0) {
            notifyBaseSalaryRaised(dispatcher, request.effectiveFrom(), before, after);
        }
        return new DispatcherBaseSalaryResponse(override.getId(), dispatcher.getId(),
                dispatcher.getFullName(), override.getEffectiveFrom(), override.getBaseSalaryVnd());
    }

    @Override
    public DispatcherPayrollPeriodResponse calculatePeriod(Long companyId, String period) {
        lockCompanyForPayrollUpdate(companyId);
        YearMonth month = parsePeriod(period);
        LocalDate periodStart = month.atDay(1);
        CompanyDispatcherPayrollRate rate = rateRepository
                .findFirstByCompanyIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(companyId, periodStart)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_RATE_NOT_CONFIGURED));

        DispatcherPayrollPeriod payrollPeriod = periodRepository.findByCompanyIdAndPeriodStartForUpdate(companyId, periodStart)
                .orElseGet(() -> DispatcherPayrollPeriod.builder()
                        .company(companyReference(companyId))
                        .periodStart(periodStart)
                        .status(PayrollPeriodStatus.DRAFT)
                        .build());
        if (payrollPeriod.getStatus() == PayrollPeriodStatus.LOCKED) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_LOCKED);
        }
        payrollPeriod.setPayrollRate(rate);

        Map<Long, LineInputs> preserved = new HashMap<>();
        if (payrollPeriod.getId() != null) {
            for (DispatcherPayroll line : payrollPeriod.getDispatcherPayrolls()) {
                preserved.put(line.getDispatcher().getId(),
                        new LineInputs(
                                line.getOvertimeDays(),
                                kpiAchieved(line.getKpiAmountVnd()),
                                penaltyOf(line),
                                line.getPenaltyNote()));
            }
            payrollPeriod.getDispatcherPayrolls().clear();
            periodRepository.flush();
        }

        List<User> dispatchers = userRepository
                .findByCompanyIdAndUserRoleTypeAndStatus(companyId, UserRole.DISPATCHER, UserStatus.ACTIVE)
                .stream()
                .sorted(Comparator.comparing(User::getId))
                .toList();
        for (User dispatcher : dispatchers) {
            LineInputs inputs = preserved.getOrDefault(dispatcher.getId(), defaultLineInputs(rate, month));
            payrollPeriod.getDispatcherPayrolls().add(newLine(payrollPeriod, dispatcher, rate, inputs));
        }
        periodRepository.save(payrollPeriod);
        return periodResponse(payrollPeriod);
    }

    @Override
    @Transactional(readOnly = true)
    public DispatcherPayrollPeriodResponse getPeriod(Long companyId, String period) {
        return periodResponse(findPeriod(companyId, parsePeriod(period).atDay(1)));
    }

    @Override
    public void deleteDraftPeriod(Long companyId, String period) {
        DispatcherPayrollPeriod payrollPeriod = findPeriodForUpdate(companyId, parsePeriod(period).atDay(1));
        if (payrollPeriod.getStatus() == PayrollPeriodStatus.LOCKED) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_LOCKED);
        }
        periodRepository.delete(payrollPeriod);
    }

    @Override
    public DispatcherPayrollPeriodResponse lockPeriod(Long companyId, String period) {
        YearMonth month = parsePeriod(period);
        if (month.isAfter(YearMonth.now(VIETNAM_TIME_ZONE))) {
            throw new AppException(ErrorCode.PAYROLL_FUTURE_PERIOD_CANNOT_LOCK);
        }
        lockCompanyForPayrollUpdate(companyId);
        DispatcherPayrollPeriod payrollPeriod = findPeriodForUpdate(companyId, month.atDay(1));
        becomeSoleLockedPeriod(companyId, payrollPeriod);
        return periodResponse(payrollPeriod);
    }

    @Override
    public DispatcherPayrollPeriodResponse unlockPeriod(Long companyId, String period) {
        lockCompanyForPayrollUpdate(companyId);
        DispatcherPayrollPeriod payrollPeriod = findPeriodForUpdate(companyId, parsePeriod(period).atDay(1));
        if (payrollPeriod.getStatus() == PayrollPeriodStatus.LOCKED) {
            payrollPeriod.setStatus(PayrollPeriodStatus.DRAFT);
            payrollPeriod.setLockedAt(null);
            periodRepository.save(payrollPeriod);
        }
        return periodResponse(payrollPeriod);
    }

    @Override
    public DispatcherPayrollPeriodResponse updateLine(
            Long companyId, String period, Long dispatcherId, DispatcherPayrollLineRequest request) {
        lockCompanyForPayrollUpdate(companyId);
        YearMonth month = parsePeriod(period);
        DispatcherPayrollPeriod payrollPeriod = findPeriodForUpdate(companyId, month.atDay(1));
        requireOvertimeDays(month, request.overtimeDays());
        DispatcherPayroll line = payrollPeriod.getDispatcherPayrolls().stream()
                .filter(item -> item.getDispatcher() != null && Objects.equals(item.getDispatcher().getId(), dispatcherId))
                .findFirst()
                .or(() -> dispatcherPayrollRepository.findByPayrollPeriodIdAndDispatcherId(payrollPeriod.getId(), dispatcherId))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        boolean achieved = kpiAchieved(request.kpiAmountVnd());
        applyAmounts(
                line,
                request.overtimeDays(),
                resolvedKpiAmount(payrollPeriod.getPayrollRate(), achieved, request.kpiAmountVnd()));
        dispatcherPayrollRepository.save(line);
        return periodResponse(payrollPeriod);
    }

    @Override
    public DispatcherPayrollPeriodResponse setDispatcherPenalty(
            Long companyId, String period, Long dispatcherId, DispatcherPayrollPenaltyRequest request) {
        lockCompanyForPayrollUpdate(companyId);
        DispatcherPayrollPeriod payrollPeriod = findPeriodForUpdate(companyId, parsePeriod(period).atDay(1));
        if (payrollPeriod.getStatus() == PayrollPeriodStatus.LOCKED) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_LOCKED);
        }
        DispatcherPayroll line = payrollPeriod.getDispatcherPayrolls().stream()
                .filter(item -> item.getDispatcher() != null && Objects.equals(item.getDispatcher().getId(), dispatcherId))
                .findFirst()
                .or(() -> dispatcherPayrollRepository.findByPayrollPeriodIdAndDispatcherId(payrollPeriod.getId(), dispatcherId))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        BigDecimal penalty = request.penaltyVnd().setScale(0, RoundingMode.HALF_UP);
        String note = request.note() == null ? "" : request.note().trim();
        if (penalty.signum() > 0 && note.isEmpty()) {
            throw new AppException(ErrorCode.PAYROLL_PENALTY_NOTE_REQUIRED);
        }
        BigDecimal gross = line.getBaseSalaryVnd().add(line.getOvertimeAmountVnd()).add(line.getKpiAmountVnd());
        if (penalty.compareTo(gross) > 0) {
            throw new AppException(ErrorCode.PAYROLL_PENALTY_EXCEEDS_SALARY);
        }

        line.setPenaltyVnd(penalty);
        line.setPenaltyNote(penalty.signum() > 0 ? note : null);
        applyAmounts(line, line.getOvertimeDays(), line.getKpiAmountVnd());
        dispatcherPayrollRepository.save(line);
        return periodResponse(payrollPeriod);
    }

    @Override
    @Transactional(readOnly = true)
    public DispatcherPayrollStatementResponse getCompanyDispatcherStatement(Long companyId, Long dispatcherId, String period) {
        User dispatcher = requireCompanyDispatcher(companyId, dispatcherId);
        return statement(companyId, dispatcher, parsePeriod(period));
    }

    @Override
    @Transactional(readOnly = true)
    public DispatcherPayrollStatementResponse getDispatcherStatement(Long companyId, Long dispatcherId, String period) {
        User dispatcher = requireCompanyDispatcher(companyId, dispatcherId);
        return statement(companyId, dispatcher, parsePeriod(period));
    }

    private void notifyBaseSalaryRaised(User dispatcher, LocalDate effectiveFrom, BigDecimal before, BigDecimal after) {
        if (brevoClient == null || dispatcher.getEmail() == null || dispatcher.getEmail().isBlank()) return;
        String recipient = dispatcher.getEmail();
        String month = String.format("%02d/%d", effectiveFrom.getMonthValue(), effectiveFrom.getYear());
        NumberFormat money = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"));
        String name = HtmlUtils.htmlEscape(dispatcher.getFullName() != null ? dispatcher.getFullName() : recipient);
        String companyName = dispatcher.getCompany() != null && dispatcher.getCompany().getCompanyName() != null
                ? HtmlUtils.htmlEscape(dispatcher.getCompany().getCompanyName()) : "";
        String previous = before.signum() > 0 ? " (trước đây " + money.format(before) + " đ)" : "";
        String subject = "LoadMaster - Lương cứng của bạn được điều chỉnh từ tháng " + month;
        String content = "Xin chào <strong>" + name + "</strong>,\n\n"
                + (companyName.isEmpty() ? "Công ty" : "Công ty <strong>" + companyName + "</strong>")
                + " vừa điều chỉnh lương cứng của bạn.\n\n"
                + "Từ tháng " + month + ", lương cứng của bạn là <strong>" + money.format(after) + " đ</strong>" + previous + ".\n\n"
                + "Bạn có thể xem chi tiết trong mục Phiếu lương trên ứng dụng của công ty.\n\n"
                + "Trân trọng,\nĐội ngũ LoadMaster";
        AfterCommit.run("email tăng lương cứng điều phối", () -> {
            try {
                brevoClient.sendEmail(recipient, subject, content);
            } catch (RuntimeException ex) {
                log.warn("Không gửi được email tăng lương cứng cho điều phối {}: {}", dispatcher.getId(), ex.getMessage());
            }
        });
    }

    private void applyAmounts(DispatcherPayroll line, int overtimeDays, BigDecimal kpiAmountVnd) {
        BigDecimal overtimeAmount = PayrollMath.overtimeAmount(
                line.getOvertimeVndPerHour(), line.getOvertimeHoursPerDay(), overtimeDays);
        BigDecimal kpi = kpiAmountVnd == null ? BigDecimal.ZERO : kpiAmountVnd.setScale(0, RoundingMode.HALF_UP);
        if (kpi.signum() < 0) throw new AppException(ErrorCode.PAYROLL_INVALID_AMOUNT);
        line.setOvertimeDays(overtimeDays);
        line.setOvertimeAmountVnd(overtimeAmount);
        line.setKpiAmountVnd(kpi);
        line.setTotalSalaryVnd(PayrollMath.netSalary(
                line.getBaseSalaryVnd(), overtimeAmount, BigDecimal.ZERO, kpi, penaltyOf(line)));
    }

    private BigDecimal dispatcherBaseSalary(User dispatcher, LocalDate periodStart, CompanyDispatcherPayrollRate rate) {
        Long dispatcherId = dispatcher.getId();
        BigDecimal companyBase = regionalRates.base(
                dispatcher.getCompany().getId(), dispatcher.getRegion(), periodStart, rate.getBaseSalaryVnd());
        BigDecimal base = baseSalaryOverrideRepository
                .findFirstByDispatcherIdAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(dispatcherId, periodStart)
                .map(DispatcherBaseSalaryOverride::getBaseSalaryVnd)
                .map(raise -> raise.max(companyBase))
                .orElse(companyBase);
        return base.setScale(0, RoundingMode.HALF_UP);
    }

    private DispatcherPayrollStatementResponse statement(Long companyId, User dispatcher, YearMonth month) {
        LocalDate periodStart = month.atDay(1);
        DispatcherPayrollPeriod payrollPeriod = periodRepository.findByCompanyIdAndPeriodStart(companyId, periodStart)
                .orElse(null);
        if (payrollPeriod == null) {
            return uncalculated(month, null, dispatcher);
        }
        DispatcherPayroll line = dispatcherPayrollRepository
                .findByPayrollPeriodIdAndDispatcherId(payrollPeriod.getId(), dispatcher.getId())
                .orElse(null);
        if (line == null) {
            return uncalculated(month, payrollPeriod.getStatus(), dispatcher);
        }
        return new DispatcherPayrollStatementResponse(
                true, month.toString(), payrollPeriod.getStatus(), dispatcher.getId(), dispatcher.getFullName(),
                line.getBaseSalaryVnd(), line.getOvertimeVndPerHour(), line.getOvertimeHoursPerDay(),
                line.getOvertimeDays(), line.getOvertimeAmountVnd(), line.getKpiAmountVnd(),
                penaltyOf(line), line.getPenaltyNote(), line.getTotalSalaryVnd());
    }

    private DispatcherPayrollStatementResponse uncalculated(YearMonth month, PayrollPeriodStatus status, User dispatcher) {
        return new DispatcherPayrollStatementResponse(
                false, month.toString(), status, dispatcher.getId(), dispatcher.getFullName(),
                null, null, null, null, null, null, null, null, null);
    }

    private DispatcherPayrollPeriodResponse periodResponse(DispatcherPayrollPeriod period) {
        List<DispatcherPayrollSummaryResponse> dispatchers = period.getDispatcherPayrolls().stream()
                .sorted(Comparator.comparing(line -> line.getDispatcher().getId()))
                .map(line -> new DispatcherPayrollSummaryResponse(
                        line.getDispatcher().getId(),
                        line.getDispatcher().getFullName(),
                        line.getBaseSalaryVnd(),
                        line.getOvertimeDays(),
                        line.getOvertimeAmountVnd(),
                        line.getKpiAmountVnd(),
                        penaltyOf(line),
                        line.getPenaltyNote(),
                        line.getTotalSalaryVnd()))
                .toList();
        return new DispatcherPayrollPeriodResponse(
                YearMonth.from(period.getPeriodStart()).toString(), period.getStatus(),
                resolvedKpiAmount(period.getPayrollRate(), true), dispatchers);
    }

    private CompanyDispatcherPayrollRateResponse rateResponse(
            CompanyDispatcherPayrollRate rate, PayrollPeriodStatus periodStatus) {
        return new CompanyDispatcherPayrollRateResponse(
                rate.getId(), rate.getEffectiveFrom(), rate.getBaseSalaryVnd(),
                rate.getOvertimeVndPerHour(), rate.getOvertimeHoursPerDay(), rate.getOvertimeDaysPerMonth(),
                rateKpiAmount(rate), periodStatus);
    }

    private void becomeSoleLockedPeriod(Long companyId, DispatcherPayrollPeriod payrollPeriod) {
        for (DispatcherPayrollPeriod other : periodRepository.findByCompanyIdAndStatus(companyId, PayrollPeriodStatus.LOCKED)) {
            if (!Objects.equals(other.getId(), payrollPeriod.getId())) {
                other.setStatus(PayrollPeriodStatus.DRAFT);
                other.setLockedAt(null);
            }
        }
        if (payrollPeriod.getStatus() != PayrollPeriodStatus.LOCKED) {
            payrollPeriod.setStatus(PayrollPeriodStatus.LOCKED);
            payrollPeriod.setLockedAt(LocalDateTime.now(VIETNAM_TIME_ZONE).truncatedTo(ChronoUnit.SECONDS));
            periodRepository.save(payrollPeriod);
        }
    }

    private DispatcherPayrollPeriod findPeriod(Long companyId, LocalDate periodStart) {
        return periodRepository.findByCompanyIdAndPeriodStart(companyId, periodStart)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
    }

    private DispatcherPayrollPeriod findPeriodForUpdate(Long companyId, LocalDate periodStart) {
        return periodRepository.findByCompanyIdAndPeriodStartForUpdate(companyId, periodStart)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PERIOD_NOT_FOUND));
    }

    private YearMonth parsePeriod(String period) {
        try {
            YearMonth month = YearMonth.parse(period);
            if (!month.toString().equals(period)) throw new DateTimeParseException("Invalid payroll period", period, 0);
            return month;
        } catch (DateTimeParseException | NullPointerException exception) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_PERIOD);
        }
    }

    private void requireOvertimeDays(YearMonth month, int overtimeDays) {
        if (overtimeDays < 0 || overtimeDays > month.lengthOfMonth()) {
            throw new AppException(ErrorCode.PAYROLL_INVALID_OVERTIME_DAYS);
        }
    }

    private User requireCompanyDispatcher(Long companyId, Long dispatcherId) {
        return userRepository.findById(dispatcherId)
                .filter(user -> isCompanyDispatcher(user, companyId))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
    }

    private boolean isCompanyDispatcher(User user, Long companyId) {
        return user != null
                && user.getCompany() != null
                && Objects.equals(user.getCompany().getId(), companyId)
                && user.getUserRoleType() == UserRole.DISPATCHER;
    }

    private Company companyReference(Long companyId) {
        return Company.builder().id(companyId).build();
    }

    private void lockCompanyForPayrollUpdate(Long companyId) {
        companyRepository.findByIdForPayrollUpdate(companyId)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));
    }

    private LineInputs defaultLineInputs(CompanyDispatcherPayrollRate rate, YearMonth month) {
        int days = rate.getOvertimeDaysPerMonth() == null ? 0 : rate.getOvertimeDaysPerMonth();
        if (days < 0) days = 0;
        if (days > month.lengthOfMonth()) days = month.lengthOfMonth();
        return new LineInputs(days, false, BigDecimal.ZERO, null);
    }

    private DispatcherPayroll newLine(
            DispatcherPayrollPeriod period,
            User dispatcher,
            CompanyDispatcherPayrollRate rate,
            LineInputs inputs
    ) {
        DispatcherPayroll line = DispatcherPayroll.builder()
                .payrollPeriod(period)
                .dispatcher(dispatcher)
                .overtimeVndPerHour(regionalRates.hourly(
                        period.getCompany().getId(), dispatcher.getRegion(), period.getPeriodStart(),
                        rate.getOvertimeVndPerHour()))
                .overtimeHoursPerDay(rate.getOvertimeHoursPerDay())
                .penaltyVnd(inputs.penaltyVnd())
                .penaltyNote(inputs.penaltyNote())
                .build();
        line.setBaseSalaryVnd(dispatcherBaseSalary(dispatcher, period.getPeriodStart(), rate));
        applyAmounts(line, inputs.overtimeDays(), resolvedKpiAmount(rate, inputs.kpiAchieved()));
        return line;
    }

    private static BigDecimal penaltyOf(DispatcherPayroll line) {
        return line.getPenaltyVnd() == null ? BigDecimal.ZERO : line.getPenaltyVnd();
    }

    private BigDecimal resolvedKpiAmount(CompanyDispatcherPayrollRate rate, boolean achieved) {
        return resolvedKpiAmount(rate, achieved, null);
    }

    private BigDecimal resolvedKpiAmount(
            CompanyDispatcherPayrollRate rate, boolean achieved, BigDecimal requestedAmount) {
        if (!achieved) return BigDecimal.ZERO.setScale(0, RoundingMode.HALF_UP);
        BigDecimal fromRate = rateKpiAmount(rate);
        if (fromRate.signum() > 0) return fromRate;
        if (requestedAmount == null || requestedAmount.signum() <= 0) return fromRate;
        return requestedAmount.setScale(0, RoundingMode.HALF_UP);
    }

    private BigDecimal rateKpiAmount(CompanyDispatcherPayrollRate rate) {
        if (rate == null || rate.getKpiAmountVnd() == null) {
            return BigDecimal.ZERO.setScale(0, RoundingMode.HALF_UP);
        }
        BigDecimal kpi = rate.getKpiAmountVnd().setScale(0, RoundingMode.HALF_UP);
        if (kpi.signum() < 0) throw new AppException(ErrorCode.PAYROLL_INVALID_AMOUNT);
        return kpi;
    }

    private boolean kpiAchieved(BigDecimal kpiAmountVnd) {
        return kpiAmountVnd != null && kpiAmountVnd.signum() > 0;
    }

    private record LineInputs(int overtimeDays, boolean kpiAchieved, BigDecimal penaltyVnd, String penaltyNote) {
    }
}
