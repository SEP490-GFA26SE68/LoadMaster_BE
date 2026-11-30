package fu.se184491.loadmaster_be.service.assistant.loop;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Khung gọi mô hình với EntityManager giả: nhả cái của request trước lúc chờ, gắn cái mới sau đó, và không đụng gì khi
 * không có (hay không nên đụng) EntityManager nào. Kết nối thật của pool kiểm ở {@link ModelCallScopeConnectionTest}.
 */
class ModelCallScopeTest {

    private final EntityManagerFactory emf = mock(EntityManagerFactory.class);
    private final EntityManager requestEm = openEntityManager();
    private final EntityManager freshEm = openEntityManager();
    @SuppressWarnings("unchecked")
    private final ObjectProvider<EntityManagerFactory> factories = mock(ObjectProvider.class);
    private final ModelCallScope scope = new ModelCallScope(factories);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger scopeLogger = (Logger) LoggerFactory.getLogger(ModelCallScope.class);
    /** Lỗi do Spring ghi khi đóng EntityManager hỏng ({@code closeEntityManager} nuốt lỗi, kèm stack ở mức ERROR). */
    private final Logger closeLogger = (Logger) LoggerFactory.getLogger(EntityManagerFactoryUtils.class);

    /** Lỗi của lần gắn lại EntityManager: ném từ {@code createEntityManager}. */
    private static final class RebindFailure extends IllegalStateException {
        RebindFailure() {
            super("chữ riêng tư trong lỗi gắn lại");
        }
    }

    /** Lỗi nặng của chính lần gọi mô hình (không phải RuntimeException), như hết bộ nhớ hay tràn stack. */
    private static final class ModelBlewUp extends Error {
        ModelBlewUp() {
            super("mô hình sập");
        }
    }

    private static EntityManager openEntityManager() {
        EntityManager em = mock(EntityManager.class);
        when(em.isOpen()).thenReturn(true);
        return em;
    }

    @BeforeEach
    void setUp() {
        when(factories.getIfAvailable()).thenReturn(emf);
        when(emf.createEntityManager()).thenReturn(freshEm);
        // Bắt log của khung, không cho nó chảy ra console của lần chạy test
        logs.start();
        scopeLogger.addAppender(logs);
        scopeLogger.setLevel(Level.DEBUG);
        scopeLogger.setAdditive(false);
    }

    @AfterEach
    void cleanUp() {
        scopeLogger.setAdditive(true);
        scopeLogger.setLevel(null);
        scopeLogger.detachAppender(logs);
        logs.stop();
        TransactionSynchronizationManager.unbindResourceIfPossible(emf);
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private List<ILoggingEvent> events(Level level) {
        return logs.list.stream().filter(event -> event.getLevel() == level).toList();
    }

    private static EntityManagerHolder boundHolder(Object key, EntityManager em) {
        EntityManagerHolder holder = new EntityManagerHolder(em);
        TransactionSynchronizationManager.bindResource(key, holder);
        return holder;
    }

    @Test
    void releases_the_request_entity_manager_before_the_model_call() {
        EntityManagerHolder requestHolder = boundHolder(emf, requestEm);
        AtomicBoolean ranWithoutRequestEm = new AtomicBoolean();

        String answer = scope.call(() -> {
            verify(requestEm).close();
            ranWithoutRequestEm.set(!TransactionSynchronizationManager.hasResource(emf));
            return "Chào bạn";
        });

        assertThat(answer).isEqualTo("Chào bạn");
        assertThat(ranWithoutRequestEm).isTrue();
        EntityManagerHolder after = (EntityManagerHolder) TransactionSynchronizationManager.getResource(emf);
        assertThat(after).isNotNull().isNotSameAs(requestHolder);
        assertThat(after.getEntityManager()).isSameAs(freshEm).isNotSameAs(requestEm);
        assertThat(after.isSynchronizedWithTransaction()).isFalse();
        verify(freshEm, never()).close();
    }

    @Test
    void rebinds_even_when_the_model_call_throws() {
        boundHolder(emf, requestEm);
        IllegalStateException failure = new IllegalStateException("hết giờ");

        assertThatThrownBy(() -> scope.call(() -> {
            throw failure;
        })).isSameAs(failure);

        verify(requestEm).close();
        EntityManagerHolder after = (EntityManagerHolder) TransactionSynchronizationManager.getResource(emf);
        assertThat(after).isNotNull();
        assertThat(after.getEntityManager()).isSameAs(freshEm);
        verify(freshEm, never()).close();
    }

    @Test
    void rebinds_even_when_the_model_call_throws_an_error() {
        boundHolder(emf, requestEm);
        ModelBlewUp failure = new ModelBlewUp();

        assertThatThrownBy(() -> scope.call(() -> {
            throw failure;
        })).isSameAs(failure);

        EntityManagerHolder after = (EntityManagerHolder) TransactionSynchronizationManager.getResource(emf);
        assertThat(after).isNotNull();
        assertThat(after.getEntityManager()).isSameAs(freshEm);
    }

    @Test
    void a_failing_close_does_not_stop_the_model_call() {
        boundHolder(emf, requestEm);
        doThrow(new IllegalStateException("đã đóng")).when(requestEm).close();
        // Spring nuốt lỗi đóng nhưng ghi nó ở mức ERROR kèm stack; ca này cố ý gây lỗi đó nên tắt dòng log của nó
        Level before = closeLogger.getLevel();
        closeLogger.setLevel(Level.OFF);
        try {
            assertThat(scope.call(() -> "xong")).isEqualTo("xong");
        } finally {
            closeLogger.setLevel(before);
        }

        verify(requestEm).close();
        EntityManagerHolder after = (EntityManagerHolder) TransactionSynchronizationManager.getResource(emf);
        assertThat(after.getEntityManager()).isSameAs(freshEm);
    }

    @Test
    void a_failing_rebind_does_not_discard_a_successful_answer() {
        boundHolder(emf, requestEm);
        when(emf.createEntityManager()).thenThrow(new RebindFailure());

        String answer = scope.call(() -> "Chào bạn");

        assertThat(answer).isEqualTo("Chào bạn");
        assertThat(TransactionSynchronizationManager.hasResource(emf)).isFalse();
        // Một dòng WARN chỉ có tên lớp lỗi (lỗi có thể kèm chữ riêng); stack nằm ở DEBUG
        assertThat(events(Level.WARN)).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("RebindFailure").doesNotContain("riêng tư");
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(events(Level.DEBUG)).singleElement()
                .satisfies(event -> assertThat(event.getThrowableProxy().getClassName()).contains("RebindFailure"));
    }

    @Test
    void a_failing_rebind_does_not_mask_the_exception_of_the_model_call() {
        boundHolder(emf, requestEm);
        RebindFailure rebindFailure = new RebindFailure();
        when(emf.createEntityManager()).thenThrow(rebindFailure);
        IllegalStateException failure = new IllegalStateException("hết giờ");

        assertThatThrownBy(() -> scope.call(() -> {
            throw failure;
        })).isSameAs(failure).satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(rebindFailure));

        assertThat(TransactionSynchronizationManager.hasResource(emf)).isFalse();
        assertThat(events(Level.WARN)).as("lỗi gốc đã mang lỗi gắn lại theo, không cần WARN").isEmpty();
    }

    @Test
    void a_failing_rebind_does_not_mask_an_error_of_the_model_call() {
        boundHolder(emf, requestEm);
        RebindFailure rebindFailure = new RebindFailure();
        when(emf.createEntityManager()).thenThrow(rebindFailure);
        ModelBlewUp failure = new ModelBlewUp();

        assertThatThrownBy(() -> scope.call(() -> {
            throw failure;
        })).isSameAs(failure).satisfies(thrown -> assertThat(thrown.getSuppressed()).containsExactly(rebindFailure));
    }

    @Test
    void does_nothing_without_a_bound_holder() {
        assertThat(scope.call(() -> "xong")).isEqualTo("xong");

        verify(emf, never()).createEntityManager();
        assertThat(TransactionSynchronizationManager.hasResource(emf)).isFalse();
    }

    @Test
    void does_nothing_inside_an_active_transaction() {
        EntityManagerHolder holder = boundHolder(emf, requestEm);
        holder.setSynchronizedWithTransaction(true);

        String answer = scope.call(() -> {
            assertThat(TransactionSynchronizationManager.getResource(emf)).isSameAs(holder);
            return "xong";
        });

        assertThat(answer).isEqualTo("xong");
        verify(requestEm, never()).close();
        verify(emf, never()).createEntityManager();
        assertThat(TransactionSynchronizationManager.getResource(emf)).isSameAs(holder);
    }

    @Test
    void does_nothing_inside_a_transaction_of_another_manager() {
        EntityManagerHolder holder = boundHolder(emf, requestEm);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThat(scope.call(() -> "xong")).isEqualTo("xong");

        verify(requestEm, never()).close();
        verify(emf, never()).createEntityManager();
        assertThat(TransactionSynchronizationManager.getResource(emf)).isSameAs(holder);
    }

    @Test
    void just_calls_when_there_is_no_entity_manager_factory() {
        when(factories.getIfAvailable()).thenReturn(null);
        boundHolder(emf, requestEm);

        assertThat(scope.call(() -> "xong")).isEqualTo("xong");

        verify(requestEm, never()).close();
    }

    /** Khung "gọi thẳng" cho test dựng tay: chạy đúng lần gọi, không đụng EntityManager nào, lỗi đi qua nguyên vẹn. */
    @Test
    void the_direct_scope_only_runs_the_call_and_touches_no_entity_manager() {
        EntityManagerHolder holder = boundHolder(emf, requestEm);
        IllegalStateException failure = new IllegalStateException("hết giờ");

        assertThat(ModelCallScope.DIRECT.call(() -> "xong")).isEqualTo("xong");
        assertThatThrownBy(() -> ModelCallScope.DIRECT.call(() -> {
            throw failure;
        })).isSameAs(failure);

        verify(requestEm, never()).close();
        verify(emf, never()).createEntityManager();
        assertThat(TransactionSynchronizationManager.getResource(emf)).isSameAs(holder);
    }
}
