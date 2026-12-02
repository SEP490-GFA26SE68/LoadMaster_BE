package fu.se184491.loadmaster_be.service.assistant.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Thẻ đề xuất một thao tác mà trợ lý soạn sẵn ({@code proposal} trong câu trả lời). Trợ lý không ghi gì: ứng dụng vẽ thẻ,
 * người dùng kiểm rồi bấm Xác nhận, và chính ứng dụng gọi API thao tác bằng token của người dùng. Vì vậy thẻ mang mã số
 * ({@code tripId}, {@code requirementId}) đủ để gọi API; mã này chỉ nằm trong câu trả lời gửi ứng dụng của người hỏi,
 * không bao giờ trong kết quả công cụ đưa cho mô hình.
 *
 * @param id          mã thẻ do máy chủ cấp ({@link #newId()}): ứng dụng báo kết cục của thẻ về theo mã này
 * @param type        loại thao tác, một trong {@link #TYPES}
 * @param tripName    tên chuyến ({@code Trip.tripName}, thứ màn danh sách chuyến hiển thị) để người dùng nhận ra chuyến
 *                    trên thẻ; {@code null} khi chuyến chưa đặt tên (JSON vẫn giữ khoá). Chỉ nằm trên thẻ gửi ứng dụng,
 *                    không đi vào kết quả công cụ đưa cho mô hình
 * @param backToDraft chuyến đang Đã lập kế hoạch. Xác nhận một dòng (đúng {@code assignRequirementToTrip}) làm mất công
 *                    của lần lập kế hoạch: bỏ tuyến đã tối ưu (kèm giờ đến dự kiến của các điểm giao), đưa mọi phương án
 *                    xếp của chuyến thành lỗi thời và thôi là bản duyệt ({@code markStaleByTripId}), rồi đưa chuyến về
 *                    Nháp. Phương án phải tối ưu và duyệt lại. Chuyến Nháp thì phương án xếp cũng thành lỗi thời như vậy
 *                    (và tuyến, nếu có, cũng bị bỏ), chỉ không có bước về Nháp.
 * @param items       các dòng của thẻ, tối đa {@value #MAX_ITEMS}; rỗng với năm loại thẻ một việc
 * @param details     các dòng chi tiết của thẻ một việc (mã + giá trị dạng chuỗi, xem {@link Detail}); rỗng thì không có khoá
 * @param warning     điều người dùng cần biết trước khi bấm ({@link #STALES_PLANS}, {@link #BACK_TO_DRAFT}, {@link #NO_UNDO},
 *                    {@link #USES_CREDIT}); {@code null} thì không có khoá
 * @param target      mã số của thứ thẻ tác động tới (phương án tuyến, phương án xếp hàng, đơn nhận chuyến); khoá {@code null} bỏ
 * @param creditCost  số credit của lần chạy (chỉ thẻ chạy tối ưu 3D)
 * @param creditBalance số dư credit của công ty; vắng là không giới hạn hoặc không biết
 * @param nextSteps   tên các loại thẻ máy chủ định dẫn tiếp sau thẻ này, tối đa {@value #MAX_NEXT_STEPS}
 */
public record ActionProposal(String id, String type, Long tripId, String tripCode, String tripName,
                             boolean backToDraft, List<Item> items,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Detail> details,
                             @JsonInclude(JsonInclude.Include.NON_NULL) String warning,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Target target,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Integer creditCost,
                             @JsonInclude(JsonInclude.Include.NON_NULL) Integer creditBalance,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> nextSteps) {

    /** Đưa các yêu cầu giao vào chuyến: mỗi dòng ứng với một lần {@code POST /api/trips/{tripId}/delivery-requirements/{requirementId}}. */
    public static final String ASSIGN_REQUIREMENTS = "ASSIGN_REQUIREMENTS";
    /** Tối ưu tuyến: {@code POST /api/trips/{tripId}/optimize-route}. */
    public static final String OPTIMIZE_ROUTE = "OPTIMIZE_ROUTE";
    /** Duyệt một phương án tuyến A · B · C: {@code POST /api/route-plans/{routePlanId}/approve}. */
    public static final String APPROVE_ROUTE = "APPROVE_ROUTE";
    /** Chạy tối ưu xếp hàng 3D (tốn credit): {@code POST /api/trips/{tripId}/optimize-loading}. */
    public static final String RUN_OPTIMIZATION = "RUN_OPTIMIZATION";
    /** Duyệt một phương án xếp hàng: {@code POST /api/load-plans/{loadPlanId}/approve}. */
    public static final String APPROVE_PLAN = "APPROVE_PLAN";
    /** Duyệt đơn nhận chuyến của tài xế: {@code POST /api/trips/{tripId}/claims/{claimId}/approve}. */
    public static final String APPROVE_CLAIM = "APPROVE_CLAIM";
    /** Mọi loại thẻ máy chủ biết, theo thứ tự của một kế hoạch điều phối; đây cũng là tập giá trị của {@code nextSteps}. */
    public static final List<String> TYPES = List.of(ASSIGN_REQUIREMENTS, OPTIMIZE_ROUTE, APPROVE_ROUTE, RUN_OPTIMIZATION,
            APPROVE_PLAN, APPROVE_CLAIM);
    /** Năm loại thẻ một việc: không có dòng ({@code items} rỗng), kết cục của cả thẻ là một "dòng" duy nhất. */
    private static final List<String> SINGLE_TASK_TYPES = List.of(OPTIMIZE_ROUTE, APPROVE_ROUTE, RUN_OPTIMIZATION,
            APPROVE_PLAN, APPROVE_CLAIM);

    /** Cảnh báo: xác nhận làm mọi phương án xếp hàng của chuyến thành lỗi thời. */
    public static final String STALES_PLANS = "STALES_PLANS";
    /** Cảnh báo: xác nhận đưa chuyến về Nháp. */
    public static final String BACK_TO_DRAFT = "BACK_TO_DRAFT";
    /** Cảnh báo: xác nhận không hoàn tác được. */
    public static final String NO_UNDO = "NO_UNDO";
    /** Cảnh báo: xác nhận tốn credit. */
    public static final String USES_CREDIT = "USES_CREDIT";

    public static final int MAX_ITEMS = 5;
    public static final int MAX_NEXT_STEPS = 4;
    /** Dạng của {@link #id}: {@code k_} và 22 ký tự base64url (16 byte ngẫu nhiên). */
    public static final Pattern ID_FORMAT = Pattern.compile("^k_[A-Za-z0-9_-]{22}$");

    private static final SecureRandom RANDOM = new SecureRandom();

    public ActionProposal {
        items = items == null ? List.of() : List.copyOf(items);
        details = details == null ? List.of() : List.copyOf(details);
        nextSteps = nextSteps == null ? List.of() : List.copyOf(nextSteps);
    }

    /** Thẻ đưa yêu cầu giao vào chuyến như trước khi có thẻ một việc: không chi tiết, cảnh báo, mã đích, credit hay bước tiếp. */
    public ActionProposal(String id, String type, Long tripId, String tripCode, String tripName, boolean backToDraft,
                          List<Item> items) {
        this(id, type, tripId, tripCode, tripName, backToDraft, items, List.of(), null, null, null, null, List.of());
    }

    /** Cùng thẻ với danh sách bước tiếp khác. */
    public ActionProposal withNextSteps(List<String> steps) {
        return new ActionProposal(id, type, tripId, tripCode, tripName, backToDraft, items, details, warning, target,
                creditCost, creditBalance, steps);
    }

    /** Giá trị của dòng chi tiết có mã {@code code}, hoặc {@code null} khi thẻ không có dòng đó. */
    public String detail(String code) {
        return details.stream().filter(line -> code.equals(line.code())).map(Detail::value).findFirst().orElse(null);
    }

    /** Loại thẻ một việc (không có dòng): mọi loại trừ đưa yêu cầu vào chuyến; loại lạ hay {@code null} thì không. */
    public static boolean isSingleTask(String type) {
        return type != null && SINGLE_TASK_TYPES.contains(type);
    }

    /**
     * Số "dòng" để đếm kết cục của một thẻ: số yêu cầu trên thẻ đưa yêu cầu vào chuyến, và một với thẻ một việc (ứng dụng
     * báo {@code okCount} 1 hay 0 cho cả thẻ).
     */
    public static int totalOf(String type, int itemCount) {
        return isSingleTask(type) ? 1 : itemCount;
    }

    /** Mã thẻ mới, không đoán được: người khác không thể báo kết cục cho một thẻ mà họ chưa từng nhận. */
    public static String newId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return "k_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Một yêu cầu giao trong thẻ; {@code packages} là số kiện đã nhận, tức số kiện sẽ vào chuyến (không ít hơn số dự
     * kiến, nhưng có thể nhiều hơn). Tên khách, điểm đến và hạn có thể {@code null}; JSON vẫn giữ khoá với giá trị null.
     */
    public record Item(Long requirementId, String customerName, String destination, LocalDateTime deadline,
                       Integer packages) {
    }

    /**
     * Một dòng chi tiết của thẻ một việc. Giá trị luôn là chuỗi, đúng dạng ứng dụng đọc: số nguyên không dấu phân cách,
     * {@code DISTANCE_KM} và {@code VOLUME_PERCENT} dấu chấm thập phân tối đa một chữ số lẻ, {@code DEPARTURE} giờ địa phương
     * ISO ({@code 2026-11-28T07:30:00}), {@code OBJECTIVE} tên enum thô. Giá trị không biết thì không có dòng.
     */
    public record Detail(String code, String value) {
        public static final String OPTION = "OPTION";
        public static final String OBJECTIVE = "OBJECTIVE";
        public static final String DISTANCE_KM = "DISTANCE_KM";
        public static final String DURATION_MIN = "DURATION_MIN";
        public static final String LATE_STOPS = "LATE_STOPS";
        public static final String STOPS = "STOPS";
        public static final String PACKAGES = "PACKAGES";
        public static final String VEHICLE = "VEHICLE";
        public static final String VOLUME_PERCENT = "VOLUME_PERCENT";
        public static final String PLACED = "PLACED";
        public static final String UNPLACED = "UNPLACED";
        public static final String REHANDLING = "REHANDLING";
        public static final String DRIVER = "DRIVER";
        public static final String DEPARTURE = "DEPARTURE";
    }

    /** Mã số của thứ thẻ tác động tới; khoá {@code null} không đi ra JSON. Mỗi loại thẻ chỉ mang đúng mã nó cần. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Target(Long routePlanId, Long loadPlanId, Long claimId) {

        public static Target ofRoutePlan(Long routePlanId) {
            return new Target(routePlanId, null, null);
        }

        public static Target ofLoadPlan(Long loadPlanId) {
            return new Target(null, loadPlanId, null);
        }

        public static Target ofClaim(Long claimId) {
            return new Target(null, null, claimId);
        }
    }
}
