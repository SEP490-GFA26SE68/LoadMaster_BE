package fu.se184491.loadmaster_be.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import fu.se184491.loadmaster_be.service.notification.push.PushSettings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Gửi thông báo đẩy qua Expo Push. Lỗi mạng hay lỗi của Expo chỉ làm mất lô đó (thông báo vẫn nằm ở chuông của app), không bao
 * giờ ném ra ngoài và không ghi mã máy vào log.
 */
@Component
@Slf4j
public class ExpoPushClient {

    static final int MAX_MESSAGES = 100;
    static final int MAX_RECEIPTS = 1000;
    private static final String CHANNEL = "default";

    public record Message(String to, String title, String body, Map<String, Object> data) {
    }

    /** Kết quả nhận của một tin: có {@code receiptId} là Expo đã nhận, có {@code error} là bị từ chối ngay. */
    public record Ticket(String to, String receiptId, String error) {
    }

    private record Outgoing(String to, String title, String body, Map<String, Object> data, String sound, String priority,
                            String channelId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Result(String status, String id, Details details) {

        String error() {
            return "ok".equals(status) ? null : details == null || details.error() == null ? "UNKNOWN" : details.error();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Details(String error) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Tickets(List<Result> data) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Receipts(Map<String, Result> data) {
    }

    private final RestClient restClient;
    private final String accessToken;

    @Autowired
    public ExpoPushClient(@Qualifier("expoPushRestClient") RestClient restClient, PushSettings settings) {
        this(restClient, settings.expoAccessToken());
    }

    ExpoPushClient(RestClient restClient, String accessToken) {
        this.restClient = restClient;
        this.accessToken = accessToken;
    }

    public List<Ticket> send(List<Message> messages) {
        List<Ticket> tickets = new ArrayList<>();
        for (int from = 0; from < messages.size(); from += MAX_MESSAGES) {
            tickets.addAll(sendBatch(messages.subList(from, Math.min(from + MAX_MESSAGES, messages.size()))));
        }
        return tickets;
    }

    /** Mã biên nhận → lỗi, chỉ những tin không tới được máy. */
    public Map<String, String> failures(Collection<String> receiptIds) {
        Map<String, String> failures = new HashMap<>();
        List<String> ids = List.copyOf(receiptIds);
        for (int from = 0; from < ids.size(); from += MAX_RECEIPTS) {
            Receipts receipts = post("/--/api/v2/push/getReceipts",
                    Map.of("ids", ids.subList(from, Math.min(from + MAX_RECEIPTS, ids.size()))), Receipts.class);
            if (receipts != null && receipts.data() != null) {
                receipts.data().forEach((id, result) -> {
                    if (result.error() != null) {
                        failures.put(id, result.error());
                    }
                });
            }
        }
        return failures;
    }

    private List<Ticket> sendBatch(List<Message> batch) {
        Tickets response = post("/--/api/v2/push/send", batch.stream()
                .map(m -> new Outgoing(m.to(), m.title(), m.body(), m.data(), "default", "high", CHANNEL))
                .toList(), Tickets.class);
        if (response == null || response.data() == null) {
            return List.of();
        }
        // Expo trả kết quả theo đúng thứ tự của tin; thiếu dòng nào thì tin đó coi như chưa biết
        List<Ticket> tickets = new ArrayList<>();
        for (int i = 0; i < Math.min(batch.size(), response.data().size()); i++) {
            Result result = response.data().get(i);
            tickets.add(new Ticket(batch.get(i).to(), result.error() == null ? result.id() : null, result.error()));
        }
        return tickets;
    }

    private <T> T post(String path, Object body, Class<T> type) {
        try {
            RestClient.RequestBodySpec request = restClient.post().uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);
            if (accessToken != null && !accessToken.isBlank()) {
                request.header("Authorization", "Bearer " + accessToken);
            }
            return request.body(body).retrieve().body(type);
        } catch (RestClientException ex) {
            log.warn("Expo Push không nhận yêu cầu {}: {}", path, ex.getClass().getSimpleName());
            return null;
        }
    }
}
