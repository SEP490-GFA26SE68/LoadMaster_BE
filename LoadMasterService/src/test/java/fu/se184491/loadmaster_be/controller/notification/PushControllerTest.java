package fu.se184491.loadmaster_be.controller.notification;

import fu.se184491.loadmaster_be.config.security.WebSecurityConfig;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore;
import fu.se184491.loadmaster_be.service.notification.push.PushTokenService;
import fu.se184491.loadmaster_be.service.optimization.OptimizationAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PushController.class)
@Import(WebSecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class PushControllerTest {

    private static final String PHONE = "ExponentPushToken[aaaaaaaaaaaaaaaaaaaaaa]";

    @Autowired private MockMvc mockMvc;
    @MockitoBean private OptimizationAccess optimizationAccess;
    @MockitoBean private DriverRequestKeyStore requestKeys;
    @MockitoBean private PushTokenService pushTokens;
    @MockitoBean private JwtAuthenticationConverter jwtAuthenticationConverter;

    private static String body(String token, String platform, String locale) {
        return "{\"token\":\"" + token + "\",\"platform\":\"" + platform + "\",\"locale\":\"" + locale + "\"}";
    }

    @Test
    @WithMockUser(roles = "DRIVER")
    void saysWhetherPushIsOn() throws Exception {
        when(pushTokens.enabled()).thenReturn(true);

        mockMvc.perform(get("/api/notifications/push"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true));
    }

    @Test
    @WithMockUser(roles = "WAREHOUSE_WORKER")
    void registersAndRevokesAPhone() throws Exception {
        mockMvc.perform(post("/api/notifications/push-tokens").contentType(MediaType.APPLICATION_JSON)
                        .content(body(PHONE, "ANDROID", "vi"))).andExpect(status().isOk());
        verify(pushTokens).register(PHONE, "ANDROID", "vi");

        mockMvc.perform(post("/api/notifications/push-tokens/revoke").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + PHONE + "\"}")).andExpect(status().isOk());
        verify(pushTokens).revoke(PHONE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc", "ExponentPushToken[]", "ExponentPushToken[aa bb cc dd ee ff]", "https://evil.example/ExponentPushToken[aaaaaaaaaaaaaaaaaaaaaa]"})
    @WithMockUser(roles = "DRIVER")
    void onlyExpoTokensAreAccepted(String token) throws Exception {
        mockMvc.perform(post("/api/notifications/push-tokens").contentType(MediaType.APPLICATION_JSON)
                        .content(body(token, "ANDROID", "vi"))).andExpect(status().isBadRequest());
        verify(pushTokens, never()).register(any(), any(), any());
    }

    @Test
    @WithMockUser(roles = "DRIVER")
    void unknownPlatformsAndLanguagesAreRefused() throws Exception {
        mockMvc.perform(post("/api/notifications/push-tokens").contentType(MediaType.APPLICATION_JSON)
                        .content(body(PHONE, "SYMBIAN", "vi"))).andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/notifications/push-tokens").contentType(MediaType.APPLICATION_JSON)
                        .content(body(PHONE, "IOS", "fr"))).andExpect(status().isBadRequest());
    }
}
