package fu.se184491.loadmaster_be.client;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class KeycloakPasswordVerifierTest {

    private static final String TOKEN_URL =
            "http://keycloak.test/realms/loadmaster/protocol/openid-connect/token";
    private static final String LOGOUT_URL =
            "http://keycloak.test/realms/loadmaster/protocol/openid-connect/logout";

    private MockRestServiceServer server;
    private KeycloakPasswordVerifier verifier;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://keycloak.test");
        server = MockRestServiceServer.bindTo(builder).build();
        verifier = new KeycloakPasswordVerifier(builder.build(), "loadmaster-web");
    }

    @Test
    @DisplayName("Mật khẩu đúng: trả true và đóng ngay phiên Keycloak vừa mở để kiểm")
    void correctPassword_closesTheSessionItOpened() {
        expectTokenRequest().andRespond(withSuccess(
                "{\"access_token\":\"a\",\"refresh_token\":\"refresh-1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(LOGOUT_URL))
                .andExpect(method(POST))
                .andExpect(content().formData(form(Map.of(
                        "client_id", "loadmaster-web",
                        "refresh_token", "refresh-1"))))
                .andRespond(withNoContent());

        assertTrue(verifier.matches("tai.xe+1@test.vn", "Mat&Khau=1"));
        server.verify();
    }

    @Test
    @DisplayName("Đóng phiên lỗi thì mật khẩu vẫn là đúng")
    void logoutFailure_doesNotChangeTheAnswer() {
        expectTokenRequest().andRespond(withSuccess(
                "{\"access_token\":\"a\",\"refresh_token\":\"refresh-1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(LOGOUT_URL)).andRespond(withServerError());

        assertTrue(verifier.matches("tai.xe+1@test.vn", "Mat&Khau=1"));
        server.verify();
    }

    @Test
    @DisplayName("Keycloak nói sai mật khẩu (invalid_grant): trả false")
    void wrongPassword_returnsFalse() {
        expectTokenRequest().andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"invalid_grant\",\"error_description\":\"Invalid user credentials\"}"));

        assertFalse(verifier.matches("tai.xe+1@test.vn", "Mat&Khau=1"));
    }

    @Test
    @DisplayName("Tài khoản còn việc phải làm: Keycloak chỉ nói vậy sau khi mật khẩu đã đúng")
    void accountNotFullySetUp_meansThePasswordMatched() {
        expectTokenRequest().andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"invalid_grant\",\"error_description\":\"Account is not fully set up\"}"));

        assertTrue(verifier.matches("tai.xe+1@test.vn", "Mat&Khau=1"));
    }

    @Test
    @DisplayName("Client chưa bật direct grants: ném lỗi, không coi là sai mật khẩu")
    void clientNotAllowed_isNotAWrongPassword() {
        expectTokenRequest().andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"unauthorized_client\",\"error_description\":\"Client not allowed\"}"));

        assertThrows(IllegalStateException.class, () -> verifier.matches("tai.xe+1@test.vn", "Mat&Khau=1"));
    }

    @Test
    @DisplayName("Keycloak lỗi: ném lỗi, không coi là sai mật khẩu")
    void keycloakDown_isNotAWrongPassword() {
        expectTokenRequest().andRespond(withServerError());

        assertThrows(IllegalStateException.class, () -> verifier.matches("tai.xe+1@test.vn", "Mat&Khau=1"));
    }

    private ResponseActions expectTokenRequest() {
        return server.expect(requestTo(TOKEN_URL))
                .andExpect(method(POST))
                .andExpect(content().formData(form(Map.of(
                        "grant_type", "password",
                        "client_id", "loadmaster-web",
                        "username", "tai.xe+1@test.vn",
                        "password", "Mat&Khau=1"))));
    }

    private static MultiValueMap<String, String> form(Map<String, String> fields) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        fields.forEach(form::add);
        return form;
    }
}
