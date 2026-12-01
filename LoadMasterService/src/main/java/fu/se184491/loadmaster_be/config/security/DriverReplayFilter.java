package fu.se184491.loadmaster_be.config.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore;
import fu.se184491.loadmaster_be.service.driver.replay.DriverRequestKeyStore.Claim;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Lệnh ghi của tài xế gửi lại sau khi mất mạng: cùng {@code Idempotency-Key}, cùng người, cùng đường dẫn thì chỉ chạy một lần;
 * lần sau nhận lại đúng câu trả lời đã lưu (kèm header {@code Idempotency-Replayed}). Chỉ lệnh thành công được nhớ: lệnh bị từ
 * chối chạy lại được.
 *
 * <p>Không có header, chưa có bảng (V65), hoặc DB hỏng lúc xin khoá thì lệnh chạy như cũ — lớp này không bao giờ làm hỏng việc
 * tài xế vốn làm được. Không phải {@code @Component}, cùng lý do với {@link FlaggedUserEnforcementFilter}.
 */
@Slf4j
@RequiredArgsConstructor
public class DriverReplayFilter extends OncePerRequestFilter {

    static final String KEY_HEADER = "Idempotency-Key";
    static final String REPLAYED_HEADER = "Idempotency-Replayed";
    private static final String DRIVER_PREFIX = "/api/driver/";
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final int MAX_PATH = 255;

    private final DriverRequestKeyStore store;
    private final ObjectMapper objectMapper;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !HttpMethod.POST.matches(request.getMethod())
                || request.getHeader(KEY_HEADER) == null
                || request.getRequestURI() == null
                || !request.getRequestURI().startsWith(DRIVER_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String subject = subject();
        if (subject == null) {
            chain.doFilter(request, response);
            return;
        }
        String key = request.getHeader(KEY_HEADER);
        String path = request.getMethod() + " " + request.getRequestURI();
        if (!KEY.matcher(key).matches() || path.length() > MAX_PATH) {
            refuse(response, ErrorCode.INVALID_INPUT);
            return;
        }
        Claim claim = claim(subject, key, path);
        switch (claim) {
            case null -> chain.doFilter(request, response);
            case Claim.Done done -> replay(response, done);
            case Claim.Busy busy -> refuse(response, ErrorCode.REQUEST_IN_PROGRESS);
            case Claim.Reused reused -> refuse(response, ErrorCode.IDEMPOTENCY_KEY_REUSED);
            case Claim.Mine mine -> run(request, response, chain, subject, key, mine);
        }
    }

    /** {@code null}: không bảo vệ được lượt này, lệnh chạy như không có khoá. */
    private Claim claim(String subject, String key, String path) {
        try {
            return store.available() ? store.claim(subject, key, path) : null;
        } catch (RuntimeException unavailable) {
            log.warn("Could not claim the idempotency key of {}: {}", path, unavailable.toString());
            return null;
        }
    }

    private void run(HttpServletRequest request, HttpServletResponse response, FilterChain chain, String subject, String key,
                     Claim.Mine mine) throws ServletException, IOException {
        ContentCachingResponseWrapper cached = new ContentCachingResponseWrapper(response);
        boolean answered = false;
        try {
            chain.doFilter(request, cached);
            answered = true;
        } finally {
            boolean succeeded = answered && cached.getStatus() >= 200 && cached.getStatus() < 300;
            settle(subject, key, mine, succeeded ? cached : null);
        }
        cached.copyBodyToResponse();
    }

    /** Ghi kết quả của khoá; hỏng thì chỉ ghi log — việc của tài xế đã xong hay đã bị từ chối, không đổi được nữa. */
    private void settle(String subject, String key, Claim.Mine mine, ContentCachingResponseWrapper success) {
        try {
            if (success == null) {
                store.release(subject, key, mine);
            } else {
                store.complete(subject, key, mine, success.getStatus(),
                        new String(success.getContentAsByteArray(), StandardCharsets.UTF_8));
            }
        } catch (RuntimeException unavailable) {
            log.warn("Could not settle an idempotency key: {}", unavailable.toString());
        }
    }

    private static void replay(HttpServletResponse response, Claim.Done done) throws IOException {
        response.setHeader(REPLAYED_HEADER, "true");
        write(response, done.status(), done.body());
    }

    private void refuse(HttpServletResponse response, ErrorCode code) throws IOException {
        write(response, code.getHttpStatus().value(),
                objectMapper.writeValueAsString(ApiResponse.error(code.name(), code.getMessage())));
    }

    private static void write(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(body);
    }

    private static String subject() {
        return SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken jwt
                ? jwt.getToken().getSubject()
                : null;
    }
}
