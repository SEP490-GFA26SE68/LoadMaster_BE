package fu.se184491.loadmaster_be.controller.driver;

import fu.se184491.loadmaster_be.config.security.WebSecurityConfig;
import fu.se184491.loadmaster_be.dto.response.driver.DeliveryProofResponse;
import fu.se184491.loadmaster_be.service.driver.proof.DeliveryProofService;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore;
import fu.se184491.loadmaster_be.service.optimization.OptimizationAccess;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({DriverProofController.class, DriverCapabilitiesController.class})
@Import(WebSecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class DriverProofControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockitoBean private OptimizationAccess optimizationAccess;
    @MockitoBean private DeliveryProofService proofs;
    @MockitoBean private DriverRequestKeyStore requestKeys;
    @MockitoBean private JwtAuthenticationConverter jwtAuthenticationConverter;

    private static final DeliveryProofResponse SAVED = new DeliveryProofResponse(30L, 1, "Biên Hoà", "Chị Lan", "Tài xế A",
            Instant.parse("2026-12-01T03:00:00Z"), List.of());

    @Test
    @WithMockUser(roles = "DRIVER")
    void driverSendsPhotosAndSignatureInOneRequest() throws Exception {
        when(proofs.save(eq(30L), eq("Chị Lan"), argThat(photos -> photos != null && photos.size() == 2), any())).thenReturn(SAVED);

        mockMvc.perform(multipart("/api/driver/stops/30/proof")
                        .file(new MockMultipartFile("photos", "1.jpg", "image/jpeg", new byte[]{1}))
                        .file(new MockMultipartFile("photos", "2.jpg", "image/jpeg", new byte[]{2}))
                        .file(new MockMultipartFile("signature", "ky.png", "image/png", new byte[]{3}))
                        .param("recipientName", "Chị Lan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stopId").value(30))
                .andExpect(jsonPath("$.data.capturedAt").value("2026-12-01T03:00:00Z"));
    }

    @Test
    @WithMockUser(roles = "DRIVER")
    void signatureAloneIsEnough() throws Exception {
        when(proofs.save(eq(30L), isNull(), isNull(), any())).thenReturn(SAVED);

        mockMvc.perform(multipart("/api/driver/stops/30/proof")
                        .file(new MockMultipartFile("signature", "ky.png", "image/png", new byte[]{3})))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "DISPATCHER")
    void onlyDriversSendProof() throws Exception {
        mockMvc.perform(multipart("/api/driver/stops/30/proof")
                        .file(new MockMultipartFile("signature", "ky.png", "image/png", new byte[]{3})))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "DRIVER")
    void capabilitiesSayWhatThisServerOffers() throws Exception {
        when(proofs.available()).thenReturn(true);
        when(requestKeys.available()).thenReturn(false);

        mockMvc.perform(get("/api/driver/capabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveryProof").value(true))
                .andExpect(jsonPath("$.data.offlineReplay").value(false));
    }
}
