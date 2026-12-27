package fu.se184491.loadmaster_be.repository.optimization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import fu.se184491.loadmaster_be.dto.response.optimization.PlanMetricsResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlanUnfitResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Hai cột JSON của phương án do dịch vụ tối ưu ghi (khoá snake_case):
 * <ul>
 *   <li>{@code load_plans.plan_score} — tên phương án, đủ kiện hay không, bảng chỉ số và lý do thiếu kiện. Cột giữ tên của
 *       V57 (trước đây chứa điểm J); chỉ JSON mang {@code "schema": "r3"} mới được đọc, phương án cũ coi như không có.</li>
 *   <li>{@code package_placements.reason_codes} — lý do đặt của chỗ xếp.</li>
 * </ul>
 * Cột trống, JSON hỏng hay trường sai kiểu thì null — không bịa số nào.
 */
final class PlanIndicatorsJson {

    private static final String SCHEMA = "r3";
    private static final Set<String> PLAN_TYPES = Set.of("GON_NHAT", "GOM_DIEM_GIAO", "VUNG_NHAT");
    private static final Indicators NONE = new Indicators(null, null, null, null, null);
    private static final ObjectMapper JSON = new ObjectMapper();

    private PlanIndicatorsJson() {
    }

    record Indicators(String planType, Boolean complete, PlanMetricsResponse planMetrics, PlanUnfitResponse unfit,
                      Boolean alternative) {
    }

    static Indicators indicators(String raw) {
        JsonNode node = parse(raw);
        if (node == null || !node.isObject() || !SCHEMA.equals(text(node, "schema"))) {
            return NONE;
        }
        String planType = text(node, "plan_name");
        return new Indicators(planType != null && PLAN_TYPES.contains(planType) ? planType : null, bool(node, "complete"),
                metrics(node.get("plan_metrics")), unfit(node.get("unfit")), bool(node, "alternative"));
    }

    /** JSON của bản dựng từ chỉnh tay: giữ tên phương án nguồn, không có chỉ số vì cách xếp đã khác lần tối ưu. */
    static String withoutMetrics(String planType, boolean complete) {
        ObjectNode node = JSON.createObjectNode();
        node.put("schema", SCHEMA);
        node.put("plan_name", planType);
        node.put("complete", complete);
        node.putNull("plan_metrics");
        node.putNull("unfit");
        return node.toString();
    }

    /** Mã lý do đặt theo thứ tự đã lưu; cột trống là null (khác danh sách rỗng: phương án không có lý do). */
    static List<String> reasonCodes(String raw) {
        return texts(parse(raw));
    }

    private static PlanMetricsResponse metrics(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new PlanMetricsResponse(number(node, "used_length_cm"), number(node, "used_length_ratio"),
                number(node, "volume_fill"), number(node, "weight_fill"), integer(node, "packed_count"),
                integer(node, "total_count"), number(node, "stop_overlap_cm"), number(node, "weight_height_kgcm"),
                number(node, "min_support_ratio"), objects(node.get("stops"), PlanIndicatorsJson::stop),
                objects(node.get("package_types"), PlanIndicatorsJson::packageType), restraint(node.get("restraint")),
                reference(node.path("reference")));
    }

    private static PlanMetricsResponse.Stop stop(JsonNode node) {
        JsonNode order = node.get("unload_order");
        return new PlanMetricsResponse.Stop(id(node.get("stop_id")), null, integer(node, "stop_index"),
                integer(node, "package_count"), number(node, "volume_cm3"), number(node, "weight_kg"),
                number(node, "x_start_cm"), number(node, "x_end_cm"), number(node, "farthest_from_door_cm"),
                order != null && order.isArray() ? ids(order) : null);
    }

    private static PlanMetricsResponse.PackageType packageType(JsonNode node) {
        return new PlanMetricsResponse.PackageType(id(node.get("package_type_id")), null, integer(node, "package_count"),
                integer(node, "on_floor_count"), integer(node, "upper_count"), number(node, "max_top_load_kg"),
                number(node, "top_load_limit_kg"), number(node, "max_load_ratio"), number(node, "min_support_ratio"));
    }

    private static PlanMetricsResponse.Restraint restraint(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new PlanMetricsResponse.Restraint(integer(node, "loose_count"), integer(node, "tip_count"),
                integer(node, "slide_count"),
                objects(node.get("packages"), item -> new PlanMetricsResponse.RestraintPackage(id(item.get("package_id")),
                        textsOrEmpty(item.get("tips_when")), textsOrEmpty(item.get("slides_when")))),
                number(node, "braking_g"), number(node, "cornering_g"), number(node, "friction"),
                number(node, "max_gap_cm"), bool(node, "friction_assumed"));
    }

    private static PlanMetricsResponse.Reference reference(JsonNode node) {
        return new PlanMetricsResponse.Reference(number(node, "cog_x_cm"), number(node, "cog_y_cm"),
                number(node, "cog_z_cm"), number(node, "front_axle_kg"), number(node, "rear_axle_kg"));
    }

    private static PlanUnfitResponse unfit(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new PlanUnfitResponse(text(node, "kind"),
                objects(node.get("reasons"), item -> new PlanUnfitResponse.Reason(text(item, "code"),
                        ids(item.get("package_ids")))),
                ids(node.get("unplaced_package_ids")));
    }

    private static JsonNode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return JSON.readTree(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static <T> List<T> objects(JsonNode array, Function<JsonNode, T> read) {
        List<T> found = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode item : array) {
                if (item.isObject()) {
                    found.add(read.apply(item));
                }
            }
        }
        return List.copyOf(found);
    }

    /** Dịch vụ tối ưu ghi mã dạng chuỗi; mã không phải số nguyên dương thì bỏ. */
    private static List<Long> ids(JsonNode array) {
        List<Long> found = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode item : array) {
                Long id = id(item);
                if (id != null) {
                    found.add(id);
                }
            }
        }
        return List.copyOf(found);
    }

    private static Long id(JsonNode value) {
        return value != null && value.asText().matches("[1-9][0-9]{0,17}") ? Long.valueOf(value.asText()) : null;
    }

    private static List<String> textsOrEmpty(JsonNode array) {
        List<String> found = texts(array);
        return found == null ? List.of() : found;
    }

    private static List<String> texts(JsonNode array) {
        if (array == null || !array.isArray()) {
            return null;
        }
        List<String> found = new ArrayList<>();
        for (JsonNode item : array) {
            if (item.isTextual() && !item.asText().isBlank()) {
                found.add(item.asText().trim());
            }
        }
        return List.copyOf(found);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static Double number(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isNumber() ? value.asDouble() : null;
    }

    private static Integer integer(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isIntegralNumber() && value.canConvertToInt() ? value.asInt() : null;
    }

    private static Boolean bool(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isBoolean() ? value.asBoolean() : null;
    }
}
