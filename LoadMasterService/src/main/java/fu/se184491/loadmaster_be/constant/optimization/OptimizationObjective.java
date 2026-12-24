package fu.se184491.loadmaster_be.constant.optimization;

/**
 * Mục tiêu của job và của phương án do bản tối ưu cũ tạo ra (cột {@code objective}, CHECK ở V32). Giữ để đọc dữ liệu
 * đã lưu; phương án bây giờ nhận ra bằng tên phương án ({@code planType}), không bằng mục tiêu.
 */
public enum OptimizationObjective { MAX_VOLUME, AXLE_BALANCE, MIN_REHANDLING }
