package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.dto.route.RouteOptimizeRequestedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "app.route-optimize.kafka.enabled", havingValue = "true")
@Slf4j
public class RouteOptimizeKafkaListener {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RouteOptimizeWorker worker;

    public RouteOptimizeKafkaListener(RouteOptimizeWorker worker) {
        this.worker = worker;
    }

    @KafkaListener(
            topics = "${app.route-optimize.kafka.topic:route.optimize.requested}",
            groupId = "loadmaster-route-optimize",
            autoStartup = "${app.route-optimize.kafka.enabled:false}"
    )
    public void onMessage(String payload, Acknowledgment acknowledgment) {
        try {
            RouteOptimizeRequestedEvent event = JSON.readValue(payload, RouteOptimizeRequestedEvent.class);
            worker.execute(event.jobUuid());
            acknowledgment.acknowledge();
        } catch (Exception exception) {
            log.warn("Route optimize Kafka message failed: {}", exception.getMessage());
            throw new IllegalStateException("Route optimize consume failed", exception);
        }
    }
}
