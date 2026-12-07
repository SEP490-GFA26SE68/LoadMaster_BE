package fu.se184491.loadmaster_be.service.cargo;

import java.math.BigDecimal;

/**
 * Giới hạn của các ô số của kiện, dùng chung cho API kiện ({@code PackageRequest}) và nhập file.
 * Web kiểm cùng các số này; đổi ở đây thì đổi cả bên web.
 */
public final class PackageLimits {

    /** Dài, rộng, cao: lớn hơn 0 và không quá giá trị này (cm). */
    public static final String MAX_DIMENSION_CM = "1500";
    /** Khối lượng một kiện: lớn hơn 0 và không quá giá trị này (kg). */
    public static final String MAX_WEIGHT_KG = "20000";
    /** Tải trên tối đa (kg) và sức chịu nén mặt trên σ (kg/m²): từ 0 tới giá trị này. */
    public static final String MAX_TOP_LOAD = "50000";
    public static final String MAX_TOP_LOAD_CAPACITY_KG_M2 = "50000";

    public static final int MIN_FRAGILITY_LEVEL = 0;
    public static final int MAX_FRAGILITY_LEVEL = 5;
    public static final int MIN_PRIORITY = 0;
    public static final int MAX_PRIORITY = 5;
    public static final int MIN_LAYERS = 1;
    public static final int MAX_LAYERS = 20;

    public static final BigDecimal MAX_DIMENSION_CM_VALUE = new BigDecimal(MAX_DIMENSION_CM);
    public static final BigDecimal MAX_WEIGHT_KG_VALUE = new BigDecimal(MAX_WEIGHT_KG);
    public static final BigDecimal MAX_TOP_LOAD_VALUE = new BigDecimal(MAX_TOP_LOAD);
    public static final BigDecimal MAX_TOP_LOAD_CAPACITY_VALUE =
        new BigDecimal(MAX_TOP_LOAD_CAPACITY_KG_M2);

    private PackageLimits() {
    }
}
