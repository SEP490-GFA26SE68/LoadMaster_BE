package fu.se184491.loadmaster_be.service.assistant.memory;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Trí nhớ của trợ lý giữa các lượt của một hội thoại: thẻ gần nhất và kết cục người dùng báo về ({@link CardState}). Gắn
 * với mã số hội thoại, nên ai đọc được là do bước kiểm chủ hội thoại của lượt hỏi và của API báo kết cục quyết định
 * trước khi tới đây. Giữ ở Redis (khoá {@code assistant:memory:<mã số hội thoại>}, 24 giờ); Redis vắng, lỗi hay quá chậm thì
 * dùng bộ nhớ trong tiến trình (tối đa {@value #LOCAL_MAX} hội thoại, cũ nhất ra trước) và không còn hỏi Redis trong
 * {@link #PAUSE}; một lệnh trả lời được nhưng lâu hơn {@link #SLOW} cũng bắt đầu quãng nghỉ đó. Lỗi của chính trí nhớ
 * (Redis hỏng, thẻ lưu hỏng) không bao giờ ném ra ngoài: mất trí nhớ chỉ làm lượt sau kém thông minh, không làm hỏng
 * lượt hỏi. Chỉ có một ngoại lệ: hàm {@code failuresOf} do nơi gọi đưa vào {@code decide(…, Function)} ném gì thì đi qua
 * nguyên vẹn (và khi đó không ghi gì). Redis lỗi hay chậm được ghi một dòng WARN mỗi {@link #WARN_EVERY}, không kèm nội
 * dung nào.
 *
 * <p>Bản trong tiến trình chỉ có khi một lần ghi không vào được Redis hoặc vào được nhưng chậm, và hai trường hợp đó có
 * thời hạn khác nhau:
 * <ul>
 *   <li>Ghi không vào được Redis (lỗi, hay đang nghỉ nên bị bỏ qua): bản trong tiến trình là bản DUY NHẤT, nên giữ đủ
 *       {@link #TTL} và được đọc trước Redis.</li>
 *   <li>Ghi vào được Redis nhưng chậm: Redis đã có thẻ. Bản trong tiến trình chỉ để lượt sau còn đọc thấy thẻ trong lúc
 *       Redis nghỉ, nên hết hạn đúng lúc quãng nghỉ kết thúc; từ đó Redis là nguồn duy nhất. Giữ lâu hơn thì nó che mất
 *       thẻ mới hơn do máy chủ khác ghi vào Redis, và một kết cục báo cho thẻ cũ đó sẽ đè lên thẻ mới.</li>
 * </ul>
 * Ghi nhanh thành công vào Redis thì bản trong tiến trình bị bỏ. Một lần "báo kết cục" và một thẻ mới của cùng hội thoại
 * được xếp hàng bằng khoá của hội thoại trong tiến trình (nhiều máy chủ cùng ghi một hội thoại cùng lúc thì bản ghi sau
 * thắng).
 */
@Slf4j
@Component
public class ConversationMemory {

    static final Duration TTL = Duration.ofHours(24);
    static final int LOCAL_MAX = 500;
    static final Duration WARN_EVERY = Duration.ofMinutes(10);
    /** Sau một lần Redis lỗi hay chậm, bỏ qua Redis chừng này để lượt hỏi không chịu thêm thời hạn chờ mỗi lần. */
    static final Duration PAUSE = Duration.ofSeconds(30);
    /**
     * Một lệnh Redis trả lời được nhưng lâu hơn chừng này cũng tính như lỗi để nghỉ: Redis chậm (chưa tới thời hạn
     * {@link RedisConversationMemoryStore#TIMEOUT} nên không ném lỗi) sẽ làm mỗi lượt chờ hai lần, một lần đọc thẻ và một
     * lần ghi thẻ; nghỉ ngay sau lần chậm đầu thì lượt đó chỉ chịu một lần.
     */
    static final Duration SLOW = Duration.ofMillis(300);
    private static final int LOCKS = 32;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Local(CardState card, Instant expiresAt) {
    }

    /** {@code null}: không có Redis, chỉ giữ trong bộ nhớ. */
    private final ConversationMemoryStore store;
    private final Clock clock;
    /** Theo thứ tự ghi: phần tử đầu là bản ghi cũ nhất. */
    private final Map<Long, Local> local = new LinkedHashMap<>();
    private final Object[] locks = new Object[LOCKS];
    private volatile Instant pausedUntil = Instant.MIN;
    private Instant lastWarnAt;

    @Autowired
    public ConversationMemory(ObjectProvider<StringRedisTemplate> redis) {
        this(storeOf(redis.getIfAvailable()), Clock.systemUTC());
    }

    public ConversationMemory(ConversationMemoryStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
        for (int i = 0; i < LOCKS; i++) {
            locks[i] = new Object();
        }
    }

    private static ConversationMemoryStore storeOf(StringRedisTemplate redis) {
        return redis == null ? null : new RedisConversationMemoryStore(redis);
    }

    /** Thẻ gần nhất của hội thoại, hoặc trống khi chưa có, đã hết hạn hay không đọc được. */
    public Optional<CardState> lastCard(Long conversationId) {
        if (conversationId == null) {
            return Optional.empty();
        }
        Optional<CardState> mine = localCard(conversationId);
        return mine.isPresent() ? mine : storedCard(conversationId);
    }

    /** Nhớ thẻ vừa gửi cho người dùng; thẻ mới thay thẻ cũ của hội thoại. */
    public void remember(Long conversationId, CardState card) {
        if (conversationId == null || card == null) {
            return;
        }
        synchronized (lockOf(conversationId)) {
            write(conversationId, card);
        }
    }

    /**
     * Ghi kết cục ứng dụng báo cho thẻ {@code cardId}. {@code true} khi đó đúng là thẻ gần nhất của hội thoại — kể cả khi
     * thẻ đã có kết cục từ trước (giữ kết cục đầu tiên, lần gọi lại không đổi gì); {@code false} khi hội thoại không có thẻ
     * đó (không có, đã bị thẻ mới thay, hết hạn) hay {@code outcome} không phải một kết cục.
     */
    public boolean decide(Long conversationId, String cardId, String outcome, int okCount,
                          List<CardState.Failure> failures) {
        return decide(conversationId, cardId, outcome, okCount, latest -> failures).isPresent();
    }

    /**
     * Như {@link #decide(Long, String, String, int, List)} nhưng nơi gọi không cần đọc thẻ trước, nên một lần báo kết cục
     * chỉ đọc thẻ một lần: {@code failuresOf} nhận thẻ gần nhất (đọc trong khoá của hội thoại) và trả dòng lỗi để ghi; nó
     * cũng là chỗ kiểm kết cục có hợp lệ với thẻ không (ném lỗi thì không ghi gì). Nó được gọi cả khi thẻ đã có kết cục.
     * Trả về thẻ như nó là TRƯỚC khi ghi ({@link CardState#hasOutcome()} cho biết đây có phải lần báo đầu), hoặc trống
     * trong đúng những trường hợp bản kia trả {@code false}.
     */
    public Optional<CardState> decide(Long conversationId, String cardId, String outcome, int okCount,
                                      Function<CardState, List<CardState.Failure>> failuresOf) {
        if (conversationId == null || cardId == null || !CardState.OUTCOMES.contains(outcome)) {
            return Optional.empty();
        }
        synchronized (lockOf(conversationId)) {
            Optional<CardState> current = lastCard(conversationId).filter(card -> cardId.equals(card.cardId()));
            if (current.isEmpty()) {
                return Optional.empty();
            }
            List<CardState.Failure> failures = failuresOf.apply(current.get());
            if (!current.get().hasOutcome()) {
                write(conversationId, current.get().decided(outcome, okCount, failures, clock.instant()));
            }
            return current;
        }
    }

    /** Đóng nơi lưu (luồng nền của lớp Redis) khi ứng dụng tắt. */
    @PreDestroy
    void shutdown() {
        if (store != null) {
            store.close();
        }
    }

    // ---- Bản trong tiến trình ----

    private Optional<CardState> localCard(Long conversationId) {
        synchronized (local) {
            Local found = local.get(conversationId);
            if (found == null) {
                return Optional.empty();
            }
            if (!clock.instant().isBefore(found.expiresAt())) {
                local.remove(conversationId);
                return Optional.empty();
            }
            return Optional.of(found.card());
        }
    }

    /** Giữ {@code card} trong tiến trình tới {@code expiresAt}: {@link #TTL} khi đây là bản duy nhất, hết quãng nghỉ khi Redis đã có thẻ. */
    private void putLocal(Long conversationId, CardState card, Instant expiresAt) {
        synchronized (local) {
            // Ghi lại thì xếp về cuối: phần tử đầu luôn là bản lâu nhất chưa ai ghi
            local.remove(conversationId);
            local.put(conversationId, new Local(card, expiresAt));
            while (local.size() > LOCAL_MAX) {
                local.remove(local.keySet().iterator().next());
            }
        }
    }

    private void dropLocal(Long conversationId) {
        synchronized (local) {
            local.remove(conversationId);
        }
    }

    // ---- Redis ----

    private Optional<CardState> storedCard(Long conversationId) {
        if (!storeUsable()) {
            return Optional.empty();
        }
        Optional<String> json;
        Instant started = clock.instant();
        try {
            json = store.get(conversationId);
        } catch (RuntimeException e) {
            storeFailed(e);
            return Optional.empty();
        }
        // Câu trả lời của lệnh chậm vẫn đúng nên vẫn dùng; chỉ lệnh sau mới bị bỏ qua
        pauseIfSlow(started);
        return json.flatMap(this::parse);
    }

    /**
     * Ghi vào Redis rồi bỏ bản trong tiến trình. Không ghi được (lỗi, hay Redis đang nghỉ) thì bản trong tiến trình là bản
     * duy nhất và giữ đủ {@link #TTL}. Ghi được nhưng chậm thì Redis nghỉ ngay, và bản trong tiến trình được giữ để lượt sau,
     * trong lúc nghỉ, vẫn đọc thấy thẻ vừa ghi; Redis đã có thẻ nên bản đó chỉ sống tới hết quãng nghỉ (một lần ghi nhanh
     * sau đó cũng bỏ nó), để sau quãng nghỉ nó không che thẻ mới hơn mà máy chủ khác ghi vào Redis. Gọi trong khoá của hội thoại.
     */
    private void write(Long conversationId, CardState card) {
        if (storeUsable()) {
            Instant started = clock.instant();
            try {
                store.put(conversationId, JSON.writeValueAsString(card), TTL);
                if (!pauseIfSlow(started)) {
                    dropLocal(conversationId);
                } else {
                    putLocal(conversationId, card, pausedUntil);
                }
                return;
            } catch (RuntimeException e) {
                storeFailed(e);
            }
        }
        putLocal(conversationId, card, clock.instant().plus(TTL));
    }

    private Optional<CardState> parse(String json) {
        try {
            CardState card = JSON.readValue(json, CardState.class);
            return card == null || card.cardId() == null ? Optional.empty() : Optional.of(card);
        } catch (JacksonException e) {
            warn(e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private boolean storeUsable() {
        return store != null && !clock.instant().isBefore(pausedUntil);
    }

    private void storeFailed(RuntimeException e) {
        pausedUntil = clock.instant().plus(PAUSE);
        warn(e.getClass().getSimpleName());
    }

    /** Lệnh bắt đầu lúc {@code started} và vừa xong: lâu hơn {@link #SLOW} thì nghỉ Redis như khi lỗi. {@code true} nếu chậm. */
    private boolean pauseIfSlow(Instant started) {
        Instant now = clock.instant();
        Duration took = Duration.between(started, now);
        if (took.compareTo(SLOW) <= 0) {
            return false;
        }
        pausedUntil = now.plus(PAUSE);
        warn("Redis trả lời chậm hơn " + SLOW.toMillis() + " ms");
        return true;
    }

    /** Một dòng WARN mỗi {@link #WARN_EVERY}; chỉ tên loại lỗi hay mô tả cố định, không nội dung. */
    private void warn(String reason) {
        synchronized (this) {
            Instant now = clock.instant();
            if (lastWarnAt != null && now.isBefore(lastWarnAt.plus(WARN_EVERY))) {
                return;
            }
            lastWarnAt = now;
        }
        log.warn("Trí nhớ hội thoại của trợ lý gặp lỗi, lượt hỏi vẫn chạy (Redis lỗi thì tạm giữ trong bộ nhớ): {}", reason);
    }

    private Object lockOf(Long conversationId) {
        return locks[(int) Math.floorMod(conversationId, (long) LOCKS)];
    }
}
