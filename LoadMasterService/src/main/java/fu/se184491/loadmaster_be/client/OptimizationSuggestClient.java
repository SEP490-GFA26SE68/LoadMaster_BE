package fu.se184491.loadmaster_be.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.service.security.ServiceTokenProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Gợi ý xe, lớp 2 (Review 3 giai đoạn 5, {@code POST /api/v2/optimization/vehicle-suggestions} của OptimizeService): xếp
 * thử từng loại xe. Mọi lỗi (mạng, hết 30 s, 5xx, cờ tắt — 409 {@code PACKING_REVIEW3_DISABLED}, phản hồi lạ) đều thành
 * {@link Optional#empty()}: nơi gọi rơi về lớp 1, không bao giờ trả 5xx vì lớp 2.
 */
@Slf4j
@Component
public class OptimizationSuggestClient {

    public static final String PATH = "/api/v2/optimization/vehicle-suggestions";
    private static final Set<String> RESULTS = Set.of("FULL", "SHORT", "NOT_TRIED", "CANNOT_FIT");

    /** Một dòng của Python cho một xe: {@code result} FULL | SHORT | NOT_TRIED | CANNOT_FIT. */
    public record Row(long vehicleId, String result, Integer placed, Integer total) {
    }

    private final RestClient restClient;
    private final ServiceTokenProvider serviceTokenProvider;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OptimizationSuggestClient(@Qualifier("optimizationSuggestRestClient") RestClient restClient,
                                     ServiceTokenProvider serviceTokenProvider) {
        this.restClient = restClient;
        this.serviceTokenProvider = serviceTokenProvider;
    }

    /** {@code request}: {company_id, trip_id | requirement_ids, vehicle_ids, algorithm_name}. Rỗng khi không xếp thử được. */
    public Optional<List<Row>> suggest(Map<String, Object> request) {
        long started = System.nanoTime();
        try {
            String token = serviceTokenProvider.getOptimizationServiceToken();
            String body = restClient.post().uri(PATH)
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> headers.setBearerAuth(token))
                    .body(objectMapper.writeValueAsString(request))
                    .retrieve().body(String.class);
            Optional<List<Row>> rows = parse(body);
            log.info("vehicle_suggestion stage=packing_checked ok={} elapsed_ms={}", rows.isPresent(),
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            return rows;
        } catch (RestClientResponseException ex) {
            log.warn("vehicle_suggestion stage=http_error status={} elapsed_ms={}", ex.getStatusCode().value(),
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            return Optional.empty();
        } catch (Exception ex) {
            log.warn("vehicle_suggestion stage=unavailable exception_type={} elapsed_ms={}", ex.getClass().getSimpleName(),
                    java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            return Optional.empty();
        }
    }

    Optional<List<Row>> parse(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode data = root == null ? null : root.path("data");
            if (root == null || !root.path("success").asBoolean(false) || data == null || !data.isObject()
                    || !data.path("packing_checked").asBoolean(false) || !data.path("results").isArray()) {
                return Optional.empty();
            }
            List<Row> rows = new ArrayList<>();
            for (JsonNode item : data.path("results")) {
                String result = item.path("result").asText("");
                if (!item.path("vehicle_id").canConvertToLong() || !RESULTS.contains(result)) {
                    continue;
                }
                rows.add(new Row(item.path("vehicle_id").asLong(), result, intOrNull(item.path("placed")),
                        intOrNull(item.path("total"))));
            }
            return Optional.of(List.copyOf(rows));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private static Integer intOrNull(JsonNode node) {
        return node != null && node.canConvertToInt() && !node.isNull() ? node.asInt() : null;
    }
}
