package fu.se184491.loadmaster_be.controller.company;

import fu.se184491.loadmaster_be.client.ApiboxClient;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.response.company.WarehouseRegionResponse;
import fu.se184491.loadmaster_be.entity.payroll.RegionalRate;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.payroll.RegionalRateRepository;
import fu.se184491.loadmaster_be.service.payroll.MinimumWageFixture;
import fu.se184491.loadmaster_be.service.company.Impl.CompanyWarehouseServiceImpl;
import fu.se184491.loadmaster_be.service.payroll.MinimumWageSyncService;
import fu.se184491.loadmaster_be.service.payroll.RegionalDraftService;
import fu.se184491.loadmaster_be.service.payroll.impl.RegionalRateServiceImpl;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RegionalManagementControllerTest {
    @Test void previewValidatesAddressAndDoesNotWriteWarehouse() throws Exception {
        var current = mock(CurrentUserService.class);
        var warehouses = mock(CompanyWarehouseRepository.class);
        var client = mock(ApiboxClient.class);
        when(current.getCurrentCompanyId()).thenReturn(7L);
        when(client.lookupWageAt(new BigDecimal("12.24"), new BigDecimal("109.19"), java.time.LocalDate.now(VietnamTime.ZONE).toString()))
                .thenReturn(new WarehouseRegionResponse(Region.II, 5080000, "2027-01-01", "Nha Trang"));
        var service = new CompanyWarehouseServiceImpl(warehouses, mock(CompanyRepository.class), current, client);
        var mvc = MockMvcBuilders.standaloneSetup(new CompanyWarehouseController(service)).build();
        var path = "/api/company-warehouses/region-lookup";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"latitude\":12.24}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(client);
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":12.24,\"longitude\":109.19}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.region").value("II"))
                .andExpect(jsonPath("$.data.monthly").value(5080000));
        verifyNoInteractions(warehouses);
    }

    @Test void regionalRateRoundTripUsesCompanyFromCurrentUser() throws Exception {
        var current = mock(CurrentUserService.class);
        when(current.getCurrentCompanyId()).thenReturn(7L);
        var repo = mock(RegionalRateRepository.class);
        var mvc = MockMvcBuilders.standaloneSetup(
                new RegionalRateController(new RegionalRateServiceImpl(repo, MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class)),
                        current, mock(MinimumWageSyncService.class))).build();
        var date = LocalDate.of(Math.max(2028, LocalDate.now().getYear() + 1), 1, 1);
        String base = "/api/company/regional-payroll";
        when(repo.save(any())).thenAnswer(call -> {
            var row = call.getArgument(0, RegionalRate.class);
            when(repo.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                    7L, Region.II, date)).thenReturn(Optional.of(row));
            return row;
        });
        mvc.perform(put(base + "/II").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + date + "\",\"monthly\":6500000}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(6500000));
        mvc.perform(get(base + "/settings").param("month", date.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[1].region").value("II"))
                .andExpect(jsonPath("$.data[1].minimumMonthly").value(5080000))
                .andExpect(jsonPath("$.data[1].monthly").value(6500000))
                .andExpect(jsonPath("$.data[1].effectiveFrom").value(date.toString()));
        mvc.perform(delete(base + "/II").param("effectiveFrom", date.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        verify(repo).delete(argThat(r -> r.getCompanyId() == 7L && r.getRegion() == Region.II));
    }
}
