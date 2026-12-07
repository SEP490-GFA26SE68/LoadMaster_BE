package fu.se184491.loadmaster_be.constant.route;

/** Trạng thái job tối ưu tuyến: Postgres là nguồn sự thật; Kafka chỉ là bus. */
public enum RouteOptimizationJobStatus {
    PENDING,
    RUNNING,
    RETRY,
    COMPLETED,
    FAILED,
    CANCELLED
}
