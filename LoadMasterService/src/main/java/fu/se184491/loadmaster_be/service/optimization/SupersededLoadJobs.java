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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Kết thúc các lần tối ưu xếp hàng chưa xong khi đầu vào của chúng vừa đổi: thứ tự điểm giao (kể cả khi chốt thứ tự cho chuyến Nháp),
 * hàng của chuyến, kiện hay loại kiện, xe hay thông số xe, hoặc chuyến bị huỷ. Lần chạy đó nhận việc theo dữ liệu cũ: để nó chạy
 * tiếp thì phương án về sau không mang dấu lỗi thời nên vẫn duyệt được, dù xếp theo thứ tự dỡ không còn dùng, thiếu kiện vừa
 * thêm hay cho chiếc xe khác. Job thành FAILED với mã {@link #STOP_ORDER_CHANGED} hoặc {@link #TRIP_INPUT_CHANGED} và credit được
 * hoàn; dịch vụ tối ưu chỉ ghi kết quả khi job chưa kết thúc và còn đúng lượt của nó, nên kết quả về muộn bị bỏ.
 *
 * <p>Nơi gọi phải đang giữ khoá dòng chuyến (nhận lần chạy mới cũng lấy khoá đó, nên không lần nào lọt qua). Nơi nào ghi điểm giao thì
 * gọi {@link #lockFenced} trước khi ghi, {@code end} sau đó. Phải tách hai bước vì hai kiểu job ghi kết quả theo thứ tự khoá ngược
 * nhau: job có {@code execution_generation} khoá dòng job rồi mới ghi chỗ xếp (khoá tham chiếu tới điểm giao), job kiểu cũ ghi chỗ xếp
 * trước rồi mới đổi trạng thái job. Gộp làm một thì một trong hai kiểu khoá chéo với lệnh ghi điểm giao. Phương án đã có thì đánh dấu
 * lỗi thời sau {@code end}: lần chạy vừa kịp ghi xong trong lúc chờ khoá cũng bị đánh dấu theo.
 */
@Component
@RequiredArgsConstructor
public class SupersededLoadJobs {

    /** Thứ tự điểm giao đổi, hoặc vừa được chốt. */
    public static final String STOP_ORDER_CHANGED = "STOP_ORDER_CHANGED";
    /** Hàng, kiện, loại kiện, xe hoặc thông số xe của chuyến đổi, hoặc chuyến bị huỷ. */
    public static final String TRIP_INPUT_CHANGED = "TRIP_INPUT_CHANGED";

    private static final List<OptimizationJobStatus> UNFINISHED =
            List.of(OptimizationJobStatus.PENDING, OptimizationJobStatus.RUNNING);

    private final OptimizationJobRepository jobs;
    private final LoadPlanWriteRepository loadPlans;
    private final CreditService credits;
    @PersistenceContext
    private EntityManager entityManager;

    /** Trước khi ghi điểm giao: khoá các job có {@code execution_generation} chưa xong của chuyến. */
    public void lockFenced(Long tripId) {
        jobs.findFencedByTripIdForUpdate(tripId, UNFINISHED);
    }

    /** Sau khi ghi: kết thúc mọi job chưa xong của chuyến với mã {@code reason} và hoàn credit. */
    public void end(Trip trip, String reason) {
        end(List.of(trip), reason);
    }

    /**
     * Như {@link #end(Trip, String)} cho nhiều chuyến cùng dùng một xe, một loại xe, một loại kiện hay một nhóm kiện.
     * Hoàn credit sau cùng: ai cũng khoá job trước tài khoản credit, nên không khoá thêm job nào khi đã giữ tài khoản.
     */
    public void end(Collection<Trip> trips, String reason) {
        List<Runnable> refunds = new ArrayList<>();
        for (Trip trip : trips) {
            for (OptimizationJob job : jobs.findFencedByTripIdForUpdate(trip.getId(), UNFINISHED)) {
                entityManager.refresh(job);
                // Tăng lượt chạy như khi hết hạn: tiến trình đang giữ lượt cũ không ghi được gì nữa.
                job.setExecutionGeneration(Math.addExact(job.getExecutionGeneration(), 1L));
                job.setStatus(OptimizationJobStatus.FAILED);
                job.setFailureCode(reason);
                entityManager.flush();
                refunds.add(() -> credits.refundCredit(trip.getCompany().getId(), job.getJobUuid()));
            }
            for (OptimizationJob job : jobs.findLegacyByTripId(trip.getId(), UNFINISHED)) {
                // Không khoá trước: câu UPDATE có điều kiện chờ lượt ghi kết quả đang dở, xong trước rồi thì để nguyên kết quả.
                if (loadPlans.failUnfinishedJob(job.getId(), reason) == 1) {
                    refunds.add(() -> credits.refundCredit(trip.getCompany().getId(), job.getJobUuid()));
                }
            }
        }
        refunds.forEach(Runnable::run);
    }
}
