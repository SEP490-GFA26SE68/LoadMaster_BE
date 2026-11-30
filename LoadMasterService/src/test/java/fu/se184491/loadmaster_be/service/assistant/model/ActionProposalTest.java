package fu.se184491.loadmaster_be.service.assistant.model;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Mã thẻ: {@code k_} và 22 ký tự base64url, mỗi thẻ một mã không đoán được. */
class ActionProposalTest {

    @Test
    void newIdsHaveTheAgreedShapeAndDoNotRepeat() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String id = ActionProposal.newId();

            assertThat(id).matches("^k_[A-Za-z0-9_-]{22}$").hasSize(24);
            assertThat(ActionProposal.ID_FORMAT.matcher(id).matches()).isTrue();
            seen.add(id);
        }
        assertThat(seen).hasSize(1000);
    }

    @Test
    void theFormatRejectsWhatIsNotACardId() {
        for (String bad : new String[]{"", "k_", "k_short", "c_AAAAAAAAAAAAAAAAAAAAAA", "k_AAAAAAAAAAAAAAAAAAAAAAA",
                "k_AAAAAAAAAAAAAAAAAAAAA!", "K_AAAAAAAAAAAAAAAAAAAAAA", " k_AAAAAAAAAAAAAAAAAAAAAA"}) {
            assertThat(ActionProposal.ID_FORMAT.matcher(bad).matches()).as("'%s'", bad).isFalse();
        }
    }

    @Test
    void theIdGoesOutAsProposalIdInTheJson() {
        ActionProposal card = new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.ASSIGN_REQUIREMENTS, 7L,
                "TRIP-1", null, false, null);

        JsonNode json = JsonMapper.builder().build().readTree(JsonMapper.builder().build().writeValueAsString(card));

        assertThat(json.get("id").asString()).isEqualTo("k_AAAAAAAAAAAAAAAAAAAAAA");
        assertThat(json.get("type").asString()).isEqualTo("ASSIGN_REQUIREMENTS");
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode json(ActionProposal card) {
        return JSON.readTree(JSON.writeValueAsString(card));
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.properties().forEach(entry -> keys.add(entry.getKey()));
        return keys;
    }

    /** Thẻ đưa yêu cầu vào chuyến dựng bằng constructor cũ ra đúng bảy khoá như trước đợt này: ứng dụng cũ không thấy khoá lạ. */
    @Test
    void theOldConstructorKeepsTheOldJsonShape() {
        ActionProposal card = new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.ASSIGN_REQUIREMENTS, 7L,
                "TRIP-1", null, false, List.of(new ActionProposal.Item(1L, "A", "Kho", null, 3)));

        assertThat(keys(json(card))).containsExactly("id", "type", "tripId", "tripCode", "tripName", "backToDraft",
                "items");
        assertThat(card.details()).isEmpty();
        assertThat(card.nextSteps()).isEmpty();
        assertThat(card.warning()).isNull();
        assertThat(card.target()).isNull();
    }

    /** Thẻ một việc: khoá {@code null} của {@code target} bị bỏ, mỗi thẻ chỉ mang đúng mã nó cần. */
    @Test
    void theTargetDropsItsNullKeys() {
        assertThat(keys(targetJson(ActionProposal.Target.ofRoutePlan(55L)))).containsExactly("routePlanId");
        assertThat(keys(targetJson(ActionProposal.Target.ofLoadPlan(66L)))).containsExactly("loadPlanId");
        assertThat(keys(targetJson(ActionProposal.Target.ofClaim(77L)))).containsExactly("claimId");
        assertThat(targetJson(ActionProposal.Target.ofLoadPlan(66L)).get("loadPlanId").asLong()).isEqualTo(66L);
    }

    private static JsonNode targetJson(ActionProposal.Target target) {
        return json(single(target)).get("target");
    }

    private static ActionProposal single(ActionProposal.Target target) {
        return new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.APPROVE_PLAN, 7L, "TRIP-1", null, false,
                List.of(), List.of(new ActionProposal.Detail(ActionProposal.Detail.OPTION, "B")),
                ActionProposal.NO_UNDO, target, null, null, List.of("RUN_OPTIMIZATION"));
    }

    @Test
    void emptyOptionalPartsAreLeftOutAndPresentOnesAreWritten() {
        ActionProposal bare = new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.OPTIMIZE_ROUTE, 7L,
                "TRIP-1", "Chuyến sáng", false, List.of(), List.of(), null, null, null, null, List.of());
        assertThat(keys(json(bare))).containsExactly("id", "type", "tripId", "tripCode", "tripName", "backToDraft",
                "items");

        ActionProposal full = new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.RUN_OPTIMIZATION, 7L,
                "TRIP-1", null, false, List.of(),
                List.of(new ActionProposal.Detail(ActionProposal.Detail.STOPS, "4")), ActionProposal.USES_CREDIT, null,
                2, 10, List.of("APPROVE_PLAN"));
        JsonNode node = json(full);
        assertThat(keys(node)).containsExactly("id", "type", "tripId", "tripCode", "tripName", "backToDraft", "items",
                "details", "warning", "creditCost", "creditBalance", "nextSteps");
        assertThat(node.get("details").get(0).get("code").asString()).isEqualTo("STOPS");
        assertThat(node.get("details").get(0).get("value").asString()).isEqualTo("4");
        assertThat(node.get("warning").asString()).isEqualTo("USES_CREDIT");
        assertThat(node.get("creditCost").asInt()).isEqualTo(2);
        assertThat(node.get("creditBalance").asInt()).isEqualTo(10);
        assertThat(node.get("nextSteps").get(0).asString()).isEqualTo("APPROVE_PLAN");
    }

    @Test
    void anUnknownBalanceIsLeftOutNotWrittenAsNull() {
        ActionProposal card = new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.RUN_OPTIMIZATION, 7L,
                "TRIP-1", null, false, List.of(), List.of(), ActionProposal.USES_CREDIT, null, 2, null, List.of());

        assertThat(keys(json(card))).contains("creditCost").doesNotContain("creditBalance");
    }

    @Test
    void detailLookupAndNextStepsCopy() {
        ActionProposal card = single(ActionProposal.Target.ofLoadPlan(66L));

        assertThat(card.detail("OPTION")).isEqualTo("B");
        assertThat(card.detail("STOPS")).isNull();
        ActionProposal other = card.withNextSteps(List.of("APPROVE_CLAIM"));
        assertThat(other.nextSteps()).containsExactly("APPROVE_CLAIM");
        assertThat(card.nextSteps()).containsExactly("RUN_OPTIMIZATION");
        assertThat(other.target()).isEqualTo(card.target());
    }

    @Test
    void theFiveNewTypesAreSingleTaskAndAssignIsNot() {
        assertThat(ActionProposal.TYPES).containsExactly("ASSIGN_REQUIREMENTS", "OPTIMIZE_ROUTE", "APPROVE_ROUTE",
                "RUN_OPTIMIZATION", "APPROVE_PLAN", "APPROVE_CLAIM");
        for (String type : List.of("OPTIMIZE_ROUTE", "APPROVE_ROUTE", "RUN_OPTIMIZATION", "APPROVE_PLAN",
                "APPROVE_CLAIM")) {
            assertThat(ActionProposal.isSingleTask(type)).as(type).isTrue();
            assertThat(ActionProposal.totalOf(type, 0)).as(type).isEqualTo(1);
        }
        assertThat(ActionProposal.isSingleTask("ASSIGN_REQUIREMENTS")).isFalse();
        assertThat(ActionProposal.isSingleTask(null)).isFalse();
        assertThat(ActionProposal.isSingleTask("RUN\nOPTIMIZATION")).isFalse();
        assertThat(ActionProposal.totalOf("ASSIGN_REQUIREMENTS", 3)).isEqualTo(3);
        assertThat(ActionProposal.totalOf(null, 2)).isEqualTo(2);
    }
}
