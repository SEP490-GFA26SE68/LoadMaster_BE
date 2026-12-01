package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Dòng nhật ký vừa ghi xong mới thành thông báo đẩy — trên đúng Hibernate và transaction của app. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:push-audit;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
        "app.push.enabled=true"
})
class PushAuditListenerTest {

    @Autowired private AuditLogRepository auditLogs;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoBean private PushDispatcher dispatcher;
    @MockitoBean private JwtDecoder jwtDecoder;

    private Long save(String action) {
        return auditLogs.save(AuditLog.builder().actionType(action).createdAt(Instant.now()).build()).getId();
    }

    @Test
    void aWrittenEventIsHandedOverOnceTheTransactionCommits() {
        Long id = new TransactionTemplate(transactionManager).execute(tx -> {
            Long saved = save("LOADING_COMPLETED");
            verify(dispatcher, never()).submit(any());
            return saved;
        });

        verify(dispatcher).submit(id);
    }

    @Test
    void anEventThatWasRolledBackNeverReachesAnyone() {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            save("TRIP_COMPLETED");
            tx.setRollbackOnly();
        });

        verify(dispatcher, never()).submit(any());
    }

    @Test
    void eventsNobodyIsNotifiedAboutAreIgnored() {
        save("PACKAGE_UNLOADED");
        save("USER_LOCKED");

        verify(dispatcher, never()).submit(any());
    }
}
