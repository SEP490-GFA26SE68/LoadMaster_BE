package fu.se184491.loadmaster_be.controller.company;

import fu.se184491.loadmaster_be.dto.request.payroll.WarehousePayrollLineRequest;
import fu.se184491.loadmaster_be.dto.request.payroll.WarehousePayrollPenaltyRequest;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.payroll.WarehousePayrollService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CompanyWarehousePayrollControllerTest {

    @Test
    void canUpdateDraftKpi() throws Exception {
        WarehousePayrollService service = mock(WarehousePayrollService.class);
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(10L);

        MockMvcBuilders.standaloneSetup(new CompanyWarehousePayrollController(service, currentUser)).build()
                .perform(put("/api/company/warehouse-payroll/periods/2026-10/workers/31")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kpiAchieved\":true}"))
                .andExpect(status().isOk());

        verify(service).updateLine(10L, "2026-10", 31L, new WarehousePayrollLineRequest(true));
    }

    private static org.springframework.test.web.servlet.ResultActions putPenalty(
            WarehousePayrollService service, String body) throws Exception {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(10L);
        return MockMvcBuilders.standaloneSetup(new CompanyWarehousePayrollController(service, currentUser)).build()
                .perform(put("/api/company/warehouse-payroll/periods/2026-10/workers/31/penalty")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body));
    }

    @Test
    void managerSetsAWorkersPenaltyForThatMonthOfTheirOwnCompany() throws Exception {
        WarehousePayrollService service = mock(WarehousePayrollService.class);
        putPenalty(service, "{\"penaltyVnd\":50000,\"note\":\"Làm rơi kiện\"}").andExpect(status().isOk());
        verify(service).setWarehousePenalty(10L, "2026-10", 31L,
                new WarehousePayrollPenaltyRequest(new BigDecimal("50000"), "Làm rơi kiện"));
    }

    @Test
    void rejectsANegativePenalty() throws Exception {
        WarehousePayrollService service = mock(WarehousePayrollService.class);
        putPenalty(service, "{\"penaltyVnd\":-1,\"note\":\"x\"}").andExpect(status().isBadRequest());
        verify(service, never()).setWarehousePenalty(eq(10L), eq("2026-10"), eq(31L), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void rejectsAPenaltyWithFractionsOfADong() throws Exception {
        putPenalty(mock(WarehousePayrollService.class), "{\"penaltyVnd\":100.5,\"note\":\"x\"}")
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAReasonLongerThanTwoHundredCharacters() throws Exception {
        putPenalty(mock(WarehousePayrollService.class), "{\"penaltyVnd\":1000,\"note\":\"" + "a".repeat(201) + "\"}")
                .andExpect(status().isBadRequest());
    }
}
