package fu.se184491.loadmaster_be.service.assistant.tool.data;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Công cụ phương án tuyến chỉ đọc đúng ba truy vấn hẹp của chuyến (mã lần chạy mới nhất, các bản của lần chạy đó, đếm bản đã
 * duyệt ngoài lần chạy đó) trong công ty của người hỏi, không nạp cả lịch sử bản tuyến (mỗi bản mang cả {@code proposal_json}).
 */
class RouteOptionsToolQueriesTest {

    private static final Long COMPANY = 7L;
    private static final Long TRIP = 42L;

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper lookup = mock(TripLookupHelper.class);
    private final RoutePlanRepository plans = mock(RoutePlanRepository.class);
    private final RouteOptionsTool tool = new RouteOptionsTool(currentUser, lookup, plans);

    @BeforeEach
    void wire() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
        when(lookup.requireTrip(anyString(), anyLong())).thenReturn(Trip.builder().id(TRIP).build());
    }

    private static ToolContext context() {
        return new ToolContext(Map.of(AssistantTurn.CONTEXT_KEY,
                new AssistantTurn(ToolScope.of(UserRole.DISPATCHER), "vi", null, false, null, List.of())));
    }

    private static RoutePlan candidate(String label, boolean approved) {
        return RoutePlan.builder().runId("run-1").candidateLabel(label).objective("SHORTEST").totalDistanceMeters(5_000)
                .totalDurationSeconds(1_200).approved(approved).build();
    }

    @Test
    void aTripWithNoRunAsksOnlyForTheLatestRunId() {
        when(plans.findLatestCandidateRunIds(anyLong(), anyLong(), any(Pageable.class))).thenReturn(List.of());

        assertThat(tool.getRouteOptions("TRIP-1", context()).status()).isEqualTo("NONE");

        verify(plans).findLatestCandidateRunIds(TRIP, COMPANY, PageRequest.of(0, 1));
        verifyNoMoreInteractions(plans);
    }

    @Test
    void theLatestRunIdIsAskedForAsOneRowAndThenOnlyThatRunIsLoaded() {
        when(plans.findLatestCandidateRunIds(anyLong(), anyLong(), any(Pageable.class))).thenReturn(List.of("run-1"));
        when(plans.findCandidatesOfRun(TRIP, COMPANY, "run-1"))
                .thenReturn(List.of(candidate("A", false), candidate("B", true)));

        RouteOptionsTool.RouteOptions result = tool.getRouteOptions("TRIP-1", context());

        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(plans).findLatestCandidateRunIds(eq(TRIP),
                eq(COMPANY), page.capture());
        assertThat(page.getValue().getPageSize()).as("một dòng, không nạp danh sách").isEqualTo(1);
        verify(plans).findCandidatesOfRun(TRIP, COMPANY, "run-1");
        assertThat(result.options()).hasSize(2);
        // Đã có bản duyệt trong lần chạy mới nhất thì không cần đếm bản duyệt ngoài nó, và không bao giờ nạp cả lịch sử
        verify(plans, never()).countApprovedOutsideRun(anyLong(), anyLong(), anyString());
        verify(plans, never()).findByTripIdAndTripCompanyIdOrderByPlanVersionDesc(anyLong(), anyLong(), any());
        verify(plans, never()).findAll();
        verify(plans, never()).findByTripId(anyLong());
    }

    @Test
    void withoutAnApprovedPlanInTheLatestRunItCountsApprovedPlansOutsideItInsteadOfLoadingThem() {
        when(plans.findLatestCandidateRunIds(anyLong(), anyLong(), any(Pageable.class))).thenReturn(List.of("run-2"));
        when(plans.findCandidatesOfRun(TRIP, COMPANY, "run-2"))
                .thenReturn(List.of(candidate("A", false), candidate("B", false)));
        when(plans.countApprovedOutsideRun(TRIP, COMPANY, "run-2")).thenReturn(1L);

        RouteOptionsTool.RouteOptions result = tool.getRouteOptions("TRIP-1", context());

        assertThat(result.earlierRunApproved()).isTrue();
        verify(plans).countApprovedOutsideRun(TRIP, COMPANY, "run-2");
        verify(plans, never()).findByTripIdAndTripCompanyIdOrderByPlanVersionDesc(anyLong(), anyLong(), any());
    }

    @Test
    void noApprovedPlanAnywhereRaisesNoFlag() {
        when(plans.findLatestCandidateRunIds(anyLong(), anyLong(), any(Pageable.class))).thenReturn(List.of("run-2"));
        when(plans.findCandidatesOfRun(TRIP, COMPANY, "run-2")).thenReturn(List.of(candidate("A", false)));
        when(plans.countApprovedOutsideRun(TRIP, COMPANY, "run-2")).thenReturn(0L);

        assertThat(tool.getRouteOptions("TRIP-1", context()).earlierRunApproved()).isNull();
    }

    @Test
    void aRunThatVanishedBetweenTheQueriesIsNoneNotAnEmptyList() {
        when(plans.findLatestCandidateRunIds(anyLong(), anyLong(), any(Pageable.class))).thenReturn(List.of("run-gone"));
        when(plans.findCandidatesOfRun(TRIP, COMPANY, "run-gone")).thenReturn(List.of());

        RouteOptionsTool.RouteOptions result = tool.getRouteOptions("TRIP-1", context());

        assertThat(result.status()).isEqualTo("NONE");
        assertThat(result.options()).isNull();
    }
}
