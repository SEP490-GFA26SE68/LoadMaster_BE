package fu.se184491.loadmaster_be.controller.company;

import fu.se184491.loadmaster_be.dto.request.payroll.DispatcherPayrollPenaltyRequest;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.payroll.DispatcherPayrollService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CompanyDispatcherPayrollControllerTest {

    @Test
    void canCreateDispatcherPayrollRateForNextMonth() throws Exception {
        DispatcherPayrollService service = mock(DispatcherPayrollService.class);
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(10L);
        String nextMonth = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))
                .plusMonths(1).withDayOfMonth(1).toString();

        MockMvcBuilders.standaloneSetup(new CompanyDispatcherPayrollController(service, currentUser)).build()
                .perform(put("/api/company/dispatcher-payroll/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + nextMonth
                                + "\",\"baseSalaryVnd\":10000000,\"overtimeVndPerHour\":50000,\"overtimeHoursPerDay\":2,\"overtimeDaysPerMonth\":4,\"kpiAmountVnd\":500000}"))
                .andExpect(status().isOk());
    }

    @Test
    void companyManagerCanSetNextMonthBaseSalaryForOneDispatcher() throws Exception {
        DispatcherPayrollService service = mock(DispatcherPayrollService.class);
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(10L);
        String nextMonth = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"))
                .plusMonths(1).withDayOfMonth(1).toString();

        MockMvcBuilders.standaloneSetup(new CompanyDispatcherPayrollController(service, currentUser)).build()
                .perform(put("/api/company/dispatcher-payroll/dispatchers/31/base-salary")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + nextMonth + "\",\"baseSalaryVnd\":9000000}"))
                .andExpect(status().isOk());
    }

    @Test
    void canUpdateDraftOvertimeDaysAndKpi() throws Exception {
        DispatcherPayrollService service = mock(DispatcherPayrollService.class);
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(10L);

        MockMvcBuilders.standaloneSetup(new CompanyDispatcherPayrollController(service, currentUser)).build()
                .perform(put("/api/company/dispatcher-payroll/periods/2026-11/dispatchers/31")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"overtimeDays\":3,\"kpiAmountVnd\":1500000}"))
                .andExpect(status().isOk());
    }

    private static org.springframework.test.web.servlet.ResultActions putPenalty(
            DispatcherPayrollService service, String body) throws Exception {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(10L);
        return MockMvcBuilders.standaloneSetup(new CompanyDispatcherPayrollController(service, currentUser)).build()
                .perform(put("/api/company/dispatcher-payroll/periods/2026-11/dispatchers/31/penalty")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body));
    }

    @Test
    void managerSetsADispatchersPenaltyForThatMonthOfTheirOwnCompany() throws Exception {
        DispatcherPayrollService service = mock(DispatcherPayrollService.class);
        putPenalty(service, "{\"penaltyVnd\":50000,\"note\":\"Đi muộn\"}").andExpect(status().isOk());
        verify(service).setDispatcherPenalty(10L, "2026-11", 31L,
                new DispatcherPayrollPenaltyRequest(new BigDecimal("50000"), "Đi muộn"));
    }

    @Test
    void rejectsANegativePenalty() throws Exception {
        DispatcherPayrollService service = mock(DispatcherPayrollService.class);
        putPenalty(service, "{\"penaltyVnd\":-1,\"note\":\"x\"}").andExpect(status().isBadRequest());
        verify(service, never()).setDispatcherPenalty(eq(10L), eq("2026-11"), eq(31L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void rejectsAPenaltyWithFractionsOfADong() throws Exception {
        putPenalty(mock(DispatcherPayrollService.class), "{\"penaltyVnd\":100.5,\"note\":\"x\"}")
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAReasonLongerThanTwoHundredCharacters() throws Exception {
        putPenalty(mock(DispatcherPayrollService.class), "{\"penaltyVnd\":1000,\"note\":\"" + "a".repeat(201) + "\"}")
                .andExpect(status().isBadRequest());
    }
}
