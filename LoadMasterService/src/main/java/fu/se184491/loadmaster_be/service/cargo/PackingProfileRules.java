package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.service.optimization.manual.ManualLayoutValidator;

import java.util.Set;
import java.util.TreeSet;

/**
 * Đọc một kiện như bộ giải đọc nó: hồ sơ xếp hàng riêng của kiện &gt; loại kiện &gt; mặc định — cùng luật với
 * {@code packing_profile_rules.py} và luật Review 3 của OptimizeService. Đổi luật bên đó thì đổi cả ở đây.
 *
 * <p>Sức chịu nén mặt trên, số tầng, tỷ lệ đỡ đáy, độ ưu tiên và cờ bắt buộc xếp còn cột ở cơ sở dữ liệu nhưng
 * không còn tham gia luật nào. Đơn vị cm, kg; {@code null} là "chưa khai".</p>
 */
public final class PackingProfileRules {

    /** Từ mức dễ vỡ này trở lên (thang 0–5 của hồ sơ) là dễ vỡ. */
    public static final int FRAGILE_FROM_LEVEL = 3;

    private static final Set<Integer> UPRIGHT = Set.of(0, 1);

    private PackingProfileRules() {
    }

    /**
     * Mã hướng bộ giải được dùng. Có loại kiện: hướng sinh từ công tắc xoay của
     * loại, hồ sơ chỉ thu hẹp. Không loại
     * kiện: hướng đặt của hồ sơ nếu có, không thì chỉ hướng gốc 0. Rồi áp
     * {@code upright_only} (giữ 0 và 1).
     */
    public static Set<Integer> rotations(PackageType type, CargoPackagePackingProfile profile) {
        Set<Integer> profileCodes = profile == null ? null : PackageOrientation.solverCodes(profile.getOrientation());
        Set<Integer> base;
        if (type != null) {
            base = ManualLayoutValidator.allowedRotations(Boolean.TRUE.equals(type.getRotationAllowed()),
                    Boolean.TRUE.equals(type.getAllowRotateX()), Boolean.TRUE.equals(type.getAllowRotateY()),
                    Boolean.TRUE.equals(type.getAllowRotateZ()));
        } else {
            base = profileCodes != null ? Set.of(0, 1, 2, 3, 4, 5) : Set.of(0);
        }
        Set<Integer> allowed = new TreeSet<>();
        boolean upright = profile != null && Boolean.TRUE.equals(profile.getUprightOnly());
        for (int code : base) {
            if ((profileCodes == null || profileCodes.contains(code)) && (!upright || UPRIGHT.contains(code))) {
                allowed.add(code);
            }
        }
        return allowed;
    }

    /**
     * Hồ sơ tự cho hướng đặt không: kiện không loại kiện mà có thì vẫn xoay được, không có thì bộ giải khoá ở hướng
     * gốc và báo {@code PACKAGE_TYPE_MISSING}. Cùng điều kiện với {@code profile_gives_rotations} của OptimizeService.
     * Hướng đặt sai định dạng tính là không cho hướng nào (bên đó từ chối cả lần chạy).
     */
    public static boolean givesRotations(CargoPackagePackingProfile profile) {
        return profile != null && PackageOrientation.solverCodes(profile.getOrientation()) != null;
    }

    /**
     * Hàng dễ vỡ là có / không: loại kiện khai dễ vỡ, hoặc hồ sơ mức từ {@value #FRAGILE_FROM_LEVEL}
     * trở lên (form mới gửi 3 / 0; dữ liệu cũ thang 0–5 đọc cùng luật).
     */
    public static boolean fragile(PackageType type, CargoPackagePackingProfile profile) {
        return fragile(type == null ? null : type.getIsFragile(), profile == null ? null : profile.getFragilityLevel());
    }

    /** Cùng luật, từ giá trị đọc thẳng ở bảng: cờ của loại kiện, mức của hồ sơ. */
    public static boolean fragile(Boolean typeFragile, Integer fragilityLevel) {
        return Boolean.TRUE.equals(typeFragile) || fragilityLevel != null && fragilityLevel >= FRAGILE_FROM_LEVEL;
    }

    /**
     * Tải đặt lên trên tối đa [kg]: kiện tắt xếp chồng là 0; không thì của kiện, rồi của loại kiện.
     * {@code null} là không giới hạn, 0 là không đặt gì lên trên.
     */
    public static Double maxStackKg(PackageType type, CargoPackagePackingProfile profile) {
        if (profile != null && Boolean.FALSE.equals(profile.getStackable())) {
            return 0.0;
        }
        if (profile != null && profile.getMaxTopLoadKg() != null) {
            return profile.getMaxTopLoadKg().doubleValue();
        }
        return type == null || type.getMaxStackingWeightKg() == null
                ? null
                : type.getMaxStackingWeightKg().doubleValue();
    }

    /** Không đặt gì lên trên: tắt xếp chồng, hàng dễ vỡ, hoặc tải trên tối đa bằng 0. Chưa khai gì là chồng được. */
    public static boolean nonStackable(PackageType type, CargoPackagePackingProfile profile) {
        Double maxStack = maxStackKg(type, profile);
        return fragile(type, profile) || maxStack != null && maxStack <= 0;
    }
}
