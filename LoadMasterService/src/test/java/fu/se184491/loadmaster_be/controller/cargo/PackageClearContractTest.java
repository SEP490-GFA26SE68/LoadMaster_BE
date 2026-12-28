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
class PackageClearContractTest {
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

    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"POST","BATCH","PUT"})
    void rejectsInvalidClearContractBeforeService(String endpoint) throws Exception {
        for (String extra : java.util.List.of(
            ",\"clearFields\":[\"companyId\"]", ",\"clearFields\":[\"unknown\"]",
            ",\"clearFields\":[null]", ",\"clearFields\":[\"stackable\",\"stackable\"]",
            ",\"clearFields\":[\"stackable\"],\"stackable\":false",
            ",\"clearFields\":[\"maxTopLoadKg\"],\"maxTopLoadKg\":0",
            ",\"clearFields\":[\"packagingKind\"],\"packagingKind\":\"PALLET\"",
            ",\"clearFields\":\"stackable\"", ",\"clearFields\":[1]",
            ",\"clearFields\":[{}]")) {
            mvc.perform(request(endpoint,extra)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"POST","BATCH","PUT"})
    void acceptsNullLegacyAndExplicitClear(String endpoint) throws Exception {
        if (endpoint.equals("BATCH")) when(service.createPackages(anyLong(),any())).thenReturn(java.util.List.of());
        for (String extra : java.util.List.of(
            "", ",\"clearFields\":null", ",\"clearFields\":[]",
            ",\"stackable\":null,\"maxTopLoadKg\":null",
            ",\"clearFields\":[\"orientation\",\"uprightOnly\",\"fragilityLevel\",\"stackable\",\"maxTopLoadKg\",\"topLoadCapacityKgM2\",\"maxLayers\",\"minSupportRatio\",\"priority\",\"mustLoad\",\"packingGroup\",\"packagingKind\"]")) {
            mvc.perform(request(endpoint,extra)).andExpect(status().is2xxSuccessful());
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods=false)
    @org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
    static class MethodSecurity {
        @org.springframework.context.annotation.Bean PackageService service() { return mock(PackageService.class); }
        @org.springframework.context.annotation.Bean CurrentUserService user() { return mock(CurrentUserService.class); }
        @org.springframework.context.annotation.Bean PackageController controller(PackageService service, CurrentUserService user) {
            return new PackageController(service,user);
        }
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"PACKAGE_MANAGE","ROLE_DISPATCHER","ROLE_DRIVER","ROLE_MANAGER","ROLE_COMPANY_ADMIN"})
    void clearUsesExistingMethodAuthorizationAndTrustedCompany(String authority) {
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext(MethodSecurity.class)) {
            var holder=org.springframework.security.core.context.SecurityContextHolder.getContext();
            holder.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                "synthetic-test",null,java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(authority))));
            var service=context.getBean(PackageService.class);
            var user=context.getBean(CurrentUserService.class);
            when(user.getCurrentCompanyId()).thenReturn(7L);
            var req=fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest.builder().clearFields(java.util.List.of("stackable")).build();
            var controller=context.getBean(PackageController.class);
            if (authority.equals("PACKAGE_MANAGE") || authority.equals("ROLE_DISPATCHER")) {
                controller.updatePackage(1L,req);
                verify(service).updatePackage(eq(7L),eq(1L),same(req));
            } else {
                org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> controller.updatePackage(1L,req));
                verifyNoInteractions(service,user);
            }
        } finally { org.springframework.security.core.context.SecurityContextHolder.clearContext(); }
    }
}
