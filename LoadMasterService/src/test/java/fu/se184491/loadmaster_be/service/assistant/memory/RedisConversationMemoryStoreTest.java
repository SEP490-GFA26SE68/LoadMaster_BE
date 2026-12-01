package fu.se184491.loadmaster_be.service.assistant.memory;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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

    /** Cả bốn luồng kẹt (Redis treo) thì lệnh thứ năm bị từ chối ngay, không xếp hàng chờ hết thời hạn. */
    @Test
    void whenFourCallsAreStuckTheFifthIsRejectedAtOnce() throws Exception {
        RedisConversationMemoryStore store = store(Duration.ofSeconds(30));
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch stuck = new CountDownLatch(4);
        when(values.get(anyString())).thenAnswer(call -> {
            stuck.countDown();
            release.await();
            return null;
        });
        ExecutorService callers = Executors.newFixedThreadPool(4);
        try {
            for (int i = 0; i < 4; i++) {
                long conversation = i;
                callers.submit(() -> store.get(conversation));
            }
            assertThat(stuck.await(5, TimeUnit.SECONDS)).as("cả bốn lệnh đã vào Redis").isTrue();
            long started = System.nanoTime();

            assertThatThrownBy(() -> store.get(42L)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("bận");
            assertThatThrownBy(() -> store.put(42L, "{}", Duration.ofHours(24))).isInstanceOf(IllegalStateException.class);

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            verify(values, never()).set(anyString(), anyString(), any(Duration.class));
        } finally {
            release.countDown();
            callers.shutdownNow();
            store.close();
        }
    }

    @Test
    void closingTheStoreInterruptsRunningCallsAndRefusesNewOnes() throws Exception {
        RedisConversationMemoryStore store = store(Duration.ofSeconds(30));
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        when(values.get(anyString())).thenAnswer(call -> {
            running.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
            return null;
        });
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            caller.submit(() -> store.get(1L));
            assertThat(running.await(5, TimeUnit.SECONDS)).isTrue();

            store.close();

            assertThat(interrupted.await(5, TimeUnit.SECONDS)).as("lệnh đang chạy bị ngắt").isTrue();
            assertThatThrownBy(() -> store.get(2L)).isInstanceOf(IllegalStateException.class);
        } finally {
            caller.shutdownNow();
        }
    }
}
