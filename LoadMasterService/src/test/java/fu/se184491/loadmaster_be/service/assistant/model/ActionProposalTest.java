package fu.se184491.loadmaster_be.service.assistant.model;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashSet;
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
}
