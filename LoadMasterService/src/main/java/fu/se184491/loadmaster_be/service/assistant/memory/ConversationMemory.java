package fu.se184491.loadmaster_be.service.assistant.memory;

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

/**
 * Trí nhớ của trợ lý giữa các lượt của một hội thoại: thẻ gần nhất và kết cục người dùng báo về ({@link CardState}). Gắn
 * với mã số hội thoại, nên ai đọc được là do bước kiểm chủ hội thoại của lượt hỏi và của API báo kết cục quyết định
 * trước khi tới đây. Giữ ở Redis (khoá {@code assistant:memory:<mã số hội thoại>}, 24 giờ); Redis vắng, lỗi hay quá chậm thì
 * dùng bộ nhớ trong tiến trình (tối đa {@value #LOCAL_MAX} hội thoại, cũ nhất ra trước) và không còn hỏi Redis trong
 * {@link #PAUSE}. Không hàm nào ném lỗi ra ngoài: mất trí nhớ chỉ làm lượt sau kém thông minh, không bao giờ làm hỏng
 * lượt hỏi. Redis lỗi được ghi một dòng WARN mỗi {@link #WARN_EVERY}, không kèm nội dung nào.
 *
 * <p>Bản trong tiến trình chỉ có khi một lần ghi không vào được Redis, nên nó luôn là bản mới hơn bản ở Redis và được đọc
 * trước; ghi thành công vào Redis thì bản đó bị bỏ. Một lần "báo kết cục" và một thẻ mới của cùng hội thoại được xếp
 * hàng bằng khoá của hội thoại trong tiến trình (nhiều máy chủ cùng ghi một hội thoại cùng lúc thì bản ghi sau thắng).
 */
@Slf4j
@Component
public class ConversationMemory {

    static final Duration TTL = Duration.ofHours(24);
    static final int LOCAL_MAX = 500;
    static final Duration WARN_EVERY = Duration.ofMinutes(10);
    /** Sau một lần Redis lỗi, bỏ qua Redis chừng này để lượt hỏi không chịu thêm thời hạn chờ mỗi lần. */
    static final Duration PAUSE = Duration.ofSeconds(30);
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
        if (conversationId == null || cardId == null || !CardState.OUTCOMES.contains(outcome)) {
            return false;
        }
        synchronized (lockOf(conversationId)) {
            Optional<CardState> current = lastCard(conversationId).filter(card -> cardId.equals(card.cardId()));
            if (current.isEmpty()) {
                return false;
            }
            if (!current.get().hasOutcome()) {
                write(conversationId, current.get().decided(outcome, okCount, failures, clock.instant()));
            }
            return true;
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

    private void putLocal(Long conversationId, CardState card) {
        synchronized (local) {
            // Ghi lại thì xếp về cuối: phần tử đầu luôn là bản lâu nhất chưa ai ghi
            local.remove(conversationId);
            local.put(conversationId, new Local(card, clock.instant().plus(TTL)));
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
        try {
            json = store.get(conversationId);
        } catch (RuntimeException e) {
            storeFailed(e);
            return Optional.empty();
        }
        return json.flatMap(this::parse);
    }

    /** Ghi vào Redis rồi bỏ bản trong tiến trình; không ghi được thì giữ bản trong tiến trình. Gọi trong khoá của hội thoại. */
    private void write(Long conversationId, CardState card) {
        if (storeUsable()) {
            try {
                store.put(conversationId, JSON.writeValueAsString(card), TTL);
                dropLocal(conversationId);
                return;
            } catch (RuntimeException e) {
                storeFailed(e);
            }
        }
        putLocal(conversationId, card);
    }

    private Optional<CardState> parse(String json) {
        try {
            CardState card = JSON.readValue(json, CardState.class);
            return card == null || card.cardId() == null ? Optional.empty() : Optional.of(card);
        } catch (JacksonException e) {
            warn(e);
            return Optional.empty();
        }
    }

    private boolean storeUsable() {
        return store != null && !clock.instant().isBefore(pausedUntil);
    }

    private void storeFailed(RuntimeException e) {
        pausedUntil = clock.instant().plus(PAUSE);
        warn(e);
    }

    /** Một dòng WARN mỗi {@link #WARN_EVERY}; chỉ tên loại lỗi, không nội dung. */
    private void warn(RuntimeException e) {
        synchronized (this) {
            Instant now = clock.instant();
            if (lastWarnAt != null && now.isBefore(lastWarnAt.plus(WARN_EVERY))) {
                return;
            }
            lastWarnAt = now;
        }
        log.warn("Trí nhớ hội thoại của trợ lý gặp lỗi, lượt hỏi vẫn chạy (Redis lỗi thì tạm giữ trong bộ nhớ): {}",
                e.getClass().getSimpleName());
    }

    private Object lockOf(Long conversationId) {
        return locks[(int) Math.floorMod(conversationId, (long) LOCKS)];
    }
}
