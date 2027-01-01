package fu.se184491.loadmaster_be.service.payroll;

import java.time.LocalDate;

public interface RegionalDraftService {
    void lockCompany(Long companyId);
    void refresh(Long companyId, LocalDate from, LocalDate until);
}
