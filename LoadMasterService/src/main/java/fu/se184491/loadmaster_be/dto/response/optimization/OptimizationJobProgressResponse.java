package fu.se184491.loadmaster_be.dto.response.optimization;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * Tiến độ sống của một lần chạy tối ưu đang RUNNING (optimization_jobs.progress, V58; OptimizeService ghi).
 * Sáu trường cuối chỉ có trong phản hồi khi đã có giá trị; dịch vụ tối ưu bản cũ không ghi chúng.
 *
 * @param stage             BUILDING (các lượt EP + DBLF đầu) | IMPROVING (Lumo / EP_LUMO / GA / SA) | SELECTING (chọn ba
 *                          phương án A · B · C) | SAVING (kiểm lại và lưu kết quả)
 * @param algorithm         mã PlanAlgorithm đang chạy; null ở SELECTING / SAVING
 * @param layoutsTried      số cách xếp đã dựng xong tới lúc này
 * @param totalPackages     số kiện của bài toán
 * @param bestPlacedCount   số kiện xếp được nhiều nhất trong các cách xếp đã xong; null khi chưa có cách nào
 * @param bestVolumePercent tỷ lệ lấp đầy thể tích cao nhất (0–100) trong các cách xếp đã xong; null khi chưa có
 * @param updatedAt         lúc snapshot được ghi
 * @param layoutsPlanned    số cách xếp dự định dựng ở bước BUILDING
 * @param bestUsedLengthCm  chiều dài thùng đã dùng của cách xếp tốt nhất đã qua kiểm
 * @param activity          việc làm thêm trong giai đoạn hiện tại: SMALLER_VEHICLE (đang thử xe nhỏ hơn)
 * @param search            số đang chạy của chuỗi tìm kiếm (IMPROVING); giữ số cuối sau khi chuỗi dừng
 * @param trace             tối đa 40 điểm {@code [giây, số kiện, lấp đầy %, chiều dài đã dùng cm]} theo thời gian; bốn số
 *                          của một điểm thuộc cùng một cách xếp
 * @param layoutSeq         số thứ tự (từ 1) của cách xếp đang có ở {@code GET …/optimization-jobs/{jobId}/best-layout};
 *                          đổi số là có gói mới. Vắng khi chưa có gói, hay công tắc của dịch vụ tối ưu tắt
 */
public record OptimizationJobProgressResponse(String stage, String algorithm, Integer layoutsTried,
                                              Integer totalPackages, Integer bestPlacedCount,
                                              Double bestVolumePercent, Instant updatedAt,
                                              @JsonInclude(JsonInclude.Include.NON_NULL) Integer layoutsPlanned,
                                              @JsonInclude(JsonInclude.Include.NON_NULL) Double bestUsedLengthCm,
                                              @JsonInclude(JsonInclude.Include.NON_NULL) String activity,
                                              @JsonInclude(JsonInclude.Include.NON_NULL) Search search,
                                              @JsonInclude(JsonInclude.Include.NON_NULL) List<List<Number>> trace,
                                              @JsonInclude(JsonInclude.Include.NON_NULL) Integer layoutSeq) {

    /**
     * @param evaluations   số cách xếp chuỗi đã thử
     * @param elapsedSec    giây đã chạy của chuỗi
     * @param budgetSec     giây chuỗi được phép chạy
     * @param placed        số kiện của cách tốt nhất chuỗi đang giữ (chưa qua kiểm); ba số cuối vắng khi chưa có cách nào
     * @param volumePercent lấp đầy thể tích (0–100) của cách đó
     * @param usedLengthCm  chiều dài thùng đã dùng của cách đó
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Search(Integer evaluations, Double elapsedSec, Double budgetSec, Integer placed,
                         Double volumePercent, Double usedLengthCm) {
    }
}
