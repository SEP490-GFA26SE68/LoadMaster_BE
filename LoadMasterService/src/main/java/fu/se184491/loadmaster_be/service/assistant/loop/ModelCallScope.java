package fu.se184491.loadmaster_be.service.assistant.loop;

import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.function.Supplier;

/**
 * Khung chạy một lần gọi mô hình: trong lúc chờ, request không giữ kết nối DB.
 *
 * <p>{@code spring.jpa.open-in-view: true} (giữ có chủ ý) gắn một EntityManager vào luồng của request. Spring ORM cấu
 * hình Hibernate ở chế độ {@code DELAYED_ACQUISITION_AND_HOLD}: giao dịch đọc đầu tiên lấy một kết nối Hikari và EntityManager
 * giữ nó tới khi bị đóng, tức hết request. Một lượt hỏi gọi mô hình nhiều lần, tổng tới {@code turnTimeoutSeconds}, nên
 * mỗi lượt chiếm một trong vài kết nối của pool suốt thời gian đó.
 *
 * <p>Ngay trước lần gọi, nếu luồng có EntityManager của request và không có giao dịch nào đang chạy thì gỡ nó khỏi luồng
 * và đóng (trả kết nối); gọi xong, trong {@code finally}, gắn lại một EntityManager mới. Cái mới là thứ
 * {@code OpenEntityManagerInViewInterceptor.afterCompletion} sẽ gỡ và đóng ở cuối request, nên OSIV vẫn đóng đúng, và
 * công cụ chạy giữa hai lần gọi vẫn đọc được quan hệ lazy của thực thể mình vừa nạp (chúng nạp bằng EntityManager mới).
 * Hệ quả duy nhất: thực thể đã nạp từ trước lần gọi mô hình đầu tiên (như hội thoại đang tiếp nối của
 * {@code AssistantService}) thành detached, nên chỉ được dùng cho trường đã đọc hay cho {@code save} (merge), không đi
 * qua quan hệ lazy chưa nạp. Trong một giao dịch ({@code isActualTransactionActive}, hay EntityManager đang đồng bộ với
 * giao dịch) thì không đụng gì: đóng EntityManager ở đó là phá giao dịch.
 */
@Component
public class ModelCallScope {

    private final ObjectProvider<EntityManagerFactory> factories;

    public ModelCallScope(ObjectProvider<EntityManagerFactory> factories) {
        this.factories = factories;
    }

    /** Chạy {@code modelCall} (một lần gọi mô hình) khi EntityManager của request đã nhả; ngoại lệ của nó đi qua nguyên vẹn. */
    public <T> T call(Supplier<T> modelCall) {
        EntityManagerFactory emf = factories.getIfAvailable();
        if (emf == null || !releaseRequestEntityManager(emf)) {
            return modelCall.get();
        }
        try {
            return modelCall.get();
        } finally {
            bindFreshEntityManager(emf);
        }
    }

    /** {@code true} khi đã gỡ và đóng EntityManager của request (nơi gọi phải gắn lại cái mới). */
    private static boolean releaseRequestEntityManager(EntityManagerFactory emf) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || !(TransactionSynchronizationManager.getResource(emf) instanceof EntityManagerHolder holder)
                || holder.isSynchronizedWithTransaction()) {
            return false;
        }
        TransactionSynchronizationManager.unbindResource(emf);
        EntityManagerFactoryUtils.closeEntityManager(holder.getEntityManager());
        return true;
    }

    private static void bindFreshEntityManager(EntityManagerFactory emf) {
        TransactionSynchronizationManager.bindResource(emf, new EntityManagerHolder(emf.createEntityManager()));
    }
}
