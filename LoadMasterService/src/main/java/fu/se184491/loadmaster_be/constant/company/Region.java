package fu.se184491.loadmaster_be.constant.company;

import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;

public enum Region {
    I,
    II,
    III,
    IV;

    public static void requireSame(Region expected, Region actual) {
        if (expected == null || expected != actual) {
            throw new AppException(
                    ErrorCode.INVALID_INPUT, "Thiếu vùng hoặc khác vùng làm việc");
        }
    }
}
