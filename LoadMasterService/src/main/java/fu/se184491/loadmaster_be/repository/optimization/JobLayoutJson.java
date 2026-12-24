package fu.se184491.loadmaster_be.repository.optimization;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobLayoutResponse;

import java.util.ArrayList;
import java.util.List;

/**
 * Hai khoá {@code layout_seq} và {@code best_layout} của cột {@code optimization_jobs.progress}: cách xếp dịch vụ tối ưu
 * gửi kèm tiến độ; nghĩa từng số: OptimizeService/docs/progress.md. Thiếu số thứ tự hay hỏng một kiện thì null — vẽ
 * thiếu một kiện là vẽ sai cách xếp.
 */
final class JobLayoutJson {

    /** Một kiện: x, y, z, dài, rộng, cao (0,1 cm) và điểm giao. */
    private static final int BOX_NUMBERS = 7;
    private static final ObjectMapper JSON = new ObjectMapper();

    private JobLayoutJson() {
    }

    static OptimizationJobLayoutResponse read(String seq, String layout) {
        if (seq == null || layout == null) {
            return null;
        }
        try {
            JsonNode number = JSON.readTree(seq);
            List<List<Integer>> boxes = boxes(JSON.readTree(layout));
            return isInt(number) && boxes != null ? new OptimizationJobLayoutResponse(number.asInt(), boxes) : null;
        } catch (JsonProcessingException broken) {
            return null;
        }
    }

    private static List<List<Integer>> boxes(JsonNode node) {
        List<List<Integer>> boxes = new ArrayList<>(node.size());
        for (JsonNode row : node) {
            List<Integer> numbers = new ArrayList<>(BOX_NUMBERS);
            for (JsonNode value : row) {
                if (isInt(value)) {
                    numbers.add(value.asInt());
                }
            }
            if (!row.isArray() || row.size() != BOX_NUMBERS || numbers.size() != BOX_NUMBERS) {
                return null;
            }
            boxes.add(numbers);
        }
        return node.isArray() && !boxes.isEmpty() ? boxes : null;
    }

    private static boolean isInt(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToInt();
    }
}
