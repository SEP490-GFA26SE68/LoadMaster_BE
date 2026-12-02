package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.helpers.AfterCommit;
import fu.se184491.loadmaster_be.service.notification.NotificationRules;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.persister.entity.EntityPersister;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Nghe mọi dòng nhật ký vừa được chèn (nhật ký được ghi ở rất nhiều chỗ) và chuyển cho {@link PushDispatcher} sau khi transaction
 * ghi xong. Chỉ có khi bật thông báo đẩy; không bao giờ làm hỏng lượt ghi.
 */
@Component
@ConditionalOnProperty(name = "app.push.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class PushAuditListener implements PostInsertEventListener {

    private final transient EntityManagerFactory entityManagerFactory;
    private final transient PushDispatcher dispatcher;

    @PostConstruct
    void register() {
        entityManagerFactory.unwrap(SessionFactoryImplementor.class).getServiceRegistry()
                .requireService(EventListenerRegistry.class)
                .appendListeners(EventType.POST_INSERT, this);
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        if (!(event.getEntity() instanceof AuditLog entry)) {
            return;
        }
        try {
            if (notifies(entry.getActionType())) {
                Long id = entry.getId();
                AfterCommit.run("thông báo đẩy", () -> dispatcher.submit(id));
            }
        } catch (RuntimeException ex) {
            log.warn("Không xếp được thông báo đẩy của dòng nhật ký: {}", ex.getMessage());
        }
    }

    private static boolean notifies(String action) {
        return action != null && PushMessages.APP_ROLES.stream()
                .anyMatch(role -> NotificationRules.actionsFor(role).contains(action));
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return false;
    }
}
