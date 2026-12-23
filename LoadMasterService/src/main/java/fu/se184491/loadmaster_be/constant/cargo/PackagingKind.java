package fu.se184491.loadmaster_be.constant.cargo;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

/**
 * Bao bì ngoài của kiện, khai tuỳ chọn ở form kiện; trống là chưa khai. Chỉ để khung 3D vẽ đúng mặt kiện: bộ tối ưu không
 * đọc. Cột {@code packages.packaging_kind} (V79) kiểm đúng sáu giá trị này.
 */
public enum PackagingKind {
    /** Thùng carton 3 lớp. */
    CARTON_3PLY,
    /** Thùng carton 5 lớp. */
    CARTON_5PLY,
    /** Thùng gỗ. */
    WOOD_CRATE,
    /** Hàng trên pallet. */
    PALLET,
    /** Thùng xốp. */
    FOAM_BOX,
    /** Bao, túi mềm. */
    SOFT_BAG;

    /**
     * Bao bì nêu trong yêu cầu; {@code null} là không nêu. Tên khác sáu tên trên bị từ chối 400, kể cả chuỗi trống: coi
     * chuỗi trống là "không nêu" thì người sửa kiện tưởng đã xoá mà giá trị cũ vẫn còn.
     */
    public static PackagingKind of(String name) {
        if (name == null) {
            return null;
        }
        try {
            return valueOf(name);
        } catch (IllegalArgumentException e) {
            throw new AppException(ErrorCode.PACKAGE_PACKAGING_KIND_INVALID);
        }
    }
}
