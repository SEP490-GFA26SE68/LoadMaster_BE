package fu.se184491.loadmaster_be.repository.optimization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobProgressResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobProgressResponse.Search;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Cột {@code optimization_jobs.progress} (V58, JSON khoá snake_case) do OptimizeService ghi trong lúc lần chạy đang
 * chạy; nghĩa của từng khoá: OptimizeService/docs/progress.md. Cột trống, JSON hỏng hay giai đoạn lạ thì null; khoá nào
 * thiếu hoặc sai kiểu thì riêng trường đó null — không bịa số nào.
 */
final class JobProgressJson {

    private static final Set<String> STAGES = Set.of("BUILDING", "IMPROVING", "SELECTING", "SAVING");
    private static final Set<String> ACTIVITIES = Set.of("SMALLER_VEHICLE");
    /** Một điểm của vệt: giây, số kiện, phần trăm thể tích, chiều dài đã dùng (cm). */
    private static final int TRACE_NUMBERS = 4;
    private static final ObjectMapper JSON = new ObjectMapper();

    private JobProgressJson() {
    }

    static OptimizationJobProgressResponse read(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(raw);
            String stage = node == null ? null : text(node, "stage");
            if (stage == null || !STAGES.contains(stage)) {
                return null;
            }
            return new OptimizationJobProgressResponse(stage, text(node, "algorithm"), integer(node, "layouts_tried"),
                    integer(node, "total_packages"), integer(node, "best_placed_count"),
                    number(node, "best_volume_percent"), instant(node, "updated_at"),
                    integer(node, "layouts_planned"), number(node, "best_used_length_cm"), activity(node),
                    search(node.path("search")), trace(node.path("trace")), integer(node, "layout_seq"));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String activity(JsonNode node) {
        String activity = text(node, "activity");
        return activity != null && ACTIVITIES.contains(activity) ? activity : null;
    }

    /** Chuỗi tìm kiếm đang chạy; thiếu số lượt hoặc một trong hai mốc giờ thì không có gì để vẽ, bỏ cả nhóm. */
    private static Search search(JsonNode node) {
        Integer evaluations = integer(node, "evaluations");
        Double elapsedSec = number(node, "elapsed_sec");
        Double budgetSec = number(node, "budget_sec");
        if (evaluations == null || elapsedSec == null || budgetSec == null) {
            return null;
        }
        return new Search(evaluations, elapsedSec, budgetSec, integer(node, "placed"),
                number(node, "volume_percent"), number(node, "used_length_cm"));
    }

    /** Vệt giữ nguyên dạng mảng của dịch vụ tối ưu; hỏng một điểm thì bỏ cả vệt, không vẽ nửa đường. */
    private static List<List<Number>> trace(JsonNode node) {
        List<List<Number>> points = new ArrayList<>();
        for (JsonNode point : node) {
            List<Number> numbers = new ArrayList<>(TRACE_NUMBERS);
            for (JsonNode value : point) {
                if (value.isNumber()) {
                    numbers.add(value.numberValue());
                }
            }
            if (!point.isArray() || point.size() != TRACE_NUMBERS || numbers.size() != TRACE_NUMBERS) {
                return null;
            }
            points.add(numbers);
        }
        return node.isArray() && !points.isEmpty() ? points : null;
    }

    private static String text(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isTextual() ? value.asText() : null;
    }

    private static Integer integer(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isIntegralNumber() && value.canConvertToInt() ? value.asInt() : null;
    }

    private static Double number(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isNumber() ? value.asDouble() : null;
    }

    private static Instant instant(JsonNode node, String key) {
        String value = text(node, key);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception ignored) {
            return null;
        }
    }
}
