package fu.se184491.loadmaster_be.config.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore.Claim;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DriverReplayFilterTest {

    private static final String KEY = "0b7c9d3e-5a51-4e4b-8f0d-1c2b3a4d5e6f";
    private static final String URI = "/api/driver/stops/30/complete";
    private static final String PATH = "POST " + URI;
    private static final Claim.Mine MINE = new Claim.Mine(Instant.parse("2026-12-01T03:00:00Z"));

    @Mock private DriverRequestKeyStore store;
    private DriverReplayFilter filter;
    private final AtomicInteger runs = new AtomicInteger();

    @BeforeEach
    void setUp() {
        filter = new DriverReplayFilter(store, new ObjectMapper());
        lenient().when(store.available()).thenReturn(true);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(new Jwt("token-value", Instant.now(),
                Instant.now().plusSeconds(3600), Map.of("alg", "none"), Map.of("sub", "kc-user-1"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest request(String method, String uri, String key) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        if (key != null) {
            request.addHeader("Idempotency-Key", key);
        }
        return request;
    }

    private FilterChain answering(int status, String body) {
        return (request, response) -> {
            runs.incrementAndGet();
            ((jakarta.servlet.http.HttpServletResponse) response).setStatus(status);
            response.setContentType("application/json;charset=UTF-8");
            response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        };
    }

    private MockHttpServletResponse run(MockHttpServletRequest request, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void firstTimeRunsTheCommandAndKeepsItsAnswer() throws Exception {
        when(store.claim("kc-user-1", KEY, PATH)).thenReturn(MINE);

        MockHttpServletResponse response = run(request("POST", URI, KEY), answering(200, "{\"message\":\"Đã xong\"}"));

        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo("{\"message\":\"Đã xong\"}");
        assertThat(response.getHeader("Idempotency-Replayed")).isNull();
        verify(store).complete("kc-user-1", KEY, MINE, 200, "{\"message\":\"Đã xong\"}");
    }

    @Test
    void aRepeatGetsTheSameAnswerWithoutRunningAgain() throws Exception {
        when(store.claim("kc-user-1", KEY, PATH)).thenReturn(new Claim.Done(200, "{\"message\":\"Đã xong\"}"));

        MockHttpServletResponse response = run(request("POST", URI, KEY), answering(200, "{}"));

        assertThat(runs).hasValue(0);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo("{\"message\":\"Đã xong\"}");
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getHeader("Idempotency-Replayed")).isEqualTo("true");
    }

    @Test
    void aRefusedCommandIsNotRemembered() throws Exception {
        when(store.claim("kc-user-1", KEY, PATH)).thenReturn(MINE);

        MockHttpServletResponse response = run(request("POST", URI, KEY), answering(409, "{\"code\":\"MANUAL_CONFIRM_PENDING\"}"));

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("MANUAL_CONFIRM_PENDING");
        verify(store).release("kc-user-1", KEY, MINE);
        verify(store, never()).complete(any(), any(), any(), anyInt(), any());
    }

    @Test
    void aCommandThatThrowsFreesItsKey() {
        when(store.claim("kc-user-1", KEY, PATH)).thenReturn(MINE);

        assertThatThrownBy(() -> run(request("POST", URI, KEY), (request, response) -> {
            throw new ServletException("hỏng");
        })).isInstanceOf(ServletException.class);

        verify(store).release("kc-user-1", KEY, MINE);
    }

    @Test
    void aRunningCommandAndAReusedKeyAreConflicts() throws Exception {
        when(store.claim("kc-user-1", KEY, PATH)).thenReturn(new Claim.Busy());
        MockHttpServletResponse busy = run(request("POST", URI, KEY), answering(200, "{}"));
        assertThat(busy.getStatus()).isEqualTo(409);
        assertThat(busy.getContentAsString()).contains("REQUEST_IN_PROGRESS");

        when(store.claim("kc-user-1", KEY, PATH)).thenReturn(new Claim.Reused());
        MockHttpServletResponse reused = run(request("POST", URI, KEY), answering(200, "{}"));
        assertThat(reused.getStatus()).isEqualTo(409);
        assertThat(reused.getContentAsString()).contains("IDEMPOTENCY_KEY_REUSED");
        assertThat(runs).hasValue(0);
    }

    @Test
    void aKeyThatIsNotAKeyIsRefused() throws Exception {
        MockHttpServletResponse response = run(request("POST", URI, "a b"), answering(200, "{}"));
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("INVALID_INPUT");
        verifyNoInteractions(store);
    }

    @Test
    void otherRequestsPassUntouched() throws Exception {
        assertThat(run(request("POST", URI, null), answering(200, "a")).getContentAsString()).isEqualTo("a");
        assertThat(run(request("GET", "/api/driver/trips", KEY), answering(200, "b")).getContentAsString()).isEqualTo("b");
        assertThat(run(request("POST", "/api/warehouse/tasks/1/start", KEY), answering(200, "c")).getContentAsString()).isEqualTo("c");
        SecurityContextHolder.clearContext();
        assertThat(run(request("POST", URI, KEY), answering(403, "d")).getContentAsString()).isEqualTo("d");
        verify(store, never()).claim(any(), any(), any());
    }

    @Test
    void withoutItsTableOrWhenTheDatabaseFailsTheCommandStillRuns() throws Exception {
        when(store.available()).thenReturn(false);
        assertThat(run(request("POST", URI, KEY), answering(200, "a")).getContentAsString()).isEqualTo("a");

        when(store.available()).thenReturn(true);
        when(store.claim("kc-user-1", KEY, PATH)).thenThrow(new DataAccessResourceFailureException("mất kết nối"));
        assertThat(run(request("POST", URI, KEY), answering(200, "b")).getContentAsString()).isEqualTo("b");
    }

    @Test
    void aDoneCommandIsNeverReportedAsFailedBecauseItsRecordCouldNotBeSaved() throws Exception {
        when(store.claim("kc-user-1", KEY, PATH)).thenReturn(MINE);
        doThrow(new DataAccessResourceFailureException("mất kết nối")).when(store).complete(any(), any(), any(), anyInt(), any());

        MockHttpServletResponse response = run(request("POST", URI, KEY), answering(200, "xong"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).isEqualTo("xong");
    }
}
