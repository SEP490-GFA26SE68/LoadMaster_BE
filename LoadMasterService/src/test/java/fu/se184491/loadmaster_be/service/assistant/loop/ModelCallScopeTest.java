package fu.se184491.loadmaster_be.service.assistant.loop;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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

    private static EntityManager openEntityManager() {
        EntityManager em = mock(EntityManager.class);
        when(em.isOpen()).thenReturn(true);
        return em;
    }

    @BeforeEach
    void setUp() {
        when(factories.getIfAvailable()).thenReturn(emf);
        when(emf.createEntityManager()).thenReturn(freshEm);
    }

    @AfterEach
    void cleanUp() {
        TransactionSynchronizationManager.unbindResourceIfPossible(emf);
        TransactionSynchronizationManager.setActualTransactionActive(false);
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
    void a_failing_close_does_not_stop_the_model_call() {
        boundHolder(emf, requestEm);
        doThrow(new IllegalStateException("đã đóng")).when(requestEm).close();

        assertThat(scope.call(() -> "xong")).isEqualTo("xong");

        EntityManagerHolder after = (EntityManagerHolder) TransactionSynchronizationManager.getResource(emf);
        assertThat(after.getEntityManager()).isSameAs(freshEm);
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
}
