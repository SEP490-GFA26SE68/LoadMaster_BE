package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.optimization.OptimizationJobRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripClaimRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** Sổ các loại thẻ: tra theo tên loại, hai thẻ cùng loại là lỗi khởi động, năm thẻ thật phủ đủ năm loại thẻ một việc. */
class ActionCardsTest {

    private static ActionCard card(String type) {
        return new ActionCard() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public Set<UserRole> roles() {
                return Set.of(UserRole.DISPATCHER);
            }

            @Override
            public CardDraft draft(CardRequest request, AssistantTurn turn) {
                return CardDraft.of(CardDraft.NO_STOPS);
            }
        };
    }

    @Test
    void aCardIsFoundByItsTypeAndAnUnknownOrMissingTypeIsEmpty() {
        ActionCard route = card("OPTIMIZE_ROUTE");
        ActionCards cards = new ActionCards(List.of(route, card("APPROVE_PLAN")));

        assertThat(cards.find("OPTIMIZE_ROUTE")).containsSame(route);
        assertThat(cards.find("APPROVE_PLAN")).isPresent();
        assertThat(cards.find("APPROVE_CLAIM")).isEmpty();
        assertThat(cards.find("optimize_route")).isEmpty();
        assertThat(cards.find(null)).isEmpty();
    }

    @Test
    void twoCardsOfTheSameTypeFailTheStartup() {
        assertThatThrownBy(() -> new ActionCards(List.of(card("APPROVE_PLAN"), card("APPROVE_PLAN"))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("APPROVE_PLAN");
    }

    /**
     * Thêm một loại thẻ một việc vào {@code ActionProposal} mà quên viết thẻ cho nó (hay viết hai thẻ cùng loại, hay thẻ cho
     * loại đưa yêu cầu vào chuyến, vốn có công cụ riêng) sẽ hỏng ở đây.
     */
    @Test
    void theFiveRealCardsCoverEverySingleTaskTypeExactlyOnceForDispatchersOnly() {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        TripLookupHelper trips = mock(TripLookupHelper.class);
        DeliveryStopRepository stops = mock(DeliveryStopRepository.class);
        List<ActionCard> real = List.of(
                new OptimizeRouteCard(currentUser, trips, stops),
                new ApproveRouteCard(currentUser, trips, mock(RoutePlanRepository.class)),
                new RunOptimizationCard(currentUser, trips, stops, mock(TripPackageResolver.class),
                        mock(OptimizationJobRepository.class), mock(CreditService.class)),
                new ApprovePlanCard(currentUser, trips, mock(LoadPlanQueryService.class)),
                new ApproveClaimCard(currentUser, trips, mock(TripClaimRepository.class), stops));

        ActionCards cards = new ActionCards(real);

        for (String type : ActionProposal.TYPES) {
            boolean singleTask = ActionProposal.isSingleTask(type);
            assertThat(cards.find(type)).as(type).matches(found -> found.isPresent() == singleTask);
        }
        assertThat(real).extracting(ActionCard::roles).allMatch(roles -> roles.equals(Set.of(UserRole.DISPATCHER)));
    }
}
