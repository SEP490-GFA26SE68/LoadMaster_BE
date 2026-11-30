package fu.se184491.loadmaster_be.service.assistant.memory;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Mỗi hội thoại một khoá Redis {@code assistant:memory:<mã số hội thoại>}, giá trị là JSON. Cấu hình Redis chung của dự án
 * không đặt thời hạn lệnh (Lettuce mặc định chờ rất lâu) và còn dùng cho mã đặt lại mật khẩu, nên thời hạn của lớp này tự
 * đặt: mỗi lệnh chạy ở luồng riêng và lượt hỏi chỉ chờ tối đa {@link #TIMEOUT}. Quá hạn, hay mọi luồng đang kẹt, thì ném lỗi
 * ngay để {@link ConversationMemory} dùng bộ nhớ trong tiến trình thay vì giữ lượt hỏi.
 */
final class RedisConversationMemoryStore implements ConversationMemoryStore {

    static final String PREFIX = "assistant:memory:";
    static final Duration TIMEOUT = Duration.ofSeconds(1);
    private static final int MAX_WORKERS = 4;

    private final StringRedisTemplate redis;
    private final long timeoutMillis;
    /** Luồng nền, tự thôi sau 30 giây rảnh; hàng đợi không chứa gì nên lúc cả bốn luồng kẹt thì lệnh mới bị từ chối ngay. */
    private final ExecutorService workers = new ThreadPoolExecutor(0, MAX_WORKERS, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "assistant-memory-redis");
                thread.setDaemon(true);
                return thread;
            });

    RedisConversationMemoryStore(StringRedisTemplate redis) {
        this(redis, TIMEOUT);
    }

    RedisConversationMemoryStore(StringRedisTemplate redis, Duration timeout) {
        this.redis = redis;
        this.timeoutMillis = Math.max(1, timeout.toMillis());
    }

    @Override
    public Optional<String> get(long conversationId) {
        return within(() -> Optional.ofNullable(redis.opsForValue().get(key(conversationId))));
    }

    @Override
    public void put(long conversationId, String json, Duration ttl) {
        within(() -> {
            redis.opsForValue().set(key(conversationId), json, ttl);
            return null;
        });
    }

    /** Tắt luồng nền: lệnh đang chạy bị ngắt, lệnh mới bị từ chối như khi cả bốn luồng kẹt. */
    @Override
    public void close() {
        workers.shutdownNow();
    }

    private static String key(long conversationId) {
        return PREFIX + conversationId;
    }

    private <T> T within(Callable<T> command) {
        Future<T> pending;
        try {
            pending = workers.submit(command);
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("Redis đang bận, không nhận thêm lệnh", e);
        }
        try {
            return pending.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new IllegalStateException("Redis không trả lời kịp trong " + timeoutMillis + " ms", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            throw cause instanceof RuntimeException runtime ? runtime : new IllegalStateException(cause);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bị ngắt khi chờ Redis", e);
        }
    }
}
