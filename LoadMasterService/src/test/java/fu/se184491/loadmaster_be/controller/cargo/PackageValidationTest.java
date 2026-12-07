package fu.se184491.loadmaster_be.controller.cargo;

import fu.se184491.loadmaster_be.exception.GlobalExceptionHandler;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.cargo.PackageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.stream.Stream;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Transport/Bean Validation only. Authorization remains covered by the existing security tests. */
class PackageValidationTest {
    private MockMvc mvc;
    private PackageService service;
    static Stream<Object[]> invalidLevels() {
        return Stream.of("POST", "BATCH", "PUT").flatMap(endpoint ->
            Stream.of("fragilityLevel", "priority").flatMap(field ->
                Stream.of("-1", "6", "2222", "1.5", "true", "2147483648").map(value -> new Object[]{endpoint, field, value})));
    }
    static Stream<Object[]> validLevels() {
        return Stream.of("POST", "BATCH", "PUT").flatMap(endpoint ->
            Stream.of("0", "1", "5", "null").map(value -> new Object[]{endpoint, value}));
    }
    @BeforeEach void setup() {
        service = mock(PackageService.class);
        CurrentUserService user = mock(CurrentUserService.class);
        when(user.getCurrentCompanyId()).thenReturn(1L);
        mvc = MockMvcBuilders.standaloneSetup(new PackageController(service, user))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    private MockHttpServletRequestBuilder request(String endpoint, String extra) {
        var req = switch(endpoint) { case "PUT" -> put("/api/packages/1"); case "BATCH" -> post("/api/packages/batch"); default -> post("/api/packages"); };
        return req.contentType(MediaType.APPLICATION_JSON).content("""
            {"packageCode":"BOX-1","deliveryRequirementId":1,"quantity":1,"actualLength":1,"actualWidth":1,
             "actualHeight":1,"actualWeightKg":1,"handlingClass":"STANDARD","destination":"Test"%s}
            """.formatted(extra));
    }
    @ParameterizedTest @MethodSource("invalidLevels")
    void rejectInvalidLevelsOnEveryEndpoint(String endpoint, String field, String value) throws Exception {
        mvc.perform(request(endpoint, ",\""+field+"\":"+value)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(field.equals("priority") ? "IMPORT_INVALID_PRIORITY" : "IMPORT_INVALID_FRAGILITY_LEVEL"));
        verifyNoInteractions(service);
    }
    @ParameterizedTest @MethodSource("validLevels")
    void acceptBoundariesAndNull(String endpoint, String value) throws Exception {
        if (endpoint.equals("BATCH")) when(service.createPackages(anyLong(), any())).thenReturn(java.util.List.of());
        mvc.perform(request(endpoint, ",\"priority\":"+value+",\"fragilityLevel\":"+value)).andExpect(status().is2xxSuccessful());
        switch(endpoint) {
            case "PUT" -> verify(service).updatePackage(eq(1L),eq(1L),any());
            case "BATCH" -> verify(service).createPackages(eq(1L),any());
            default -> verify(service).createPackage(eq(1L),any());
        }
    }
    @Test void codeTooLongHasSpecificCode() throws Exception {
        mvc.perform(request("BATCH", ",\"packageCode\":\""+"X".repeat(101)+"\""))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PACKAGE_CODE_TOO_LONG"));
        verifyNoInteractions(service);
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"9","LWH,2","0,","[]","upright"})
    void rejectInvalidOrientation(String value) throws Exception {
        mvc.perform(request("POST", ",\"orientation\":\""+value+"\""))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IMPORT_INVALID_ORIENTATION"));
        verifyNoInteractions(service);
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"0,2","LWH,WLH"," lwh, wlH ",""})
    void acceptCurrentAndLegacyOrientation(String value) throws Exception {
        mvc.perform(request("POST", ",\"orientation\":\""+value+"\""))
            .andExpect(status().isCreated());
        verify(service).createPackage(eq(1L),any());
    }
    @Test void validationCarriesSafeFieldMetadata() throws Exception {
        mvc.perform(request("POST", ",\"actualWeightKg\":0"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.field").value("actualWeightKg"))
            .andExpect(jsonPath("$.errors.validation").value("Positive"));
        verifyNoInteractions(service);
    }

}
