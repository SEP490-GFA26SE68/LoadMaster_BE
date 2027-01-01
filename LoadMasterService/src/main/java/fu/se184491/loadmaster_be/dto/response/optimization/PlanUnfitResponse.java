package fu.se184491.loadmaster_be.dto.response.optimization;

import java.util.List;

/**
 * Vì sao phương án không chứa hết kiện: {@code CANNOT_FIT} — không cách xếp nào đủ, kèm lý do đếm được;
 * {@code NOT_FOUND_IN_TIME} — chưa tìm ra trong thời gian cho phép.
 */
public record PlanUnfitResponse(String kind, List<Reason> reasons, List<Long> unplacedPackageIds) {

    /** {@code packageIds} chỉ có ở lý do của từng kiện (kiện lớn hơn thùng, không lọt cửa). */
    public record Reason(String code, List<Long> packageIds) {
    }
}
