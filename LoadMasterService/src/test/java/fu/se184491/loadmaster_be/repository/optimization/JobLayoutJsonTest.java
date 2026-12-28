package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobLayoutResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Khoá layout_seq và best_layout của optimization_jobs.progress: gói đúng dạng thì đủ kiện, hỏng một chỗ thì bỏ cả gói. */
class JobLayoutJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BOX = "[0, 0, 0, 600, 470, 400, 4]";

    @Test
    void boxesAreReadAsWrittenAndKeepTheirOrder() {
        OptimizationJobLayoutResponse layout =
                JobLayoutJson.read("2", "[" + BOX + ", [0, 470, 0, 600, 470, 400, 3]]");

        assertThat(layout.layoutSeq()).isEqualTo(2);
        assertThat(layout.boxes()).containsExactly(
                List.of(0, 0, 0, 600, 470, 400, 4), List.of(0, 470, 0, 600, 470, 400, 3));
        assertThat(JSON.writeValueAsString(layout))
                .isEqualTo("{\"layoutSeq\":2,\"boxes\":[[0,0,0,600,470,400,4],[0,470,0,600,470,400,3]]}");
    }

    /** Vẽ thiếu một kiện là vẽ sai cách xếp, nên hỏng một hàng thì coi như chưa có gói. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "null", "[]", "{}", "7", "\"x\"", "{not json",
            "[" + BOX + ", [0, 0, 0, 600, 470, 400]]",
            "[" + BOX + ", [0, 0, 0, 600, 470, 400, 4, 9]]",
            "[" + BOX + ", [0, 0, 0, 600, 470, 400, null]]",
            "[" + BOX + ", [0, 0, 0, 600, 470, 400, \"4\"]]",
            "[" + BOX + ", [0.5, 0, 0, 600, 470, 400, 4]]",
            "[" + BOX + ", [99999999999, 0, 0, 600, 470, 400, 4]]",
            "[" + BOX + ", 7]",
            "[" + BOX + ", {\"x\": 0}]"})
    void aBrokenPackageIsDroppedWhole(String boxes) {
        assertThat(JobLayoutJson.read("2", boxes)).isNull();
    }

    /** Không có số thứ tự thì web không biết đây là gói nào. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "null", "\"2\"", "1.5", "[2]", "{not json"})
    void withoutANumberThereIsNoPackage(String seq) {
        assertThat(JobLayoutJson.read(seq, "[" + BOX + "]")).isNull();
    }

    /** Gói lớn nhất dịch vụ tối ưu gửi: 600 kiện của lòng thùng dài nhất. */
    @Test
    void sixHundredBoxesStayUnder25Kilobytes() {
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            rows.add("[" + (100000 + i) + ", 23500, 26900, 11999, 11999, 11999, 25]");
        }
        OptimizationJobLayoutResponse layout = JobLayoutJson.read("2", "[" + String.join(", ", rows) + "]");

        assertThat(layout.boxes()).hasSize(600);
        int bytes = JSON.writeValueAsString(layout).getBytes(StandardCharsets.UTF_8).length;
        System.out.println("BEST LAYOUT 600 boxes bytes: " + bytes);
        assertThat(bytes).isLessThan(25 * 1024);
    }
}
