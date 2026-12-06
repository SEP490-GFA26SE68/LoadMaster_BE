package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.service.optimization.manual.ManualLayoutValidator;

import java.util.Set;
import java.util.TreeSet;

/**
 * Hồ sơ xếp hàng riêng của kiện &gt; loại kiện &gt; mặc định cũ — chép đúng {@code packing_profile_rules.py} của
 * OptimizeService, để LoadMasterService đọc một kiện như bộ giải đọc nó. Đổi luật bên đó thì đổi cả ở đây.
 *
 * <p>Đơn vị cm, kg; σ là kg/m². {@code null} là "chưa khai".</p>
 */
public final class PackingProfileRules {

    /** Từ mức dễ vỡ này trở lên (thang 0–5 của hồ sơ) là dễ vỡ. */
    public static final int FRAGILE_FROM_LEVEL = 3;

    private static final Set<Integer> UPRIGHT = Set.of(0, 1);

    private PackingProfileRules() {
    }

    /**
     * Mã hướng bộ giải được dùng. Có loại kiện: hướng sinh từ công tắc xoay của loại, hồ sơ chỉ thu hẹp. Không loại
     * kiện: hướng đặt của hồ sơ nếu có, không thì chỉ hướng gốc 0. Rồi áp {@code upright_only} (giữ 0 và 1).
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

    public static boolean fragile(PackageType type, CargoPackagePackingProfile profile) {
        if (profile != null && profile.getFragilityLevel() != null) {
            return profile.getFragilityLevel() >= FRAGILE_FROM_LEVEL;
        }
        return type != null && Boolean.TRUE.equals(type.getIsFragile());
    }

    /** Tải chồng tối đa [kg] (HC-07). */
    public static Double maxStackKg(PackageType type, CargoPackagePackingProfile profile, double weightKg) {
        Double value;
        if (profile != null && Boolean.FALSE.equals(profile.getStackable())) {
            value = 0.0;
        } else if (profile != null && profile.getMaxTopLoadKg() != null) {
            value = profile.getMaxTopLoadKg().doubleValue();
        } else if (type != null && type.getMaxStackingWeightKg() != null) {
            value = type.getMaxStackingWeightKg().doubleValue();
        } else {
            value = null;
        }
        Double cap = layersCapKg(profile, weightKg);
        if (value == null || cap == null) {
            return value; // không dùng toán tử ?: — nhánh Math.min làm cả biểu thức thành double và mở hộp null
        }
        return Math.min(value, cap);
    }

    /** σ [kg/m²] (H7), trước khi bộ kiểm đổi "dễ vỡ" hay tải chồng thành σ. */
    public static Double sigma(PackageType type, CargoPackagePackingProfile profile, double lengthCm, double widthCm,
                               double weightKg) {
        double areaM2 = lengthCm * widthCm / 1e4;
        Double value;
        if (profile != null && profile.getTopLoadCapacityKgM2() != null) {
            value = profile.getTopLoadCapacityKgM2().doubleValue();
        } else if (profile != null && Boolean.FALSE.equals(profile.getStackable())) {
            value = 0.0;
        } else if (profile != null && profile.getFragilityLevel() != null
                && profile.getFragilityLevel() >= FRAGILE_FROM_LEVEL) {
            value = 0.0;
        } else if (profile != null && profile.getMaxTopLoadKg() != null && areaM2 > 0) {
            value = profile.getMaxTopLoadKg().doubleValue() / areaM2;
        } else if (type != null && type.getTopLoadCapacityKgM2() != null) {
            value = type.getTopLoadCapacityKgM2().doubleValue();
        } else {
            value = null;
        }
        Double cap = layersCapKg(profile, weightKg);
        if (value == null || cap == null || areaM2 <= 0) {
            return value;
        }
        return Math.min(value, cap / areaM2);
    }

    /**
     * Kiện đã được khai rõ là không chịu hàng đè: σ bằng 0 hoặc tải chồng bằng 0 sau luật ưu tiên (gồm
     * {@code stackable = false}, tải trên tối đa 0, {@code max_layers = 1}, mức dễ vỡ từ 3), hoặc dễ vỡ mà không có σ
     * dương. Kiện chưa khai gì bộ giải cũng không cho đè, nhưng không tính ở đây để không chặn nhầm dữ liệu cũ.
     */
    public static boolean nonStackable(PackageType type, CargoPackagePackingProfile profile, double lengthCm,
                                       double widthCm, double weightKg) {
        Double sigma = sigma(type, profile, lengthCm, widthCm, weightKg);
        Double maxStack = maxStackKg(type, profile, weightKg);
        if (isZero(sigma) || isZero(maxStack)) {
            return true;
        }
        return fragile(type, profile) && (sigma == null || sigma <= 0);
    }

    /** (max_layers − 1) × khối lượng của chính kiện; {@code null} khi hồ sơ không khai max_layers. */
    private static Double layersCapKg(CargoPackagePackingProfile profile, double weightKg) {
        if (profile == null || profile.getMaxLayers() == null) {
            return null;
        }
        return Math.max(profile.getMaxLayers() - 1, 0) * Math.max(weightKg, 0.0);
    }

    private static boolean isZero(Double value) {
        return value != null && value <= 0;
    }
}
