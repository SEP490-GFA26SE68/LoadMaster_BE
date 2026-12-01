package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.trip.TripClaimStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.credit.CreditBalanceResponse;
import fu.se184491.loadmaster_be.dto.response.credit.CreditPricingResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.PlacementDetailResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.TripLoadPlansResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.UnplacedPackageResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.trip.TripClaim;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.COMPANY;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_CODE;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_ID;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.stableJson;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.stops;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.trip;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.turn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Hợp đồng JSON của năm thẻ một việc, đúng như máy chủ gửi cho ứng dụng (ObjectMapper mặc định, mã thẻ ngẫu nhiên đổi thành
 * {@code k_X}). Ứng dụng đọc chặt: chỉ các khoá này, giá trị chi tiết luôn là chuỗi, khoá {@code null} không có mặt.
 */
class CardJsonContractTest {

    private static final String HEAD = "\"type\":\"%s\",\"tripId\":77,\"tripCode\":\"TRIP-2026-0914\","
            + "\"tripName\":\"Chuyến sáng thứ Bảy\",\"backToDraft\":false,\"items\":[]";

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper trips = mock(TripLookupHelper.class);
    private final DeliveryStopRepository deliveryStops = mock(DeliveryStopRepository.class);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    private Trip tripIn(TripStatus status) {
        Trip trip = trip(status);
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenReturn(trip);
        return trip;
    }

    private static String expected(String type, String rest) {
        return "{\"id\":\"k_X\"," + HEAD.formatted(type) + rest + "}";
    }

    @Test
    void optimizeRouteCard() {
        tripIn(TripStatus.DRAFT);
        when(deliveryStops.findByTripIdOrderByStopSequenceAsc(TRIP_ID)).thenReturn(stops(3));
        ActionProposal proposal = new OptimizeRouteCard(currentUser, trips, deliveryStops)
                .draft(new CardRequest(null, null, null), turn()).proposal()
                .withNextSteps(List.of("APPROVE_ROUTE", "RUN_OPTIMIZATION", "APPROVE_PLAN"));

        assertThat(stableJson(proposal)).isEqualTo(expected("OPTIMIZE_ROUTE",
                ",\"details\":[{\"code\":\"STOPS\",\"value\":\"3\"},"
                        + "{\"code\":\"DEPARTURE\",\"value\":\"2026-11-28T07:30:00\"}],"
                        + "\"nextSteps\":[\"APPROVE_ROUTE\",\"RUN_OPTIMIZATION\",\"APPROVE_PLAN\"]"));
    }

    @Test
    void approveRouteCard() {
        tripIn(TripStatus.PLANNED);
        RoutePlanRepository routePlans = mock(RoutePlanRepository.class);
        when(routePlans.findLatestCandidateRunIds(eq(TRIP_ID), eq(COMPANY), any())).thenReturn(List.of("run-7"));
        when(routePlans.findCandidatesOfRun(TRIP_ID, COMPANY, "run-7")).thenReturn(List.of(RoutePlan.builder().id(55L)
                .runId("run-7").candidateLabel("B").objective("AVOID_CONGESTION").totalDistanceMeters(38_240)
                .totalDurationSeconds(5_700).approved(false).isActive(false)
                .proposalJson(Map.of("deadlineMissedStops", List.of(11L, 12L))).build()));

        ActionProposal proposal = new ApproveRouteCard(currentUser, trips, routePlans)
                .draft(new CardRequest(null, "B", null), turn()).proposal();

        assertThat(stableJson(proposal)).isEqualTo(expected("APPROVE_ROUTE",
                ",\"details\":[{\"code\":\"OPTION\",\"value\":\"B\"},{\"code\":\"OBJECTIVE\","
                        + "\"value\":\"AVOID_CONGESTION\"},{\"code\":\"DISTANCE_KM\",\"value\":\"38.2\"},"
                        + "{\"code\":\"DURATION_MIN\",\"value\":\"95\"},{\"code\":\"LATE_STOPS\",\"value\":\"2\"}],"
                        + "\"warning\":\"STALES_PLANS\",\"target\":{\"routePlanId\":55}"));
    }

    @Test
    void runOptimizationCard() {
        tripIn(TripStatus.PLANNED);
        TripPackageResolver packages = mock(TripPackageResolver.class);
        OptimizationJobRepository jobs = mock(OptimizationJobRepository.class);
        CreditService credits = mock(CreditService.class);
        when(deliveryStops.countByTripId(TRIP_ID)).thenReturn(4L);
        List<CargoPackage> twelve = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            twelve.add(mock(CargoPackage.class));
        }
        when(packages.packagesOfTrip(TRIP_ID)).thenReturn(twelve);
        when(credits.getPricing(COMPANY)).thenReturn(CreditPricingResponse.builder().optimizationCost(2)
                .unlimited(false).build());
        when(credits.getBalance(COMPANY)).thenReturn(CreditBalanceResponse.builder().companyId(COMPANY).balance(10)
                .isUnlimited(false).build());

        ActionProposal proposal = new RunOptimizationCard(currentUser, trips, deliveryStops, packages, jobs, credits)
                .draft(new CardRequest(null, null, null), turn()).proposal();

        assertThat(stableJson(proposal)).isEqualTo(expected("RUN_OPTIMIZATION",
                ",\"details\":[{\"code\":\"STOPS\",\"value\":\"4\"},{\"code\":\"PACKAGES\",\"value\":\"12\"},"
                        + "{\"code\":\"VEHICLE\",\"value\":\"Hino 500 (51C-123.45)\"},"
                        + "{\"code\":\"DEPARTURE\",\"value\":\"2026-11-28T07:30:00\"}],"
                        + "\"warning\":\"USES_CREDIT\",\"creditCost\":2,\"creditBalance\":10"));
    }

    @Test
    void approvePlanCard() {
        tripIn(TripStatus.PLANNED);
        LoadPlanQueryService loadPlans = mock(LoadPlanQueryService.class);
        List<PlacementDetailResponse> placed = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            placed.add(PlacementDetailResponse.builder().build());
        }
        when(loadPlans.getTripLoadPlans(TRIP_ID)).thenReturn(TripLoadPlansResponse.builder().tripId(TRIP_ID)
                .plans(List.of(LoadPlanDetailResponse.builder().id(32L).tripId(TRIP_ID).jobId(11L)
                        .candidateLabel("B").approved(false).stale(false).volumeUtilization(new BigDecimal("0.7849"))
                        .rehandlingCount(2).placements(placed).unplaced(List.of(UnplacedPackageResponse.builder()
                                .build())).build())).build());

        ActionProposal proposal = new ApprovePlanCard(currentUser, trips, loadPlans)
                .draft(new CardRequest(null, "B", null), turn()).proposal();

        assertThat(stableJson(proposal)).isEqualTo(expected("APPROVE_PLAN",
                ",\"details\":[{\"code\":\"OPTION\",\"value\":\"B\"},{\"code\":\"VOLUME_PERCENT\",\"value\":\"78.5\"},"
                        + "{\"code\":\"PLACED\",\"value\":\"12\"},{\"code\":\"UNPLACED\",\"value\":\"1\"},"
                        + "{\"code\":\"REHANDLING\",\"value\":\"2\"}],\"warning\":\"NO_UNDO\","
                        + "\"target\":{\"loadPlanId\":32}"));
    }

    @Test
    void approveClaimCard() {
        Trip trip = tripIn(TripStatus.DRAFT);
        TripClaimRepository claims = mock(TripClaimRepository.class);
        when(claims.findByIdAndCompanyId(5L, COMPANY)).thenReturn(Optional.of(TripClaim.builder().id(5L).trip(trip)
                .status(TripClaimStatus.PENDING).build()));
        when(deliveryStops.countByTripId(TRIP_ID)).thenReturn(4L);
        AssistantTurn turn = turn();
        turn.claimRefFor(5L, TRIP_CODE, "Nguyễn Văn An");

        ActionProposal proposal = new ApproveClaimCard(currentUser, trips, claims, deliveryStops)
                .draft(new CardRequest(null, null, "DN1"), turn).proposal();

        assertThat(stableJson(proposal)).isEqualTo(expected("APPROVE_CLAIM",
                ",\"details\":[{\"code\":\"DRIVER\",\"value\":\"Nguyễn Văn An\"},{\"code\":\"STOPS\",\"value\":\"4\"},"
                        + "{\"code\":\"DEPARTURE\",\"value\":\"2026-11-28T07:30:00\"}],\"target\":{\"claimId\":5}"));
    }
}
