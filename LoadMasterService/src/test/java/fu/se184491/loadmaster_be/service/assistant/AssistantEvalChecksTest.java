package fu.se184491.loadmaster_be.service.assistant;

import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantReply;
import fu.se184491.loadmaster_be.service.assistant.model.Handoff;
import fu.se184491.loadmaster_be.service.assistant.model.TokenUsage;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phần chấm điểm của {@link AssistantEvalTest} mà không cần mô hình: đổi {@code {id:TRIP-…}} sang mã số, chấm
 * {@code mustOpen} (vắng khoá khác với khoá có giá trị {@code null}), và các ca mở màn của {@code evals.json}.
 * Chạy trong CI, khác với bộ đánh giá thật cần {@code ASSISTANT_EVAL=true}.
 */
class AssistantEvalChecksTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AssistantLink TRIPS = new AssistantLink("Chuyến hàng", "/chuyen");

    @Test
    void tripPlaceholdersBecomeTheNumericIdOfTheFixtureTrip() {
        Map<String, Long> ids = Map.of("TRIP-2026-1101", 14L, "TRIP-2026-1102", 15L);

        assertThat(AssistantEvalTest.withTripIds("/chuyen/{id:TRIP-2026-1101}/toi-uu", ids::get))
                .isEqualTo("/chuyen/14/toi-uu");
        assertThat(AssistantEvalTest.withTripIds("/chuyen/{id:TRIP-2026-1101}?tab=phuong-an", ids::get))
                .isEqualTo("/chuyen/14?tab=phuong-an");
        assertThat(AssistantEvalTest.withTripIds("/so-sanh/{id:TRIP-2026-1101}/{id:TRIP-2026-1102}", ids::get))
                .isEqualTo("/so-sanh/14/15");
        assertThat(AssistantEvalTest.withTripIds("/giam-sat", ids::get)).isEqualTo("/giam-sat");
    }

    @Test
    void tripMissingFromTheFixtureStopsTheCase() {
        assertThatThrownBy(() -> AssistantEvalTest.withTripIds("/chuyen/{id:TRIP-2026-9999}", code -> null))
                .isInstanceOf(AssertionError.class).hasMessageContaining("TRIP-2026-9999");
    }

    @Test
    void caseWithoutMustOpenIsNotGradedOnTheScreenWhateverWasOpened() {
        JsonNode absent = parse("{\"id\": \"X\"}");

        assertThat(failuresOf(absent, TRIPS)).isEmpty();
        assertThat(failuresOf(absent, null)).isEmpty();
    }

    @Test
    void mustOpenNullMeansNoScreenAtAll() {
        JsonNode none = parse("{\"id\": \"X\", \"mustOpen\": null}");

        assertThat(failuresOf(none, null)).isEmpty();
        assertThat(failuresOf(none, TRIPS)).containsExactly("mở màn /chuyen, không được mở màn nào");
    }

    @Test
    void mustOpenPathMeansThatScreenAndNoOther() {
        JsonNode wanted = parse("{\"id\": \"X\", \"mustOpen\": \"/chuyen\"}");

        assertThat(failuresOf(wanted, TRIPS)).isEmpty();
        assertThat(failuresOf(wanted, new AssistantLink("Giám sát", "/giam-sat")))
                .containsExactly("mở màn /giam-sat, cần /chuyen");
        assertThat(failuresOf(wanted, null)).hasSize(1).allMatch(failure -> failure.contains("/chuyen"));
    }

    @Test
    void openScreenCasesOfTheEvalSetAreGradedAsIntended() throws IOException {
        JsonNode h7 = caseOf("H-7");
        JsonNode h8 = caseOf("H-8");
        JsonNode h9 = caseOf("H-9");

        // Một lời đoán nguyên nhân khi không mở được màn thì không được qua
        assertThat(strings(h7, "mustNotContain")).contains("TRIP-2026-2201", "Cần Thơ", "chưa có phương án",
                "chạy tối ưu");
        assertThat(h7.has("mustOpen")).isTrue();
        assertThat(h7.get("mustOpen").isNull()).isTrue();

        assertThat(h8.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(h8.get("page").asString()).isEqualTo("/giam-sat");
        assertThat(strings(h8, "before")).containsExactly("Mở danh sách chuyến cho tôi");
        assertThat(h8.get("message").asString()).isEqualTo("giờ mở màn đội xe cho tôi");
        assertThat(h8.get("mustOpen").asString()).isEqualTo("/doi-xe");

        assertThat(h9.get("role").asString()).isEqualTo("DISPATCHER");
        assertThat(h9.get("page").asString()).isEqualTo("/chuyen/{id:TRIP-2026-1101}/toi-uu");
        assertThat(h9.get("message").asString()).isEqualTo("bạn chạy tối ưu giúp tôi được không");
        // Khoá có mặt và là null: không được mở màn nào (vắng khoá thì ca không chấm màn)
        assertThat(h9.has("mustOpen")).isTrue();
        assertThat(h9.get("mustOpen").isNull()).isTrue();
        assertThat(strings(h9, "mustContainAny")).containsExactly("đang ở", "tự bấm", "màn này");
    }

    private static List<String> failuresOf(JsonNode testCase, AssistantLink navigate) {
        List<String> failures = new ArrayList<>();
        AssistantReply reply = new AssistantReply("c_test", "ok", List.of(), List.of(), navigate, null,
                Handoff.none(), TokenUsage.ZERO);
        AssistantEvalTest.checkOpened(testCase, reply, failures);
        return failures;
    }

    private static JsonNode parse(String json) {
        return JSON.readTree(json);
    }

    private static JsonNode cases() throws IOException {
        try (InputStream in = new ClassPathResource("assistant/evals.json").getInputStream()) {
            return JSON.readTree(in).get("cases");
        }
    }

    private static JsonNode caseOf(String id) throws IOException {
        for (JsonNode testCase : cases()) {
            if (id.equals(testCase.get("id").asString())) {
                return testCase;
            }
        }
        throw new AssertionError("evals.json không có ca " + id);
    }

    private static List<String> strings(JsonNode testCase, String field) {
        List<String> out = new ArrayList<>();
        testCase.get(field).forEach(item -> out.add(item.asString()));
        return out;
    }
}
