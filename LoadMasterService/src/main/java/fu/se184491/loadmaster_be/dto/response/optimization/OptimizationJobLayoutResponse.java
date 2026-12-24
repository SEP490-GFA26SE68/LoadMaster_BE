package fu.se184491.loadmaster_be.dto.response.optimization;

import java.util.List;

/**
 * Cách xếp tốt nhất tới lúc này của một lần chạy tối ưu đang RUNNING, để màn hình vẽ thùng xe thật trong lúc chờ.
 * Không phải phương án: chưa chấm điểm, chưa lưu, có thể khác cả ba phương án A · B · C được lưu sau đó.
 *
 * @param layoutSeq số thứ tự gói trong lần chạy, từ 1; cùng số với {@code progress.layoutSeq} của phản hồi trạng thái
 * @param boxes     mỗi kiện bảy số nguyên {@code [x, y, z, dài, rộng, cao, điểm giao]}: sáu số đầu theo 0,1 cm, đã xoay,
 *                  cùng gốc và trục với {@code posX}, {@code posY}, {@code posZ} của chỗ xếp; điểm giao là số thứ tự từ 1.
 *                  Hai gói của một lần chạy giữ cùng chỗ trong mảng cho cùng một kiện
 */
public record OptimizationJobLayoutResponse(Integer layoutSeq, List<List<Integer>> boxes) {
}
