package fu.se184491.loadmaster_be.service.assistant.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code supports} của một lượt: {@code proposal_v2} (thẻ điều phối) là giá trị biết được và kéo theo {@code proposal};
 * giá trị lạ vẫn bị bỏ, nên app cũ không khai gì mới thì nhận đúng hành vi cũ.
 */
class AssistantAskCommandTest {

    private static AssistantAskCommand command(String... supports) {
        return new AssistantAskCommand(null, "Chào", "vi", null, null, null, null, null, null).withSupports(supports);
    }

    @Test
    void proposalV2IsKnownAndAlsoMeansProposal() {
        AssistantAskCommand command = command(AssistantAskCommand.PROPOSAL_V2);

        assertThat(AssistantAskCommand.PROPOSAL_V2).isEqualTo("proposal_v2");
        assertThat(command.supports()).containsExactly("proposal_v2");
        assertThat(command.supportsCards()).isTrue();
        assertThat(command.supportsProposal()).isTrue();
        assertThat(command.supportsOpenPage()).isFalse();
    }

    @Test
    void plainProposalDoesNotDrawCards() {
        AssistantAskCommand command = command("proposal");

        assertThat(command.supportsProposal()).isTrue();
        assertThat(command.supportsCards()).isFalse();
    }

    @Test
    void anAppThatDeclaresNothingGetsTheOldBehaviour() {
        assertThat(command().supportsCards()).isFalse();
        assertThat(command().supportsProposal()).isFalse();
        assertThat(command((String[]) null).supports()).isEmpty();
        assertThat(new AssistantAskCommand(null, "Chào", "vi", null, null, null, null, null, null).supportsCards())
                .isFalse();
    }

    @Test
    void unknownValuesAreStillIgnored() {
        AssistantAskCommand command = command("proposal_v3", "cards", "PROPOSAL_V2", "open_page");

        assertThat(command.supports()).containsExactly("open_page");
        assertThat(command.supportsCards()).isFalse();
        assertThat(command.supportsProposal()).isFalse();
        assertThat(command.supportsOpenPage()).isTrue();
    }
}
