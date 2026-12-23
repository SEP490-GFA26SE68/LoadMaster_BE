package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.constant.cargo.PackagingKind;

/**
 * Dấu hàng của một kiện trong phản hồi chỗ xếp. Planner, kho và tài xế đọc cùng luật này, nên cùng một kiện mang cùng
 * một dấu ở cả ba màn.
 *
 * <p>Phản hồi nhân theo số kiện nên chỉ mang thứ có thật: {@code fragile} và {@code keepUpright} là {@code true} hoặc
 * vắng, không bao giờ {@code false}. Có {@code handlingClass} là máy chủ đã đọc dấu của kiện; vắng cả ba là chỗ xếp
 * không còn kiện.</p>
 *
 * @param handlingClass tên của {@link HandlingClass}
 * @param fragile       hàng dễ vỡ: loại hàng là dễ vỡ, hoặc theo luật của bộ giải ({@link PackingProfileRules#fragile})
 * @param keepUpright   hồ sơ xếp khai giữ thẳng đứng
 * @param packagingKind tên của {@link PackagingKind} đã khai ở kiện; chưa khai thì vắng, không đoán
 */
public record CargoMarks(String handlingClass, Boolean fragile, Boolean keepUpright, String packagingKind) {

    /**
     * Từ giá trị đọc thẳng ở bảng: loại hàng của kiện, cờ dễ vỡ của loại kiện, mức dễ vỡ và cờ giữ thẳng đứng của hồ sơ
     * xếp. Nơi gọi không phải nạp loại kiện hay hồ sơ của từng kiện.
     */
    public static CargoMarks of(String handlingClass, Boolean typeFragile, Integer fragilityLevel, Boolean uprightOnly,
                                String packagingKind) {
        if (handlingClass == null) {
            return new CargoMarks(null, null, null, null);
        }
        boolean fragile = HandlingClass.FRAGILE.name().equals(handlingClass)
                || PackingProfileRules.fragile(typeFragile, fragilityLevel);
        return new CargoMarks(handlingClass, fragile ? Boolean.TRUE : null,
                Boolean.TRUE.equals(uprightOnly) ? Boolean.TRUE : null, packagingKind);
    }
}
