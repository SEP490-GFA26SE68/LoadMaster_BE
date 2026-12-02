package fu.se184491.loadmaster_be.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;

/**
 * Kiểm mật khẩu hiện tại của một người bằng password grant ở Keycloak, qua một client công khai đã bật Direct Access Grants
 * (mặc định là client mà web đăng nhập). Keycloak không có API quản trị nào so mật khẩu. Nhập sai ở đây cũng tính vào khoá
 * tạm của Keycloak như nhập sai lúc đăng nhập.
 */
@Component
@Slf4j
public class KeycloakPasswordVerifier {

    private static final String PROTOCOL_PATH = "/realms/{realm}/protocol/openid-connect/";
    private static final String REALM = "loadmaster";
    /** Keycloak chỉ trả câu này sau khi mật khẩu đã đúng: tài khoản còn việc phải làm, như mật khẩu tạm chưa đổi. */
    private static final String NOT_FULLY_SET_UP = "Account is not fully set up";
    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    private final RestClient keycloak;
    private final String clientId;

    public KeycloakPasswordVerifier(
            @Qualifier("keycloakAdminRestClient") RestClient keycloak,
            @Value("${KEYCLOAK_PASSWORD_CHECK_CLIENT_ID:loadmaster-web}") String clientId
    ) {
        this.keycloak = keycloak;
        this.clientId = clientId;
    }

    /**
     * @return true khi mật khẩu đúng, false khi Keycloak nói mật khẩu sai
     * @throws IllegalStateException khi không kiểm được (Keycloak lỗi, client chưa bật Direct Access Grants)
     */
    public boolean matches(String username, String password) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "password");
        form.add("client_id", clientId);
        form.add("username", username);
        form.add("password", password);
        try {
            closeSession(post("token", form));
            return true;
        } catch (HttpClientErrorException ex) {
            Map<String, Object> error = errorOf(ex);
            if (!"invalid_grant".equals(error.get("error"))) {
                throw new IllegalStateException("Keycloak refused the password check: " + ex.getStatusCode(), ex);
            }
            return NOT_FULLY_SET_UP.equals(error.get("error_description"));
        } catch (RestClientException ex) {
            throw new IllegalStateException("Keycloak did not answer the password check", ex);
        }
    }

    private Map<String, Object> post(String endpoint, MultiValueMap<String, String> form) {
        return keycloak.post()
                .uri(PROTOCOL_PATH + endpoint, REALM)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JSON);
    }

    /** Lần kiểm mở một phiên Keycloak thật: đóng lại ngay. Đóng không được thì phiên tự hết hạn, câu trả lời không đổi. */
    private void closeSession(Map<String, Object> tokens) {
        if (tokens == null || !(tokens.get("refresh_token") instanceof String refreshToken)) {
            return;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", clientId);
        form.add("refresh_token", refreshToken);
        try {
            post("logout", form);
        } catch (RestClientException ex) {
            log.warn("Không đóng được phiên Keycloak mở để kiểm mật khẩu: {}", ex.getMessage());
        }
    }

    private static Map<String, Object> errorOf(HttpClientErrorException ex) {
        try {
            Map<String, Object> body = ex.getResponseBodyAs(JSON);
            return body == null ? Map.of() : body;
        } catch (RuntimeException unreadable) {
            return Map.of();
        }
    }
}
