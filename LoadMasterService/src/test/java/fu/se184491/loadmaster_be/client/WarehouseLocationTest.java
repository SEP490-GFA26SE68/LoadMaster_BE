package fu.se184491.loadmaster_be.client;

import fu.se184491.loadmaster_be.controller.company.CompanyWarehouseController;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.service.company.Impl.CompanyWarehouseServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WarehouseLocationTest {
    private static final String BASE = "/api/company-warehouses";
    private static final String POINT = """
            {"latitude":12.24,"longitude":109.19}
            """;
    private static final String WAREHOUSE = """
            {"warehouseName":"NT","address":"Nha Trang","latitude":12.24,"longitude":109.19}
            """;
    private static final String GEO = "https://apibox.io.vn/v1/vn-geo?lat=12.24&lng=109.19&max_distance=0";
    private final RestTemplate http = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.createServer(http);
    private final CompanyWarehouseRepository warehouses = mock(CompanyWarehouseRepository.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final Company company = Company.builder().id(7L).build();

    private MockMvc mvc() {
        var current = mock(CurrentUserService.class);
        when(current.getCurrentCompanyId()).thenReturn(7L);
        when(companies.findById(7L)).thenReturn(Optional.of(company));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "mock");
        var service = new CompanyWarehouseServiceImpl(warehouses, companies, current, client);
        return MockMvcBuilders.standaloneSetup(new CompanyWarehouseController(service)).build();
    }

    @Test void coordinatesAloneResolvePreviewCreateAndEditWithoutRepeatingProviderRequests() throws Exception {
        var mvc = mvc();
        // Tra vùng theo ngày hôm nay (giờ Việt Nam), không còn cố định 2027-01-01.
        String today = LocalDate.now(VietnamTime.ZONE).toString();
        server.expect(requestTo(GEO)).andRespond(withSuccess("""
                {"found":true,"inside":true,"approximate":true,
                 "province":{"code":"56","full_name":"Tỉnh Khánh Hòa"},
                 "ward":{"code":"22366","full_name":"Phường Nha Trang"}}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?province=56&ward=22366&date=" + today))
                .andRespond(withSuccess("""
                        {"date":"%s","effective_from":"2027-01-01",
                         "results":[{"region":"II","monthly":5080000,"ward_code":"22366"}]}
                        """.formatted(today), MediaType.APPLICATION_JSON));
        mvc.perform(post(BASE + "/region-lookup").contentType(MediaType.APPLICATION_JSON).content(POINT))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.region").value("II"))
                .andExpect(jsonPath("$.data.monthly").value(5080000))
                .andExpect(jsonPath("$.data.locality").value("Phường Nha Trang, Tỉnh Khánh Hòa"));
        verifyNoInteractions(warehouses);
        when(warehouses.save(any(CompanyWarehouse.class))).thenAnswer(i -> i.getArgument(0));
        mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(WAREHOUSE))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.region").value("II"));
        var legacy = CompanyWarehouse.builder().id(8L).company(company).build();
        when(warehouses.findByIdAndCompanyId(8L, 7L)).thenReturn(Optional.of(legacy));
        mvc.perform(put(BASE + "/8").contentType(MediaType.APPLICATION_JSON).content(WAREHOUSE))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.region").value("II"));
        server.verify();
    }

    @Test void rejectsInvalidCoordinatesBeforeCallingTheProvider() throws Exception {
        var mvc = mvc();
        for (String json : new String[]{"{}", "{\"latitude\":12}", "{\"latitude\":91,\"longitude\":109}"}) {
            mvc.perform(post(BASE + "/region-lookup").contentType(MediaType.APPLICATION_JSON).content(json))
                    .andExpect(status().isBadRequest());
        }
        server.verify();
    }

    @Test void nearestWardOutsideBoundaryAndUnknownCoordinatesCannotBeSaved() {
        var mvc = mvc();
        for (String flags : new String[]{"\"found\":true,\"inside\":false", "\"found\":false"}) {
            server.expect(requestTo(GEO)).andRespond(withSuccess("{" + flags
                    + ",\"province\":{\"code\":\"56\"},\"ward\":{\"code\":\"22366\"}}", MediaType.APPLICATION_JSON));
        }
        for (int i = 0; i < 2; i++) {
            var failure = assertThrows(jakarta.servlet.ServletException.class, () ->
                    mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(WAREHOUSE)));
            assertInstanceOf(AppException.class, failure.getCause());
        }
        verify(warehouses, never()).save(any());
        server.verify();
    }
}
