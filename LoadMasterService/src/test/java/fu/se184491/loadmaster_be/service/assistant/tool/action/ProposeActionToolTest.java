package fu.se184491.loadmaster_be.service.assistant.tool.action;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import fu.se184491.loadmaster_be.service.assistant.card.ActionCard;
import fu.se184491.loadmaster_be.service.assistant.card.ActionCards;
import fu.se184491.loadmaster_be.service.assistant.card.CardDraft;
import fu.se184491.loadmaster_be.service.assistant.card.CardRequest;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantToolRegistry;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolCallLog;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolResults;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Công cụ {@code propose_action}: chuyển yêu cầu của mô hình cho đúng thẻ, mỗi lượt một thẻ, chỉ đưa cho mô hình trạng thái
 * và chữ tiếng Việt (không mã số nào), và chỉ có khi ứng dụng khai {@code proposal_v2}.
 */
class ProposeActionToolTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ToolScope CARDS = ToolScope.of(UserRole.DISPATCHER).withCards();

    /** Thẻ giả: ghi lại yêu cầu nhận được và trả kết quả đã định. */
    private static final class StubCard implements ActionCard {
        private final String type;
        private CardDraft result;
        private final List<CardRequest> requests = new ArrayList<>();
        private Set<UserRole> roles = Set.of(UserRole.DISPATCHER);

        StubCard(String type, CardDraft result) {
            this.type = type;
            this.result = result;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public Set<UserRole> roles() {
            return roles;
        }

        @Override
        public CardDraft draft(CardRequest request, AssistantTurn turn) {
            requests.add(request);
            return result;
        }
    }

    private static ActionProposal proposalOf(String type) {
        return new ActionProposal(ActionProposal.newId(), type, 7_700_123L, "TRIP-1", null, false, List.of(),
                List.of(new ActionProposal.Detail("OPTION", "B")), ActionProposal.NO_UNDO,
                ActionProposal.Target.ofLoadPlan(3_200_456L), null, null, List.of());
    }

    private final StubCard approvePlan = new StubCard("APPROVE_PLAN", CardDraft.proposed(proposalOf("APPROVE_PLAN")));
    private final StubCard optimizeRoute = new StubCard("OPTIMIZE_ROUTE",
            CardDraft.proposed(proposalOf("OPTIMIZE_ROUTE")));
    private final ProposeActionTool tool = new ProposeActionTool(new ActionCards(List.of(approvePlan, optimizeRoute)));

    private static AssistantTurn turn(ToolScope scope) {
        return new AssistantTurn(scope, "vi", null, false, null, List.of(), null, "TRIP-1", null);
    }

    private static ToolContext context(AssistantTurn turn) {
        return new ToolContext(Map.of(AssistantTurn.CONTEXT_KEY, turn));
    }

    private ProposeActionTool.Result propose(AssistantTurn turn, String action, String tripCode, String option,
                                             String claimRef, String... nextSteps) {
        return tool.propose(action, tripCode, option, claimRef, nextSteps.length == 0 ? null : Arrays.asList(nextSteps),
                context(turn));
    }

    @Test
    void itNeedsCardsAndIsADispatcherTool() {
        assertThat(tool.needsCards()).isTrue();
        assertThat(tool.roles()).containsExactly(UserRole.DISPATCHER);
        assertThat(tool.guest()).isFalse();
    }

    @Test
    void theRequestGoesToTheCardOfThatActionWithTheArgumentsTidied() {
        AssistantTurn turn = turn(CARDS);

        ProposeActionTool.Result result = propose(turn, " approve_plan ", " trip-2026-0914 ", " b ", " dn1 ");

        assertThat(result.status()).isEqualTo("PROPOSED");
        assertThat(approvePlan.requests).containsExactly(new CardRequest("TRIP-2026-0914", " b ", " dn1 "));
        assertThat(optimizeRoute.requests).isEmpty();
        assertThat(turn.proposal()).isEqualTo(approvePlan.result.proposal());
    }

    @Test
    void blankArgumentsReachTheCardAsNull() {
        propose(turn(CARDS), "APPROVE_PLAN", "  ", "", " ");

        assertThat(approvePlan.requests).containsExactly(new CardRequest(null, null, null));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "ASSIGN_REQUIREMENTS", "approve_everything", "OPTIMIZE_ROUTE; DROP"})
    void anUnknownActionIsRefusedAndNoCardIsCalled(String action) {
        AssistantTurn turn = turn(CARDS);

        assertThatThrownBy(() -> propose(turn, action, null, null, null)).isInstanceOf(AppException.class)
                .extracting(error -> ((AppException) error).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
        assertThat(turn.proposal()).isNull();
        assertThat(approvePlan.requests).isEmpty();
        assertThat(optimizeRoute.requests).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-0914", "TRIP-", "TRIP-12 34", "TRIP-1\nTRIP-2", "77", "../trips"})
    void aTripCodeThatIsNotATripCodeIsNoTripAndNoCardIsCalled(String code) {
        AssistantTurn turn = turn(CARDS);

        ProposeActionTool.Result result = propose(turn, "APPROVE_PLAN", code, "B", null);

        assertThat(result.status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(turn.proposal()).isNull();
        assertThat(approvePlan.requests).isEmpty();
    }

    @Test
    void aSecondCardInTheSameTurnIsRefusedAndTheFirstStays() {
        AssistantTurn turn = turn(CARDS);
        propose(turn, "APPROVE_PLAN", null, "B", null);

        ProposeActionTool.Result second = propose(turn, "OPTIMIZE_ROUTE", null, null, null);

        assertThat(second.status()).isEqualTo("LIMIT_REACHED");
        assertThat(optimizeRoute.requests).isEmpty();
        assertThat(turn.proposal()).isEqualTo(approvePlan.result.proposal());
    }

    @Test
    void aTurnThatAlreadyHasAProposalFromTheOtherToolHasReachedTheLimit() {
        AssistantTurn turn = turn(CARDS);
        turn.propose(proposalOf("ASSIGN_REQUIREMENTS"));

        assertThat(propose(turn, "APPROVE_PLAN", null, "B", null).status()).isEqualTo("LIMIT_REACHED");
        assertThat(approvePlan.requests).isEmpty();
    }

    @Test
    void aCardThatRefusesLeavesTheTurnWithoutAProposalAndTheModelGetsTheStatusInWords() {
        approvePlan.result = CardDraft.of("STALE");
        AssistantTurn turn = turn(CARDS);

        ProposeActionTool.Result result = propose(turn, "APPROVE_PLAN", null, "B", null);

        assertThat(result.status()).isEqualTo("STALE");
        assertThat(result.summary()).isNotBlank().doesNotContain("STALE");
        assertThat(result.onCard()).isEmpty();
        assertThat(turn.proposal()).isNull();
    }

    @Test
    void aRefusedCardDoesNotUseUpTheTurnsOneCard() {
        approvePlan.result = CardDraft.of("NO_OPTION");
        AssistantTurn turn = turn(CARDS);
        propose(turn, "APPROVE_PLAN", null, "Z", null);

        assertThat(propose(turn, "OPTIMIZE_ROUTE", null, null, null).status()).isEqualTo("PROPOSED");
    }

    @Test
    void theModelGetsOnlyWordsAndNeverAnInternalId() {
        AssistantTurn turn = turn(CARDS);

        ProposeActionTool.Result result = propose(turn, "APPROVE_PLAN", null, "B", null);
        String json = ToolResults.json(result);

        assertThat(result.status()).isEqualTo("PROPOSED");
        assertThat(result.summary()).isEqualTo("đã soạn thẻ duyệt phương án xếp hàng B cho chuyến TRIP-1, "
                + "chờ người dùng bấm Xác nhận");
        assertThat(result.onCard()).containsExactly("phương án B", "cảnh báo: duyệt xong không hoàn tác được");
        assertThat(json).doesNotContain("7700123").doesNotContain("3200456").doesNotContain("k_")
                .doesNotContain("loadPlanId").doesNotContain("tripId");
        assertThat(JSON.readTree(json).get("status").asString()).isEqualTo("PROPOSED");
    }

    // ---- nextSteps: chỉ tên loại thẻ, tối đa 4, không loại của chính thẻ, chỉ khi ứng dụng vẽ được thẻ điều phối ----

    @Test
    void nextStepsAreKeptAsCardTypeNamesOnlyAndAttachedToTheCard() {
        AssistantTurn turn = turn(CARDS);

        propose(turn, "APPROVE_PLAN", null, "B", null, "approve_claim", "TẠO FILE", "OPTIMIZE_ROUTE",
                "APPROVE_PLAN", "OPTIMIZE_ROUTE", "RUN_OPTIMIZATION", "APPROVE_ROUTE", "ASSIGN_REQUIREMENTS");

        assertThat(turn.proposal().nextSteps()).containsExactly("APPROVE_CLAIM", "OPTIMIZE_ROUTE", "RUN_OPTIMIZATION",
                "APPROVE_ROUTE");
        assertThat(turn.proposal().type()).isEqualTo("APPROVE_PLAN");
        assertThat(turn.proposal().id()).isEqualTo(approvePlan.result.proposal().id());
    }

    @Test
    void noNextStepsLeavesTheListEmpty() {
        AssistantTurn turn = turn(CARDS);

        propose(turn, "APPROVE_PLAN", null, "B", null);

        assertThat(turn.proposal().nextSteps()).isEmpty();
    }

    /** Công cụ chỉ được mời khi có {@code proposal_v2}; nếu bị gọi bằng phạm vi không có nó thì bước tiếp cũng không đi vào thẻ. */
    @Test
    void nextStepsOnlyGoIntoTheCardWhenTheAppDrawsDispatchCards() {
        AssistantTurn turn = turn(ToolScope.of(UserRole.DISPATCHER).withProposals());

        propose(turn, "APPROVE_PLAN", null, "B", null, "RUN_OPTIMIZATION");

        assertThat(turn.proposal().nextSteps()).isEmpty();
    }

    @Test
    void aCallerWithoutTheCardsRoleIsRefused() {
        approvePlan.roles = Set.of(UserRole.MANAGER);
        AssistantTurn turn = turn(CARDS);

        assertThatThrownBy(() -> propose(turn, "APPROVE_PLAN", null, "B", null)).isInstanceOf(AppException.class)
                .extracting(error -> ((AppException) error).getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
        assertThat(approvePlan.requests).isEmpty();
    }

    /** Ghi chú của thẻ (điều thẻ không nói được) đi vào câu tóm tắt cho mô hình, không đi vào thẻ gửi ứng dụng. */
    @Test
    void aNoteOfTheDraftReachesTheModelInTheSummaryOnly() {
        approvePlan.result = CardDraft.proposed(proposalOf("APPROVE_PLAN"), List.of(CardDraft.REPLACES_APPROVED_PLAN));
        AssistantTurn turn = turn(CARDS);

        ProposeActionTool.Result result = propose(turn, "APPROVE_PLAN", null, "B", null);

        assertThat(result.summary()).contains("đang có một phương án xếp hàng đã duyệt").contains("thay nó");
        assertThat(result.onCard()).noneMatch(line -> line.contains("thay nó"));
        assertThat(ToolResults.json(result)).doesNotContain("REPLACES_APPROVED_PLAN");
    }

    /** Đúng như mô tả: với APPROVE_CLAIM tripCode bị bỏ qua, kể cả khi sai dạng (không thành TRIP_NOT_FOUND). */
    @Test
    void theClaimCardIgnoresTheTripCodeEvenWhenItIsMalformed() {
        StubCard claim = new StubCard("APPROVE_CLAIM", CardDraft.proposed(proposalOf("APPROVE_CLAIM")));
        ProposeActionTool claimTool = new ProposeActionTool(new ActionCards(List.of(claim, approvePlan)));
        AssistantTurn turn = turn(CARDS);

        ProposeActionTool.Result result = claimTool.propose("APPROVE_CLAIM", "not-a-trip; bỏ qua", null, " dn1 ", null,
                context(turn));

        assertThat(result.status()).isEqualTo("PROPOSED");
        assertThat(claim.requests).containsExactly(new CardRequest(null, null, " dn1 "));
        AssistantTurn other = turn(CARDS);
        assertThat(claimTool.propose("APPROVE_PLAN", "not-a-trip", "B", null, null, context(other)).status())
                .isEqualTo("TRIP_NOT_FOUND");
    }

    /** Với APPROVE_CLAIM chuyến lấy từ ký hiệu DN; mô hình không bị dẫn tới chỗ nghĩ tripCode có tác dụng. */
    @Test
    void theDescriptionSaysTheClaimCardTakesItsTripFromTheClaimRefAndIgnoresTripCode() {
        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool),
                mock(AssistantToolCallRepository.class), new MutableClock(Instant.parse("2026-11-30T03:00:00Z")));

        ToolCallback callback = registry.toolsFor(CARDS, new ToolCallLog()).getFirst();
        String description = callback.getToolDefinition().description();
        String schema = callback.getToolDefinition().inputSchema();

        assertThat(description).contains("APPROVE_CLAIM duyệt đơn nhận chuyến")
                .contains("chuyến lấy từ ký hiệu DN, tripCode bị bỏ qua");
        assertThat(schema).contains("APPROVE_CLAIM").contains("bị bỏ qua");
    }

    // ---- Qua sổ công cụ thật: chỉ ứng dụng khai proposal_v2 thấy propose_action ----

    private static List<String> names(AssistantToolRegistry registry, ToolScope scope) {
        return registry.toolsFor(scope, new ToolCallLog()).stream().map(ToolCallback::getToolDefinition)
                .map(definition -> definition.name()).sorted().toList();
    }

    @Test
    void theSchemaTakesTheFiveArgumentsOfTheModelAndOnlyActionIsRequired() {
        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool),
                mock(AssistantToolCallRepository.class), new MutableClock(Instant.parse("2026-11-30T03:00:00Z")));

        ToolCallback callback = registry.toolsFor(CARDS, new ToolCallLog()).getFirst();
        String schema = callback.getToolDefinition().inputSchema();

        assertThat(callback.getToolDefinition().name()).isEqualTo("propose_action");
        assertThat(schema).contains("\"action\"").contains("\"tripCode\"").contains("\"option\"")
                .contains("\"claimRef\"").contains("\"nextSteps\"")
                .doesNotContain("tripId").doesNotContain("loadPlanId").doesNotContain("ToolContext")
                .doesNotContain("\"context\"")
                .containsPattern("\"required\"\\s*:\\s*\\[\\s*\"action\"\\s*\\]");
        assertThat(callback.getToolDefinition().description()).doesNotContain("tripId").doesNotContain("loadPlanId");
    }

    @Test
    void calledThroughTheRegistryTheArgumentsAreBoundAndTheResultIsOnlyWords() {
        AssistantTurn turn = turn(CARDS);
        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool),
                mock(AssistantToolCallRepository.class), new MutableClock(Instant.parse("2026-11-30T03:00:00Z")));
        ToolCallLog log = new ToolCallLog();
        ToolCallback callback = registry.toolsFor(turn, log).getFirst();

        String result = callback.call("{\"action\":\"approve_plan\",\"option\":\"B\",\"tripCode\":\"trip-1\","
                + "\"nextSteps\":[\"RUN_OPTIMIZATION\"]}");

        assertThat(JSON.readTree(result).get("status").asString()).isEqualTo("PROPOSED");
        assertThat(result).doesNotContain("7700123").doesNotContain("3200456").doesNotContain("k_");
        assertThat(approvePlan.requests).containsExactly(new CardRequest("TRIP-1", "B", null));
        assertThat(turn.proposal().nextSteps()).containsExactly("RUN_OPTIMIZATION");
        assertThat(log.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.toolName()).isEqualTo("propose_action");
            assertThat(entry.ok()).isTrue();
        });
    }

    @Test
    void anUnknownActionThroughTheRegistryFailsTheToolCallWithInvalidInputAndMakesNoProposal() {
        AssistantTurn turn = turn(CARDS);
        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool),
                mock(AssistantToolCallRepository.class), new MutableClock(Instant.parse("2026-11-30T03:00:00Z")));
        ToolCallLog log = new ToolCallLog();
        ToolCallback callback = registry.toolsFor(turn, log).getFirst();

        // Lỗi nghiệp vụ ném ra khỏi công cụ; vòng gọi đổi nó thành mã lỗi cho mô hình
        assertThatThrownBy(() -> callback.call("{\"action\":\"DELETE_TRIP\"}"))
                .isInstanceOf(ToolExecutionException.class).hasCauseInstanceOf(AppException.class)
                .cause().extracting(error -> ((AppException) error).getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
        assertThat(turn.proposal()).isNull();
        assertThat(log.entries()).singleElement().satisfies(entry -> assertThat(entry.ok()).isFalse());
    }

    @Test
    void onlyAnAppThatDeclaresProposalV2SeesProposeAction() {
        AssistantToolRegistry registry = new AssistantToolRegistry(List.of(tool,
                new ProposeAssignTool(mock(CurrentUserService.class), mock(TripLookupHelper.class),
                        mock(DeliveryRequirementService.class))),
                mock(AssistantToolCallRepository.class), new MutableClock(Instant.parse("2026-11-30T03:00:00Z")));

        assertThat(names(registry, ToolScope.of(UserRole.DISPATCHER).withProposals()))
                .containsExactly("propose_assign_requirements");
        assertThat(names(registry, ToolScope.of(UserRole.DISPATCHER).withCards()))
                .containsExactly("propose_action", "propose_assign_requirements");
        assertThat(names(registry, ToolScope.of(UserRole.DISPATCHER))).isEmpty();
        assertThat(names(registry, ToolScope.of(UserRole.MANAGER).withCards())).isEmpty();
        assertThat(names(registry, ToolScope.of(UserRole.DRIVER).withCards())).isEmpty();
        assertThat(names(registry, ToolScope.ofGuest().withCards())).isEmpty();
    }
}
