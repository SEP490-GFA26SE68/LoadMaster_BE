package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanWriteRepository;
import fu.se184491.loadmaster_be.repository.optimization.OptimizationJobRepository;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Kết thúc các lần tối ưu xếp hàng chưa xong khi thứ tự điểm giao của chuyến vừa đổi, hay khi chốt thứ tự cho chuyến Nháp.
 * Lần chạy đó nhận việc theo thứ tự hoặc hàng cũ: để nó chạy tiếp thì phương án về sau không mang dấu lỗi thời nên vẫn duyệt được,
 * dù xếp theo thứ tự dỡ không còn dùng hay thiếu kiện vừa thêm. Job thành FAILED
 * với mã {@link #STOP_ORDER_CHANGED} và credit được hoàn; dịch vụ tối ưu chỉ ghi kết quả khi job chưa kết thúc và còn đúng lượt
 * của nó, nên kết quả về muộn bị bỏ.
 *
 * <p>Nơi gọi phải đang giữ khoá dòng chuyến (nhận lần chạy mới cũng lấy khoá đó, nên không lần nào lọt qua), và gọi
 * {@link #lockFenced} trước khi đánh số lại điểm giao, {@link #end} sau đó. Phải tách hai bước vì hai kiểu job ghi kết quả theo thứ
 * tự khoá ngược nhau: job có {@code execution_generation} khoá dòng job rồi mới ghi chỗ xếp (khoá tham chiếu tới điểm giao), job
 * kiểu cũ ghi chỗ xếp trước rồi mới đổi trạng thái job. Gộp làm một thì một trong hai kiểu khoá chéo với lệnh đổi thứ tự.
 */
@Component
@RequiredArgsConstructor
public class SupersededLoadJobs {

    public static final String STOP_ORDER_CHANGED = "STOP_ORDER_CHANGED";

    private static final List<OptimizationJobStatus> UNFINISHED =
            List.of(OptimizationJobStatus.PENDING, OptimizationJobStatus.RUNNING);

    private final OptimizationJobRepository jobs;
    private final LoadPlanWriteRepository loadPlans;
    private final CreditService credits;
    @PersistenceContext
    private EntityManager entityManager;

    /** Trước khi đánh số lại điểm giao: khoá các job có {@code execution_generation} chưa xong của chuyến. */
    public void lockFenced(Long tripId) {
        jobs.findFencedByTripIdForUpdate(tripId, UNFINISHED);
    }

    /** Sau khi đánh số lại điểm giao: kết thúc mọi job chưa xong của chuyến và hoàn credit. */
    public void end(Trip trip) {
        for (OptimizationJob job : jobs.findFencedByTripIdForUpdate(trip.getId(), UNFINISHED)) {
            entityManager.refresh(job);
            // Tăng lượt chạy như khi hết hạn: tiến trình đang giữ lượt cũ không ghi được gì nữa.
            job.setExecutionGeneration(Math.addExact(job.getExecutionGeneration(), 1L));
            job.setStatus(OptimizationJobStatus.FAILED);
            job.setFailureCode(STOP_ORDER_CHANGED);
            entityManager.flush();
            credits.refundCredit(trip.getCompany().getId(), job.getJobUuid());
        }
        for (OptimizationJob job : jobs.findLegacyByTripId(trip.getId(), UNFINISHED)) {
            // Không khoá trước: câu UPDATE có điều kiện chờ lượt ghi kết quả đang dở, xong trước rồi thì để nguyên kết quả.
            if (loadPlans.failUnfinishedJob(job.getId(), STOP_ORDER_CHANGED) == 1) {
                credits.refundCredit(trip.getCompany().getId(), job.getJobUuid());
            }
        }
    }
}
