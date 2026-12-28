package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.goong.LatLng;
import fu.se184491.loadmaster_be.dto.route.StopSequenceRequest;
import fu.se184491.loadmaster_be.dto.route.StopSequenceResult;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.exception.MissingCoordinatesException;
import fu.se184491.loadmaster_be.exception.RouteOptimizationUnavailableException;
import fu.se184491.loadmaster_be.exception.ServiceUnavailableException;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs;
import fu.se184491.loadmaster_be.service.planning.RequirementCargoPriority;
import fu.se184491.loadmaster_be.service.route.RouteOptimizationService;
import fu.se184491.loadmaster_be.service.route.RoutePlanWriter;
import fu.se184491.loadmaster_be.service.route.StopOrderWriter;
import fu.se184491.loadmaster_be.service.route.StopSequenceOptimizer;
import fu.se184491.loadmaster_be.service.route.StopSequenceOptimizer.SequencePolicy;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * F-08 Goong Maps route optimization. The Spring code builds the Goong duration matrix and orders stops with
 * {@link StopSequenceOptimizer}: greedy nearest-next-stop with a deadline-risk jump (slack &lt;= 30 min) for plans A/B, and
 * deadline-first for plan C. There is no 2-opt pass (see gap list). Goong is mocked.
 */
@ExtendWith(MockitoExtension.class)
class CommitmentF08RouteOptimizationTest {

    private static final LocalDateTime DEPARTURE = LocalDateTime.of(2026, 12, 1, 8, 0);
    private static final int SERVICE_SECONDS = 15 * 60;

    @Mock private TripRepository tripRepository;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private GoongMapsClient goongMapsClient;
    @Mock private RoutePlanWriter routePlanWriter;
    @Mock private RoutePlanRepository routePlanRepository;
    @Mock private TripPackageResolver tripPackageResolver;
    @Mock private TripStatusService tripStatusService;
    @Mock private RequirementCargoPriority requirementCargoPriority;
    @Mock private LoadPlanRepository loadPlanRepository;
    @Mock private SupersededLoadJobs supersededLoadJobs;

    private final StopSequenceOptimizer optimizer = new StopSequenceOptimizer();

    private RouteOptimizationService routeService() {
        return new RouteOptimizationService(tripRepository, deliveryStopRepository, auditLogRepository, goongMapsClient,
                routePlanWriter, routePlanRepository, tripPackageResolver, tripStatusService,
                new StopOrderWriter(deliveryStopRepository, requirementCargoPriority, loadPlanRepository, tripStatusService,
                        supersededLoadJobs));
    }

    private static StopSequenceRequest.Stop stop(long id, LocalDateTime deadline) {
        return new StopSequenceRequest.Stop(id, 10.7, 106.7, deadline, 1, 2);
    }

    private static StopSequenceRequest request(int[][] seconds, StopSequenceRequest.Stop... stops) {
        return new StopSequenceRequest(new LatLng(10.85, 106.77), List.of(stops), seconds);
    }

    @Test
    @DisplayName("TC-F08-01 – five stops without deadlines are visited nearest-next on the Goong duration matrix (1..5)")
    void tcF08_01_fiveStopsAreSequencedNearestNext() {
        int[][] seconds = {
                {0, 500, 200, 800, 1000, 650},
                {500, 0, 300, 500, 800, 250},
                {200, 300, 0, 700, 900, 600},
                {800, 500, 700, 0, 200, 350},
                {1000, 800, 900, 200, 0, 450},
                {650, 250, 600, 350, 450, 0}};
        StopSequenceRequest five = request(seconds, stop(101, null), stop(102, null), stop(103, null), stop(104, null),
                stop(105, null));

        StopSequenceResult result = optimizer.optimize(five, DEPARTURE, SequencePolicy.NEAREST_WITH_DEADLINE_RISK);

        assertEquals(List.of(102L, 101L, 105L, 103L, 104L), result.getOrderedStops());
        // 200 + 300 + 250 + 350 + 200 s of driving + 15 min service at each of the 5 stops
        assertEquals(1300 + 5 * SERVICE_SECONDS, result.getEstimatedTotalDuration());
        assertEquals(List.of(), result.getDeadlineMissedStops());
    }

    @Test
    @DisplayName("TC-F08-02 – a stop about to miss its deadline is visited first; an impossible deadline is reported, not hidden")
    void tcF08_02_deadlineRiskJumpsAheadAndMissesAreReported() {
        int[][] seconds = {
                {0, 300, 900, 400},
                {300, 0, 400, 300},
                {900, 400, 0, 500},
                {400, 300, 500, 0}};
        StopSequenceRequest req = request(seconds,
                stop(1, null),                          // A: nearest, no deadline
                stop(2, DEPARTURE.plusSeconds(3000)),   // B: reachable on time
                stop(3, DEPARTURE.plusSeconds(100)));   // C: 400 s away, due after 100 s -> impossible

        StopSequenceResult result = optimizer.optimize(req, DEPARTURE, SequencePolicy.NEAREST_WITH_DEADLINE_RISK);

        assertEquals(List.of(3L, 2L, 1L), result.getOrderedStops());
        assertEquals(List.of(3L), result.getDeadlineMissedStops());
        assertEquals(400 + 500 + 400 + 3 * SERVICE_SECONDS, result.getEstimatedTotalDuration());
    }

    @Test
    @DisplayName("TC-F08-03 – boundary: slack of exactly 30 min triggers the deadline jump, 30 min + 1 s does not")
    void tcF08_03_thirtyMinuteSlackBoundary() {
        int[][] seconds = {
                {0, 600, 1200},
                {600, 0, 700},
                {1200, 700, 0}};
        StopSequenceRequest atRisk = request(seconds, stop(1, null), stop(2, DEPARTURE.plusSeconds(1200 + 1800)));
        StopSequenceRequest notYet = request(seconds, stop(1, null), stop(2, DEPARTURE.plusSeconds(1200 + 1801)));

        assertEquals(List.of(2L, 1L),
                optimizer.optimize(atRisk, DEPARTURE, SequencePolicy.NEAREST_WITH_DEADLINE_RISK).getOrderedStops());
        assertEquals(List.of(1L, 2L),
                optimizer.optimize(notYet, DEPARTURE, SequencePolicy.NEAREST_WITH_DEADLINE_RISK).getOrderedStops());
    }

    @Test
    @DisplayName("TC-F08-04 – plan C (deadline first) visits the earlier deadline first even when it is farther")
    void tcF08_04_deadlineFirstPolicyForPlanC() {
        int[][] seconds = {
                {0, 300, 900},
                {300, 0, 700},
                {900, 700, 0}};
        StopSequenceRequest req = request(seconds,
                stop(1, DEPARTURE.plusHours(5)), stop(2, DEPARTURE.plusHours(2)));

        assertEquals(List.of(1L, 2L),
                optimizer.optimize(req, DEPARTURE, SequencePolicy.NEAREST_WITH_DEADLINE_RISK).getOrderedStops());
        assertEquals(List.of(2L, 1L),
                optimizer.optimize(req, DEPARTURE, SequencePolicy.DEADLINE_FIRST).getOrderedStops());
    }

    private Trip draftTrip() {
        return Trip.builder().id(10L).company(Company.builder().id(1L).build()).status(TripStatus.DRAFT)
                .originLatitude(new BigDecimal("10.85")).originLongitude(new BigDecimal("106.77"))
                .departureTime(DEPARTURE).build();
    }

    private static DeliveryStop deliveryStop(long id, String lat, String lng) {
        return DeliveryStop.builder().id(id).stopSequence((int) id)
                .latitude(lat == null ? null : new BigDecimal(lat))
                .longitude(lng == null ? null : new BigDecimal(lng)).build();
    }

    @Test
    @DisplayName("TC-F08-05 – Goong Maps unavailable: sync run throws RouteOptimizationUnavailable and saves no candidates")
    void tcF08_05_goongUnavailableStopsTheRun() {
        when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(draftTrip()));
        when(deliveryStopRepository.findByTripIdWithRequirementOrderByStopSequenceAsc(10L)).thenReturn(new ArrayList<>(
                List.of(deliveryStop(1, "10.77", "106.70"), deliveryStop(2, "10.73", "106.72"))));
        when(goongMapsClient.getDistanceMatrix(anyList(), anyList()))
                .thenThrow(new ServiceUnavailableException("Goong down", new RuntimeException("timeout")));

        assertThrows(RouteOptimizationUnavailableException.class, () -> routeService().optimizeRoute(1L, 10L, 9L));

        verify(routePlanRepository, never()).save(any());
        verify(auditLogRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F08-06 – a stop without coordinates or a trip already loading is rejected before Goong is called")
    void tcF08_06_missingCoordinatesOrLockedTripIsRejectedBeforeGoong() {
        when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(draftTrip()));
        when(deliveryStopRepository.findByTripIdWithRequirementOrderByStopSequenceAsc(10L)).thenReturn(new ArrayList<>(
                List.of(deliveryStop(1, "10.77", "106.70"), deliveryStop(2, null, null))));

        MissingCoordinatesException missing = assertThrows(MissingCoordinatesException.class,
                () -> routeService().optimizeRoute(1L, 10L, 9L));
        assertEquals("Delivery stop 2 is missing latitude or longitude", missing.getMessage());

        Trip loading = draftTrip();
        loading.setStatus(TripStatus.LOADING);
        when(tripRepository.findByIdAndCompanyId(11L, 1L)).thenReturn(Optional.of(loading));
        AppException locked = assertThrows(AppException.class, () -> routeService().optimizeRoute(1L, 11L, 9L));
        assertEquals(ErrorCode.TRIP_NOT_EDITABLE, locked.getErrorCode());

        verifyNoInteractions(goongMapsClient);
    }
}
