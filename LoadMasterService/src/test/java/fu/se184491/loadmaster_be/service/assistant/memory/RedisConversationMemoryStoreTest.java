package fu.se184491.loadmaster_be.service.assistant.memory;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Lớp Redis của trí nhớ: khoá {@code assistant:memory:<id>}, và không lệnh nào giữ lượt hỏi quá thời hạn. */
class RedisConversationMemoryStoreTest {

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    private RedisConversationMemoryStore store(Duration timeout) {
        when(redis.opsForValue()).thenReturn(values);
        return new RedisConversationMemoryStore(redis, timeout);
    }

    @Test
    void readsAndWritesTheJsonUnderTheConversationKeyWithATtl() {
        RedisConversationMemoryStore store = store(Duration.ofSeconds(1));
        when(values.get("assistant:memory:42")).thenReturn("{\"cardId\":\"k_x\"}");

        assertThat(store.get(42L)).contains("{\"cardId\":\"k_x\"}");
        assertThat(store.get(43L)).isEqualTo(Optional.empty());
        store.put(42L, "{}", Duration.ofHours(24));

        verify(values).set("assistant:memory:42", "{}", Duration.ofHours(24));
    }

    @Test
    void aRedisErrorComesOutAsARuntimeExceptionForTheCallerToHandle() {
        RedisConversationMemoryStore store = store(Duration.ofSeconds(1));
        when(values.get("assistant:memory:42")).thenThrow(new RedisConnectionFailureException("refused"));

        assertThatThrownBy(() -> store.get(42L)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void aSlowRedisDoesNotHoldTheTurnLongerThanTheTimeout() {
        RedisConversationMemoryStore store = store(Duration.ofMillis(100));
        CountDownLatch release = new CountDownLatch(1);
        when(values.get("assistant:memory:42")).thenAnswer(call -> {
            release.await();
            return "{}";
        });
        long started = System.nanoTime();

        try {
            assertThatThrownBy(() -> store.get(42L)).isInstanceOf(RuntimeException.class);
        } finally {
            release.countDown();
        }

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(900));
    }
}
