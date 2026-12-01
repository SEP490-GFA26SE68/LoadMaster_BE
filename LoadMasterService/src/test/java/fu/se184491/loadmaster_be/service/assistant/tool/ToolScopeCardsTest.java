package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Thẻ điều phối ({@code supports: ["proposal_v2"]}): {@code showsCards} kéo theo {@code showsProposals}, không ngược lại;
 * công cụ khai {@code needsCards()} chỉ có khi ứng dụng vẽ được thẻ điều phối và chỉ cho đúng vai trò của nó.
 */
class ToolScopeCardsTest {

    /** Công cụ soạn thẻ điều phối: cần {@code proposal_v2}. */
    public static class CardTools implements AssistantTool {
        @Override
        public Set<UserRole> roles() {
            return Set.of(UserRole.DISPATCHER);
        }

        @Override
        public boolean needsCards() {
            return true;
        }

        @Tool(name = "propose_card_v2", description = "Soạn một thẻ điều phối")
        public String proposeCardV2() {
            return "{}";
        }
    }

    /** Công cụ soạn thẻ cũ: cần {@code proposal}. */
    public static class ProposalTools implements AssistantTool {
        @Override
        public Set<UserRole> roles() {
            return Set.of(UserRole.DISPATCHER);
        }

        @Override
        public boolean needsProposal() {
            return true;
        }

        @Tool(name = "propose_card", description = "Soạn một thẻ")
        public String proposeCard() {
            return "{}";
        }
    }

    /** Công cụ đọc không đòi gì thêm. */
    public static class ReadTools implements AssistantTool {
        @Override
        public Set<UserRole> roles() {
            return Set.of(UserRole.DISPATCHER);
        }

        @Tool(name = "read_only", description = "Đọc")
        public String readOnly() {
            return "{}";
        }
    }

    private static List<String> names(List<ToolCallback> tools) {
        return tools.stream().map(tool -> tool.getToolDefinition().name()).sorted().toList();
    }

    private static AssistantToolRegistry registry() {
        return new AssistantToolRegistry(List.of(new ReadTools(), new ProposalTools(), new CardTools()),
                mock(AssistantToolCallRepository.class), new MutableClock(Instant.parse("2026-11-30T03:00:00Z")));
    }

    @Test
    void showingCardsImpliesShowingProposalsButNotTheOtherWayAround() {
        ToolScope cards = ToolScope.of(UserRole.DISPATCHER).withCards();
        ToolScope proposals = ToolScope.of(UserRole.DISPATCHER).withProposals();

        assertThat(cards.showsCards()).isTrue();
        assertThat(cards.showsProposals()).isTrue();
        assertThat(proposals.showsProposals()).isTrue();
        assertThat(proposals.showsCards()).isFalse();
        assertThat(ToolScope.of(UserRole.DISPATCHER).showsCards()).isFalse();
        assertThat(ToolScope.ofGuest().showsCards()).isFalse();
    }

    @Test
    void cardsSurviveEveryOtherWitherInAnyOrder() {
        ToolScope viewerFirst = ToolScope.of(UserRole.DISPATCHER).withViewer().withOpenPages().withCards();
        ToolScope cardsFirst = ToolScope.of(UserRole.DISPATCHER).withCards().withOpenPages().withViewer();
        ToolScope proposalsAfter = ToolScope.of(UserRole.DISPATCHER).withCards().withProposals();

        for (ToolScope scope : List.of(viewerFirst, cardsFirst, proposalsAfter)) {
            assertThat(scope.showsCards()).isTrue();
            assertThat(scope.showsProposals()).isTrue();
        }
        assertThat(viewerFirst.viewer()).isTrue();
        assertThat(cardsFirst.opensPages()).isTrue();
    }

    @Test
    void aToolThatNeedsCardsIsOfferedOnlyToAnAppThatDrawsThem() {
        AssistantToolRegistry registry = registry();

        assertThat(names(registry.toolsFor(ToolScope.of(UserRole.DISPATCHER), new ToolCallLog())))
                .containsExactly("read_only");
        assertThat(names(registry.toolsFor(ToolScope.of(UserRole.DISPATCHER).withProposals(), new ToolCallLog())))
                .containsExactly("propose_card", "read_only");
        // proposal_v2 vẽ được cả thẻ cũ: công cụ cũ vẫn có
        assertThat(names(registry.toolsFor(ToolScope.of(UserRole.DISPATCHER).withCards(), new ToolCallLog())))
                .containsExactly("propose_card", "propose_card_v2", "read_only");
    }

    @Test
    void drawingCardsNeverGrantsAToolOutsideTheRole() {
        AssistantToolRegistry registry = registry();

        assertThat(names(registry.toolsFor(ToolScope.of(UserRole.DRIVER).withCards(), new ToolCallLog()))).isEmpty();
        assertThat(names(registry.toolsFor(ToolScope.of(UserRole.MANAGER).withCards(), new ToolCallLog()))).isEmpty();
        assertThat(names(registry.toolsFor(ToolScope.ofGuest().withCards(), new ToolCallLog()))).isEmpty();
    }
}
