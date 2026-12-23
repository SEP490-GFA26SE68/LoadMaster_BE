package fu.se184491.loadmaster_be.dto.response.warehouse;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Một bước xếp của phiên xếp. Toạ độ và kích thước: cm, đã áp hướng xoay.
 *
 * <p>{@code qrToken}, {@code packageCode}, {@code trackingBarcode} để kho đối chiếu kiện bằng quét
 * hoặc gõ mã; {@code stopId} / {@code stopSequence} / {@code stopName} là điểm giao thật của kiện
 * (qua yêu cầu giao). {@code status}: {@code CONFIRMED} (đã xác nhận), {@code DEVIATION} (đã ghi sai
 * lệch) hoặc {@code PENDING} (chưa xử lý).</p>
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlacementStepResponse {

    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String STATUS_DEVIATION = "DEVIATION";
    public static final String STATUS_PENDING = "PENDING";
    /** Kiện hỏng bị bỏ lại kho: vị trí này tính là đã xử lý, kiện không lên xe. */
    public static final String STATUS_DAMAGED = "DAMAGED";

    private Long placementId;
    private Long packageId;
    private String packageName;
    private String packageCode;
    private String trackingBarcode;
    private String qrToken;
    private Integer posX;
    private Integer posY;
    private Integer posZ;
    private Integer packedLength;
    private Integer packedWidth;
    private Integer packedHeight;
    private Integer rotation;
    /** Khối lượng kiện (kg): khối lượng thực tế, không có thì khối lượng của loại kiện. */
    private BigDecimal weightKg;
    private Integer sequence;
    private Long stopId;
    private Integer stopSequence;
    private String stopName;
    private String status;

    /** Kiện đã vào khu chờ (soạn hàng) của chuyến. */
    private Boolean staged;
    /** {@code QR}, {@code CODE} hoặc {@code MANUAL}; null khi chưa soạn. */
    private String stagingMethod;
    /** Báo thiếu mới nhất còn hiệu lực: {@code OPEN} (chờ điều phối) hoặc {@code KEEP_SEARCHING}; null khi không có. */
    private String shortageStatus;
    /** Xác nhận tay của kho mới nhất với kiện này ({@code PENDING}, {@code APPROVED}, {@code REJECTED}); null khi không có. */
    private String manualStatus;
    /** Bước của xác nhận tay đó: {@code STAGING} hoặc {@code LOADING}. */
    private String manualStep;
    /** Lý do từ chối của điều phối viên, khi {@code manualStatus} là {@code REJECTED}. */
    private String manualRejectReason;

    /**
     * Dấu hàng của kiện, luật ở {@code CargoMarks}: loại hàng, dễ vỡ, giữ thẳng đứng. Không có dấu thì vắng khoá; bước kế
     * tiếp trả riêng sau một lần xác nhận không mang dấu (màn đọc dấu từ phiên).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String handlingClass;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean fragile;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean keepUpright;
    /** Bao bì đã khai của kiện (tên {@code PackagingKind}); chưa khai thì vắng khoá. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String packagingKind;
}
