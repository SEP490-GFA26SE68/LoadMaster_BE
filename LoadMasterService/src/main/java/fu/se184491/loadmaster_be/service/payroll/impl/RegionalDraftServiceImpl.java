package fu.se184491.loadmaster_be.service.payroll.impl;

import fu.se184491.loadmaster_be.constant.payroll.PayrollPeriodStatus;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.payroll.DispatcherPayrollPeriodRepository;
import fu.se184491.loadmaster_be.repository.payroll.PayrollPeriodRepository;
import fu.se184491.loadmaster_be.repository.payroll.WarehousePayrollPeriodRepository;
import fu.se184491.loadmaster_be.service.payroll.DispatcherPayrollService;
import fu.se184491.loadmaster_be.service.payroll.DriverPayrollService;
import fu.se184491.loadmaster_be.service.payroll.RegionalDraftService;
import fu.se184491.loadmaster_be.service.payroll.WarehousePayrollService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.function.Predicate;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class RegionalDraftServiceImpl implements RegionalDraftService {
    private final CompanyRepository companies;
    private final PayrollPeriodRepository drivers;
    private final DispatcherPayrollPeriodRepository dispatchers;
    private final WarehousePayrollPeriodRepository workers;
    // Payroll calculators also read regional rates. Resolve them only after the change is saved.
    private final ObjectProvider<DriverPayrollService> driverPayroll;
    private final ObjectProvider<DispatcherPayrollService> dispatcherPayroll;
    private final ObjectProvider<WarehousePayrollService> warehousePayroll;

    @Override
    public void lockCompany(Long companyId) {
        companies.findByIdForPayrollUpdate(companyId)
                .orElseThrow(() -> new AppException(ErrorCode.COMPANY_NOT_FOUND));
    }

    @Override
    public void refresh(Long companyId, LocalDate from, LocalDate until) {
        Predicate<LocalDate> affected = date -> !date.isBefore(from) && (until == null || date.isBefore(until));
        drivers.findByCompanyIdAndStatus(companyId, PayrollPeriodStatus.DRAFT).stream()
                .map(p -> p.getPeriodStart()).filter(affected)
                .forEach(date -> driverPayroll.getObject().calculatePeriod(companyId, YearMonth.from(date).toString()));
        dispatchers.findByCompanyIdAndStatus(companyId, PayrollPeriodStatus.DRAFT).stream()
                .map(p -> p.getPeriodStart()).filter(affected)
                .forEach(date -> dispatcherPayroll.getObject().calculatePeriod(companyId, YearMonth.from(date).toString()));
        workers.findByCompanyIdAndStatus(companyId, PayrollPeriodStatus.DRAFT).stream()
                .map(p -> p.getPeriodStart()).filter(affected)
                .forEach(date -> warehousePayroll.getObject().calculatePeriod(companyId, YearMonth.from(date).toString()));
    }
}
