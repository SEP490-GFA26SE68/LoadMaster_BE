package fu.se184491.loadmaster_be.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class RestClientConfig {



    @Bean
    public RestClient optimizationRestClient(
            @Value("${optimization.service.base-url:http://localhost:8000}")
            String baseUrl
    ) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        JdkClientHttpRequestFactory requestFactory =
                new JdkClientHttpRequestFactory(httpClient);

        requestFactory.setReadTimeout(Duration.ofSeconds(60));

        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }



    /**
     * Gợi ý xe, lớp 2 (Review 3 giai đoạn 5): cùng dịch vụ tối ưu nhưng chờ tối đa 30 s (ngân sách xếp thử của
     * dịch vụ là 15 s, {@code R3_SUGGEST_BUDGET_SEC}, cộng phần dư) — quá thì gợi ý chỉ còn lớp 1, không bao giờ làm
     * hỏng màn lập chuyến.
     */
    @Bean
    public RestClient optimizationSuggestRestClient(
            @Value("${optimization.service.base-url:http://localhost:8000}") String baseUrl,
            @Value("${optimization.suggest.timeout-seconds:30}") long timeoutSeconds
    ) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(Math.min(10, timeoutSeconds)))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    public RestClient keycloakAdminRestClient(
            @Value("${KEYCLOAK_AUTH_URL:http://localhost:8180}") String keycloakUrl
    ) {
        return RestClient.builder()
                .baseUrl(keycloakUrl)
                .build();
    }

    @Bean
    public RestClient brevoRestClient() {
        return RestClient.builder()
                .baseUrl("https://api.brevo.com")
                .build();
    }

    /** Expo Push (thông báo đẩy của app di động). */
    @Bean
    public RestClient expoPushRestClient() {
        Duration timeout = Duration.ofSeconds(10);
        JdkClientHttpRequestFactory requestFactory =
                new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
        requestFactory.setReadTimeout(timeout);

        return RestClient.builder()
                .baseUrl("https://exp.host")
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    public RestClient goongRestClient(
            @Value("${goong.api.base-url}") String baseUrl,
            @Value("${goong.api.timeout-seconds}") long timeoutSeconds
    ) {
        Duration timeout = Duration.ofSeconds(timeoutSeconds);
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);

        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }
}
