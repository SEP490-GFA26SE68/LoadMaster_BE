package fu.se184491.loadmaster_be.service.notification.push;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hàng chờ gửi thông báo đẩy: một luồng nền, không chặn lượt gọi đã ghi dữ liệu. Đầy thì bỏ tin mới (chuông của app vẫn có).
 * Máy nào ghi dòng nhật ký thì máy đó gửi, nên chạy nhiều máy không gửi hai lần.
 */
@Component
@Slf4j
public class PushDispatcher {

    static final int MAX_WAITING = 500;
    /** Expo khuyên hỏi biên nhận sau khoảng 15 phút. */
    static final Duration RECEIPT_DELAY = Duration.ofMinutes(15);

    private final PushDeliveryService delivery;
    private final ScheduledExecutorService worker;
    private final AtomicInteger sending = new AtomicInteger();
    private final AtomicInteger receipts = new AtomicInteger();

    public PushDispatcher(PushDeliveryService delivery) {
        this.delivery = delivery;
        this.worker = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "push-notifications");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void submit(Long auditLogId) {
        if (sending.incrementAndGet() > MAX_WAITING) {
            sending.decrementAndGet();
            log.warn("Hàng chờ thông báo đẩy đã đầy, bỏ qua dòng nhật ký {}", auditLogId);
            return;
        }
        try {
            worker.execute(() -> {
                try {
                    askLater(delivery.deliver(auditLogId));
                } catch (RuntimeException ex) {
                    log.warn("Không gửi được thông báo đẩy của dòng nhật ký {}: {}", auditLogId, ex.getMessage());
                } finally {
                    sending.decrementAndGet();
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            sending.decrementAndGet();
        }
    }

    private void askLater(Map<String, String> waiting) {
        if (waiting.isEmpty()) {
            return;
        }
        if (receipts.incrementAndGet() > MAX_WAITING) {
            receipts.decrementAndGet();
            return;
        }
        worker.schedule(() -> {
            try {
                delivery.checkReceipts(waiting);
            } catch (RuntimeException ex) {
                log.warn("Không đọc được biên nhận thông báo đẩy: {}", ex.getMessage());
            } finally {
                receipts.decrementAndGet();
            }
        }, RECEIPT_DELAY.toSeconds(), TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
