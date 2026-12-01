package fu.se184491.loadmaster_be.controller.trip;

import fu.se184491.loadmaster_be.config.security.WebSecurityConfig;
import fu.se184491.loadmaster_be.constant.driver.ProofFileKind;
import fu.se184491.loadmaster_be.dto.response.driver.DeliveryProofResponse;
import fu.se184491.loadmaster_be.service.driver.proof.DeliveryProofService;
import fu.se184491.loadmaster_be.service.driver.proof.DeliveryProofStore;
import fu.se184491.loadmaster_be.service.optimization.OptimizationAccess;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TripProofController.class)
@Import(WebSecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class TripProofControllerTest {

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

    @Autowired private MockMvc mockMvc;
    @MockitoBean private OptimizationAccess optimizationAccess;
    @MockitoBean private DeliveryProofService proofs;
    @MockitoBean private JwtAuthenticationConverter jwtAuthenticationConverter;

    @Test
    @WithMockUser(roles = "DISPATCHER")
    void officeListsTheProofsOfATrip() throws Exception {
        when(proofs.ofTrip("TRIP-10")).thenReturn(List.of(new DeliveryProofResponse(30L, 1, "Biên Hoà", "Chị Lan", "Tài xế A",
                Instant.parse("2026-12-01T03:00:00Z"),
                List.of(new DeliveryProofResponse.FileInfo(5L, ProofFileKind.PHOTO, "image/jpeg", 99)))));

        mockMvc.perform(get("/api/trips/TRIP-10/proofs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].recipientName").value("Chị Lan"))
                .andExpect(jsonPath("$.data[0].files[0].kind").value("PHOTO"));
    }

    @Test
    @WithMockUser(roles = "MANAGER")
    void fileIsServedInlineWithoutSniffingAndOnlyForThisBrowser() throws Exception {
        when(proofs.file("10", 5L)).thenReturn(new DeliveryProofStore.FileContent("image/jpeg", JPEG));

        mockMvc.perform(get("/api/trips/10/proofs/files/5"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"))
                .andExpect(content().bytes(JPEG))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Disposition", "inline"))
                .andExpect(header().string("Cache-Control", "max-age=3600, private"));
    }

    @Test
    @WithMockUser(roles = "WAREHOUSE_WORKER")
    void otherRolesAreRefused() throws Exception {
        mockMvc.perform(get("/api/trips/10/proofs")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/trips/10/proofs/files/5")).andExpect(status().isForbidden());
    }
}
