package fu.se184491.loadmaster_be.dto.request.optimization;

/**
 * Thân tuỳ chọn của {@code POST /api/trips/{tripId}/optimize-loading}.
 * {@code keepPinsFromPlanId}: giữ nguyên các kiện đã ghim của phương án này (cùng chuyến) trong cả ba phương án
 * của lần chạy; vắng là lần chạy bình thường.
 * {@code rerun}: "Chạy lại tối ưu" — máy chủ tự sinh seed mới để ba phương án khác lần trước; chỉ khi chuyến Đã lập kế
 * hoạch và đã có phương án còn hiệu lực, giá {@code RERUN_OPTIMIZATION_CREDIT_COST}. Không gửi cùng {@code keepPinsFromPlanId}.
 */
public record OptimizeLoadingRequest(Long keepPinsFromPlanId, Boolean rerun) {

    /** Thân có {@code "rerun": true}. */
    public boolean isRerun() {
        return Boolean.TRUE.equals(rerun);
    }
}
