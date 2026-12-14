package fu.se184491.loadmaster_be.constant.company;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

public enum Region {
    I,
    II,
    III,
    IV;

    public int monthly2027() {
        return switch (this) {
            case I -> 5_700_000;
            case II -> 5_080_000;
            case III -> 4_450_000;
            case IV -> 4_040_000;
        };
    }

    public static void requireSame(Region expected, Region actual) {
        if (expected == null || expected != actual) {
            throw new AppException(
                    ErrorCode.INVALID_INPUT, "Thiếu vùng hoặc khác vùng làm việc");
        }
    }
}
