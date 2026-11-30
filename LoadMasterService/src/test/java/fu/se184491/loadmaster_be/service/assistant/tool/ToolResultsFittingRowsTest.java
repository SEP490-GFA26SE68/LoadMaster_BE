package fu.se184491.loadmaster_be.service.assistant.tool;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ToolResults#fittingRows}: số dòng đầu của một trang mà {@link ToolResults#json} thật sự gửi đi, để công cụ cấp ký
 * hiệu cho đúng những dòng đó.
 */
class ToolResultsFittingRowsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Row(int n, String text) {
    }

    private static List<Row> rows(int count, int textLength) {
        return IntStream.range(0, count).mapToObj(i -> new Row(i, "x".repeat(textLength))).toList();
    }

    private static int sent(ToolPage<?> page) {
        JsonNode out = JSON.readTree(ToolResults.json(page));
        return out.get("rows").size();
    }

    @Test
    void aPageThatFitsKeepsEveryRow() {
        ToolPage<Row> page = ToolResults.list(rows(5, 20), 5);

        assertThat(ToolResults.fittingRows(page)).isEqualTo(5);
        assertThat(sent(page)).isEqualTo(5);
    }

    @Test
    void aPageTooLongForTheLimitKeepsTheLeadingRowsThatFit() {
        ToolPage<Row> page = ToolResults.list(rows(30, 500), 30);

        int fitting = ToolResults.fittingRows(page);

        assertThat(fitting).isBetween(1, 29);
        assertThat(fitting).as("đúng số dòng json() gửi đi").isEqualTo(sent(page));
        assertThat(ToolResults.json(page)).hasSizeLessThanOrEqualTo(ToolResults.MAX_CHARS);
    }

    @Test
    void itAgreesWithJsonForEveryRowLengthAndEveryRowCount() {
        for (int length : new int[]{1, 50, 200, 700, 1500, 3000}) {
            for (int count = 0; count <= 30; count += 3) {
                ToolPage<Row> page = ToolResults.list(rows(count, length), count + 12);

                assertThat(ToolResults.fittingRows(page)).as("%d dòng dài %d", count, length).isEqualTo(sent(page));
            }
        }
    }

    @Test
    void aPageAlreadyMarkedTruncatedStillCountsTheRowsThatFit() {
        ToolPage<Row> page = new ToolPage<>(100, 3, rows(3, 20), true);

        assertThat(ToolResults.fittingRows(page)).isEqualTo(3);
    }

    @Test
    void anEmptyOrNullRowListFitsZeroRows() {
        assertThat(ToolResults.fittingRows(ToolResults.list(List.of(), 0))).isZero();
        assertThat(ToolResults.fittingRows(new ToolPage<Row>(0, 0, null, false))).isZero();
    }

    @Test
    void aSingleRowLargerThanTheLimitFitsNothing() {
        ToolPage<Row> page = ToolResults.list(rows(1, ToolResults.MAX_CHARS + 100), 1);

        assertThat(ToolResults.fittingRows(page)).isZero();
        assertThat(sent(page)).isZero();
    }
}
