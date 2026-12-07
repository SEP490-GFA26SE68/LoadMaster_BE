package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.entity.route.RouteOptimizeOutbox;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizeOutboxRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Đọc outbox rồi đẩy Kafka (hoặc chạy worker nội bộ khi Kafka tắt). Không mất event nếu Kafka down lúc commit DB.
 */
@Component
@Slf4j
public class RouteOptimizeOutboxPublisher {

    private final RouteOptimizeOutboxRepository outboxRepository;
    private final RouteOptimizeWorker worker;
    private final ObjectProvider<KafkaTemplate<String, String>> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;
    private final boolean kafkaEnabled;
    private final String topic;

    public RouteOptimizeOutboxPublisher(
            RouteOptimizeOutboxRepository outboxRepository,
            RouteOptimizeWorker worker,
            ObjectProvider<KafkaTemplate<String, String>> kafkaTemplate,
            PlatformTransactionManager transactionManager,
            @Value("${app.route-optimize.kafka.enabled:false}") boolean kafkaEnabled,
            @Value("${app.route-optimize.kafka.topic:route.optimize.requested}") String topic
    ) {
        this.outboxRepository = outboxRepository;
        this.worker = worker;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.kafkaEnabled = kafkaEnabled;
        this.topic = topic;
    }

    @Scheduled(fixedDelayString = "${app.route-optimize.outbox.poll-ms:2000}")
    public void publishDue() {
        List<RouteOptimizeOutbox> batch = transactionTemplate.execute(
                status -> outboxRepository.findTop50ByPublishedAtIsNullOrderByIdAsc());
        if (batch == null || batch.isEmpty()) {
            return;
        }
        for (RouteOptimizeOutbox row : batch) {
            try {
                if (kafkaEnabled) {
                    KafkaTemplate<String, String> template = kafkaTemplate.getIfAvailable();
                    if (template == null) {
                        throw new IllegalStateException("Kafka is enabled but KafkaTemplate is missing");
                    }
                    template.send(topic, String.valueOf(row.getTripId()), row.getPayload())
                            .get(5, TimeUnit.SECONDS);
                } else {
                    worker.execute(row.getJobUuid());
                }
                markPublished(row.getId());
            } catch (Exception exception) {
                log.warn("Route optimize outbox {} publish failed: {}", row.getId(), exception.getMessage());
                markPublishFailure(row.getId());
            }
        }
    }

    private void markPublished(Long id) {
        transactionTemplate.executeWithoutResult(status -> {
            RouteOptimizeOutbox current = outboxRepository.findById(id).orElse(null);
            if (current == null || current.getPublishedAt() != null) {
                return;
            }
            current.setPublishedAt(RouteOptimizeJobSupport.nowVn());
            outboxRepository.save(current);
        });
    }

    private void markPublishFailure(Long id) {
        transactionTemplate.executeWithoutResult(status -> {
            RouteOptimizeOutbox current = outboxRepository.findById(id).orElse(null);
            if (current == null || current.getPublishedAt() != null) {
                return;
            }
            current.setPublishAttempts((current.getPublishAttempts() == null ? 0 : current.getPublishAttempts()) + 1);
            outboxRepository.save(current);
        });
    }
}
