package fu.se184491.loadmaster_be.service.assistant.loop;

import jakarta.persistence.EntityManagerFactory;
import lombok.extern.slf4j.Slf4j;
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
 * và đóng (trả kết nối); gọi xong, kể cả khi lần gọi ném lỗi, gắn lại một EntityManager mới. Cái mới là thứ
 * {@code OpenEntityManagerInViewInterceptor.afterCompletion} sẽ gỡ và đóng ở cuối request, nên OSIV vẫn đóng đúng, và
 * công cụ chạy giữa hai lần gọi vẫn đọc được quan hệ lazy của thực thể mình vừa nạp (chúng nạp bằng EntityManager mới).
 * Gỡ và gắn lại luôn đi thành cặp: việc đóng EntityManager cũ nằm trong cùng vùng bảo vệ với lần gọi mô hình. Nếu chính
 * lần gắn lại hỏng thì nó không che lỗi gốc (được {@code addSuppressed} vào lỗi của lần gọi) và không vứt câu trả lời đã
 * có (chỉ một dòng WARN với tên lớp lỗi, rồi trả kết quả); khi đó luồng không còn EntityManager nào và các lần đọc sau tự
 * mở EntityManager riêng cho từng giao dịch.
 *
 * <p>Giới hạn khi dùng:
 * <ul>
 *   <li>Chỉ đúng trên đường đồng bộ có OSIV: request chạy trọn trên một luồng servlet, từ {@code preHandle} tới
 *       {@code afterCompletion}. Không dùng cho {@code Callable}, {@code DeferredResult} hay xử lý bất đồng bộ nào khác:
 *       ở đó interceptor của OSIV tự gắn và gỡ đúng EntityManager gốc ở luồng xử lý rồi đóng chính nó, còn cái mới do khung
 *       này gắn lại thì không ai gỡ và đóng (rò rỉ cả kết nối lẫn EntityManager trên luồng).</li>
 *   <li>Thực thể đã nạp từ trước lần gọi mô hình đầu tiên (như hội thoại đang tiếp nối của {@code AssistantService}) thành
 *       detached, nên chỉ được dùng cho trường đã đọc hay cho {@code save} (merge), không đi qua quan hệ lazy chưa nạp.</li>
 *   <li>Thay đổi chưa flush mà nơi gọi làm trên EntityManager của request ngoài giao dịch, trước lần gọi, sẽ mất khi nó bị
 *       đóng: ngoài giao dịch thì không có gì flush chúng. Việc ghi phải nằm trong giao dịch riêng và xong trước lần gọi.</li>
 * </ul>
 * Trong một giao dịch ({@code isActualTransactionActive}, hay EntityManager đang đồng bộ với giao dịch) thì không đụng gì:
 * đóng EntityManager ở đó là phá giao dịch.
 */
@Slf4j
@Component
public class ModelCallScope {

    /**
     * Khung "gọi thẳng": chạy lần gọi, không đụng EntityManager nào. Cho chỗ dựng tay không có OSIV (test, công cụ chạy
     * ngoài request) để mã chạy thật không phải rẽ nhánh {@code null}: nó luôn có một khung để đi qua.
     */
    public static final ModelCallScope DIRECT = new ModelCallScope(null) {
        @Override
        public <T> T call(Supplier<T> modelCall) {
            return modelCall.get();
        }
    };

    private final ObjectProvider<EntityManagerFactory> factories;

    public ModelCallScope(ObjectProvider<EntityManagerFactory> factories) {
        this.factories = factories;
    }

    /** Chạy {@code modelCall} (một lần gọi mô hình) khi EntityManager của request đã nhả; ngoại lệ của nó đi qua nguyên vẹn. */
    public <T> T call(Supplier<T> modelCall) {
        EntityManagerFactory emf = factories.getIfAvailable();
        EntityManagerHolder requestHolder = emf == null ? null : releasableHolder(emf);
        if (requestHolder == null) {
            return modelCall.get();
        }
        // Từ lúc gỡ tới lúc gắn lại không có gì nằm ngoài try: gỡ rồi thì luôn phải gắn lại
        TransactionSynchronizationManager.unbindResource(emf);
        T answer;
        try {
            EntityManagerFactoryUtils.closeEntityManager(requestHolder.getEntityManager());
            answer = modelCall.get();
        } catch (Throwable primary) {
            bindFreshEntityManager(emf, primary);
            throw primary;
        }
        bindFreshEntityManager(emf, null);
        return answer;
    }

    /** EntityManager của request nếu nên nhả nó (đang gắn vào luồng, ngoài giao dịch), không thì {@code null}. */
    private static EntityManagerHolder releasableHolder(EntityManagerFactory emf) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || !(TransactionSynchronizationManager.getResource(emf) instanceof EntityManagerHolder holder)
                || holder.isSynchronizedWithTransaction()) {
            return null;
        }
        return holder;
    }

    /**
     * Gắn một EntityManager mới và không bao giờ ném: hỏng thì, nếu lần gọi đã ném {@code primary}, thêm lỗi này vào đó
     * ({@code addSuppressed}); không thì ghi WARN chỉ với tên lớp lỗi (lỗi có thể kèm chữ riêng), stack ở DEBUG.
     */
    private static void bindFreshEntityManager(EntityManagerFactory emf, Throwable primary) {
        try {
            TransactionSynchronizationManager.bindResource(emf, new EntityManagerHolder(emf.createEntityManager()));
        } catch (RuntimeException failure) {
            if (primary != null) {
                primary.addSuppressed(failure);
                return;
            }
            log.warn("Không gắn lại được EntityManager của request sau lần gọi mô hình, vẫn trả kết quả: {}",
                    failure.getClass().getSimpleName());
            log.debug("Chi tiết lỗi gắn lại EntityManager của request", failure);
        }
    }
}
