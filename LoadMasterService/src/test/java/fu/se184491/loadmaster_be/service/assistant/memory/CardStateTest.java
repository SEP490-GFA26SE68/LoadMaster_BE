package fu.se184491.loadmaster_be.service.assistant.memory;

import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Thẻ nhớ giữa các lượt: chịu được mục cũ, nhớ thêm phương án / tài xế / bước tiếp, và đếm "dòng" của thẻ một việc là một. */
class CardStateTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-11-30T03:00:00Z");

    /** Mục do bản trước đợt này ghi (chín trường): thiếu phương án, tài xế và bước tiếp. */
    private static final String OLD_JSON = "{\"cardId\":\"k_AAAAAAAAAAAAAAAAAAAAAA\",\"type\":\"ASSIGN_REQUIREMENTS\","
            + "\"tripCode\":\"TRIP-1\",\"items\":[{\"ref\":\"R1\",\"requirementId\":90417,\"customerName\":\"Siêu thị A\","
            + "\"destination\":\"Kho A\"}],\"status\":\"DONE\",\"okCount\":1,\"failures\":[],"
            + "\"preparedAt\":\"2026-11-30T03:00:00Z\",\"decidedAt\":\"2026-11-30T03:05:00Z\"}";

    @Test
    void anEntryWrittenBeforeTheNewFieldsStillLoads() {
        CardState old = JSON.readValue(OLD_JSON, CardState.class);

        assertThat(old.cardId()).isEqualTo("k_AAAAAAAAAAAAAAAAAAAAAA");
        assertThat(old.type()).isEqualTo("ASSIGN_REQUIREMENTS");
        assertThat(old.items()).hasSize(1);
        assertThat(old.status()).isEqualTo(CardState.DONE);
        assertThat(old.okCount()).isEqualTo(1);
        assertThat(old.option()).isNull();
        assertThat(old.driver()).isNull();
        assertThat(old.nextSteps()).isEmpty();
        assertThat(old.total()).isEqualTo(1);
    }

    @Test
    void anEntryFromANewerVersionWithExtraFieldsStillLoads() {
        String newer = OLD_JSON.substring(0, OLD_JSON.length() - 1) + ",\"somethingNew\":{\"a\":1}}";

        assertThat(JSON.readValue(newer, CardState.class).cardId()).isEqualTo("k_AAAAAAAAAAAAAAAAAAAAAA");
    }

    @Test
    void theNewFieldsSurviveAWriteAndRead() {
        CardState card = new CardState("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.APPROVE_PLAN, "TRIP-1", List.of(),
                CardState.OPEN, null, List.of(), NOW, null, "B", "Nguyễn Văn An",
                List.of("APPROVE_CLAIM", "RUN_OPTIMIZATION"));

        CardState back = JSON.readValue(JSON.writeValueAsString(card), CardState.class);

        assertThat(back).isEqualTo(card);
        assertThat(back.option()).isEqualTo("B");
        assertThat(back.driver()).isEqualTo("Nguyễn Văn An");
        assertThat(back.nextSteps()).containsExactly("APPROVE_CLAIM", "RUN_OPTIMIZATION");
    }

    @Test
    void theNineArgumentConstructorStillWorksAndLeavesTheNewFieldsEmpty() {
        CardState card = new CardState("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.ASSIGN_REQUIREMENTS, "TRIP-1",
                List.of(), null, null, null, NOW, null);

        assertThat(card.status()).isEqualTo(CardState.OPEN);
        assertThat(card.option()).isNull();
        assertThat(card.driver()).isNull();
        assertThat(card.nextSteps()).isEmpty();
    }

    @Test
    void openingACardRemembersItsOptionDriverAndNextSteps() {
        ActionProposal proposal = new ActionProposal("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.APPROVE_CLAIM, 7L,
                "TRIP-1", null, false, List.of(),
                List.of(new ActionProposal.Detail(ActionProposal.Detail.DRIVER, "Nguyễn Văn An"),
                        new ActionProposal.Detail(ActionProposal.Detail.OPTION, "C")),
                null, ActionProposal.Target.ofClaim(5L), null, null, List.of("OPTIMIZE_ROUTE"));

        CardState card = CardState.opened(proposal, id -> Optional.empty(), NOW);

        assertThat(card.type()).isEqualTo("APPROVE_CLAIM");
        assertThat(card.driver()).isEqualTo("Nguyễn Văn An");
        assertThat(card.option()).isEqualTo("C");
        assertThat(card.nextSteps()).containsExactly("OPTIMIZE_ROUTE");
        assertThat(card.items()).isEmpty();
        assertThat(card.status()).isEqualTo(CardState.OPEN);
    }

    @Test
    void decidingKeepsTheNewFields() {
        CardState open = new CardState("k_AAAAAAAAAAAAAAAAAAAAAA", ActionProposal.APPROVE_ROUTE, "TRIP-1", List.of(),
                CardState.OPEN, null, List.of(), NOW, null, "A", null, List.of("RUN_OPTIMIZATION"));

        CardState done = open.decided(CardState.DONE, 1, List.of(), NOW.plusSeconds(5));

        assertThat(done.option()).isEqualTo("A");
        assertThat(done.nextSteps()).containsExactly("RUN_OPTIMIZATION");
        assertThat(done.status()).isEqualTo(CardState.DONE);
        assertThat(done.okCount()).isEqualTo(1);
    }

    @Test
    void aSingleTaskCardCountsAsOneLineAndAnAssignCardAsItsItems() {
        CardState.CardItem a = new CardState.CardItem("R1", 1L, "A", "Kho");
        CardState.CardItem b = new CardState.CardItem("R2", 2L, "B", "Kho");

        assertThat(new CardState("k", ActionProposal.RUN_OPTIMIZATION, "TRIP-1", List.of(), null, null, null, NOW,
                null).total()).isEqualTo(1);
        assertThat(new CardState("k", ActionProposal.ASSIGN_REQUIREMENTS, "TRIP-1", List.of(a, b), null, null, null,
                NOW, null).total()).isEqualTo(2);
        assertThat(new CardState("k", null, "TRIP-1", List.of(a), null, null, null, NOW, null).total()).isEqualTo(1);
        assertThat(new CardState("k", "SOMETHING_ELSE", "TRIP-1", List.of(), null, null, null, NOW, null).total())
                .isZero();
    }
}
