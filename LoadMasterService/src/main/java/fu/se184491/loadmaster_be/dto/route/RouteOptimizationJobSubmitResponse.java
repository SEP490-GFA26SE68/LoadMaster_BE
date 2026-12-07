package fu.se184491.loadmaster_be.dto.route;

/** POST tối ưu tuyến: 202, job đã ghi. `ALREADY_ACCEPTED` khi chuyến đã có job đang chờ. */
public class RouteOptimizationJobSubmitResponse {

    private final String jobUuid;
    private final String status;
    private final String messageCode;

    public RouteOptimizationJobSubmitResponse(String jobUuid, String status, String messageCode) {
        this.jobUuid = jobUuid;
        this.status = status;
        this.messageCode = messageCode;
    }

    public String getJobUuid() {
        return jobUuid;
    }

    public String getStatus() {
        return status;
    }

    public String getMessageCode() {
        return messageCode;
    }
}
