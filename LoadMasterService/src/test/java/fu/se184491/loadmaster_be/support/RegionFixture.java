package fu.se184491.loadmaster_be.support;

import fu.se184491.loadmaster_be.constant.company.Region;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

/**
 * Gán vùng làm việc cho dữ liệu test chèn bằng SQL. Từ V43 và V74, tài khoản, kho, xe, chuyến và yêu cầu giao đều có vùng; code từ
 * chối tài khoản chưa có vùng và mọi việc chéo vùng, nên cả bộ dữ liệu của một kịch bản phải nằm cùng một vùng.
 */
public final class RegionFixture {

    public static final Region REGION = Region.I;

    private static final List<String> TABLES =
            List.of("users", "company_warehouses", "vehicles", "trips", "delivery_requirements");

    private RegionFixture() {
    }

    /** Chỉ điền dòng chưa có vùng, để kịch bản chéo vùng tự đặt vùng khác. */
    public static void assignMissing(JdbcTemplate sql) {
        for (String table : TABLES) {
            sql.update("UPDATE " + table + " SET region=? WHERE region IS NULL", REGION.name());
        }
    }
}
