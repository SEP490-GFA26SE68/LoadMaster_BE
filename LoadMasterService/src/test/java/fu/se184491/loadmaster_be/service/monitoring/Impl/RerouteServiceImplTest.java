package fu.se184491.loadmaster_be.service.monitoring.Impl;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.goong.DirectionsResponse;
import fu.se184491.loadmaster_be.dto.goong.LatLng;
import fu.se184491.loadmaster_be.dto.response.monitoring.RerouteProposalResponse;
import fu.se184491.loadmaster_be.entity.monitoring.GpsTracking;
import fu.se184491.loadmaster_be.entity.monitoring.TripReroute;
import fu.se184491.loadmaster_be.entity.route.RouteLeg;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.route.RouteSuggestion;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.monitoring.GpsTrackingRepository;
import fu.se184491.loadmaster_be.repository.monitoring.TripRerouteRepository;
import fu.se184491.loadmaster_be.repository.route.RouteLegRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.route.RouteSuggestionRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.monitoring.EtaCalculationService;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.route.RoutePlanWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.se184491.loadmaster_be.service.monitoring.Impl.RerouteOptionsTest.goongRoute;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RerouteServiceImplTest {

    @Mock private TripLookupHelper tripLookupHelper;
    @Mock private GpsTrackingRepository gpsTrackingRepository;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private TripRerouteRepository tripRerouteRepository;
    @Mock private GoongMapsClient goongMapsClient;
    @Mock private UserRepository userRepository;
    @Mock private RoutePlanRepository routePlanRepository;
    @Mock private RouteLegRepository routeLegRepository;
    @Mock private RouteSuggestionRepository routeSuggestionRepository;
    @Mock private RoutePlanWriter routePlanWriter;
    @Mock private TripRepository tripRepository;
    @Mock private EtaCalculationService etaCalculationService;

    @InjectMocks private RerouteServiceImpl service;

    private final Trip trip = Trip.builder().id(9L).tripCode("TRIP-009").status(TripStatus.IN_TRANSIT).build();
    private final GpsTracking gps = GpsTracking.builder()
            .latitude(new BigDecimal("10.7800000"))
            .longitude(new BigDecimal("106.7000000"))
            .build();
    private final DeliveryStop stop1 = DeliveryStop.builder()
            .id(11L)
            .stopSequence(1)
            .status(DeliveryStopStatus.PENDING)
            .latitude(new BigDecimal("10.8000000"))
            .longitude(new BigDecimal("106.7200000"))
            .plannedArrival(LocalDateTime.of(2026, 11, 12, 9, 0))
            .build();
    private final DeliveryStop stop2 = DeliveryStop.builder()
            .id(12L)
            .stopSequence(2)
            .status(DeliveryStopStatus.PENDING)
            .latitude(new BigDecimal("10.8500000"))
            .longitude(new BigDecimal("106.7600000"))
            .plannedArrival(LocalDateTime.of(2026, 11, 12, 9, 30))
            .build();

    @Test
    void proposeStoresRealGoongPolylinesWhenAlternativesExist() {
        when(tripLookupHelper.requireTrip("TRIP-009", 1L)).thenReturn(trip);
        when(gpsTrackingRepository.findFirstByTripIdOrderByRecordedAtDescIdDesc(9L)).thenReturn(Optional.of(gps));
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(9L)).thenReturn(List.of(stop1));
        when(goongMapsClient.getDirections(any(LatLng.class), any(LatLng.class), eq(true)))
                .thenReturn(new DirectionsResponse(List.of(
                        goongRoute(20_000, 1800, "poly-a"),
                        goongRoute(26_000, 2000, "poly-b"),
                        goongRoute(32_000, 1400, "poly-c"))));
        when(tripRerouteRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        RerouteProposalResponse proposal = service.propose("TRIP-009", 1L);

        assertThat(proposal.getIsMockResult()).isFalse();
        assertThat(proposal.getOptions()).extracting(option -> option.getRoute())
                .containsExactly("BYPASS", "RING_ROAD", "HIGHWAY");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<TripReroute> captor = ArgumentCaptor.forClass(TripReroute.class);
        verify(tripRerouteRepository).save(captor.capture());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> stored = (List<Map<String, Object>>) captor.getValue().getProposalJson().get("options");
        assertThat(stored).extracting(row -> row.get("polyline")).containsExactly("poly-a", "poly-b", "poly-c");
        assertThat(stored.get(2).get("durationSeconds")).isEqualTo(1400);
    }

    @Test
    void proposeFallsBackToScaledOptionsWhenGoongHasNoAlternative() {
        when(tripLookupHelper.requireTrip("TRIP-009", 1L)).thenReturn(trip);
        when(gpsTrackingRepository.findFirstByTripIdOrderByRecordedAtDescIdDesc(9L)).thenReturn(Optional.of(gps));
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(9L)).thenReturn(List.of(stop1));
        when(goongMapsClient.getDirections(any(LatLng.class), any(LatLng.class), eq(true)))
                .thenReturn(new DirectionsResponse(List.of(goongRoute(20_000, 1800, "only"))));
        when(tripRerouteRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        RerouteProposalResponse proposal = service.propose("TRIP-009", 1L);

        assertThat(proposal.getIsMockResult()).isTrue();
        assertThat(proposal.getOptions()).extracting(option -> option.getRoute())
                .containsExactly("BYPASS", "RING_ROAD", "HIGHWAY");
    }

    @Test
    void confirmAppliesChosenPolylineAndRecomputesRemainingPendingLegs() {
        RoutePlan active = RoutePlan.builder().id(50L).trip(trip).planVersion(1).isActive(true).build();
        RouteLeg first = RouteLeg.builder()
                .id(1L)
                .routePlan(active)
                .legSequence(1)
                .endStop(stop1)
                .distanceMeters(20_000)
                .durationSeconds(1800)
                .polyline("old-first")
                .build();
        RouteLeg second = RouteLeg.builder()
                .id(2L)
                .routePlan(active)
                .legSequence(2)
                .startStop(stop1)
                .endStop(stop2)
                .distanceMeters(15_000)
                .durationSeconds(1200)
                .polyline("old-second")
                .build();
        Map<String, Object> selected = new HashMap<>();
        selected.put("route", "HIGHWAY");
        selected.put("distanceKm", 32.0);
        selected.put("durationMinutes", 23);
        selected.put("distanceMeters", 32_000);
        selected.put("durationSeconds", 1400);
        selected.put("extraMs", 0);
        selected.put("eta", "2026-11-12T08:23:00");
        selected.put("polyline", "chosen_poly");
        Map<String, Object> proposalJson = new HashMap<>();
        proposalJson.put("options", List.of(Map.of("route", "BYPASS"), selected));
        TripReroute pending = TripReroute.builder()
                .trip(trip)
                .stopId(11L)
                .stopNumber(1)
                .proposalJson(proposalJson)
                .build();
        RoutePlan nextPlan = RoutePlan.builder()
                .id(51L)
                .trip(trip)
                .planVersion(2)
                .totalDistanceMeters(44_000)
                .totalDurationSeconds(2300)
                .isActive(true)
                .build();

        when(tripLookupHelper.requireTrip("TRIP-009", 1L)).thenReturn(trip);
        when(tripRerouteRepository.findFirstByTripIdOrderByRequestedAtDescIdDesc(9L)).thenReturn(Optional.of(pending));
        when(tripRerouteRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(routePlanRepository.findByTripIdAndIsActiveTrue(9L)).thenReturn(Optional.of(active));
        when(routeLegRepository.findByRoutePlanIdOrderByLegSequenceAsc(50L)).thenReturn(List.of(first, second));
        when(routeSuggestionRepository.save(any())).thenAnswer(invocation -> {
            RouteSuggestion suggestion = invocation.getArgument(0);
            suggestion.setId(77L);
            return suggestion;
        });
        when(routePlanWriter.cloneActiveWithLegOverrides(eq(trip), eq(active), anyList(), any())).thenReturn(nextPlan);
        when(tripRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(gpsTrackingRepository.findFirstByTripIdOrderByRecordedAtDescIdDesc(9L)).thenReturn(Optional.of(gps));
        when(goongMapsClient.getDirections(
                eq(new LatLng(10.8, 106.72)),
                eq(new LatLng(10.85, 106.76)),
                eq(true)))
                .thenReturn(new DirectionsResponse(List.of(
                        goongRoute(12_000, 3600, "remaining-slow"),
                        goongRoute(13_000, 800, "remaining-fast"))));

        service.confirm("TRIP-009", 1, 1L, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<Long, RoutePlanWriter.LegOverride>> captor = ArgumentCaptor.forClass(Map.class);
        verify(routePlanWriter).cloneActiveWithLegOverrides(eq(trip), eq(active), anyList(), captor.capture());
        Map<Long, RoutePlanWriter.LegOverride> overrides = captor.getValue();
        assertThat(overrides.get(1L).polyline()).isEqualTo("chosen_poly");
        assertThat(overrides.get(1L).distanceMeters()).isEqualTo(32_000);
        assertThat(overrides.get(2L).polyline()).isEqualTo("remaining-fast");
        assertThat(overrides.get(2L).durationSeconds()).isEqualTo(800);
        assertThat(trip.getRoutePlan().get("planVersion")).isEqualTo(2);
        verify(goongMapsClient, never()).getDirections(any(LatLng.class), any(LatLng.class), eq(false));
        verify(etaCalculationService).recalculateAndAlert(trip, gps);
    }

    @Test
    void confirmDoesNotCallDefaultDirectionsWhenProposalHasPolyline() {
        RoutePlan active = RoutePlan.builder().id(50L).trip(trip).planVersion(1).isActive(true).build();
        RouteLeg only = RouteLeg.builder()
                .id(1L)
                .legSequence(1)
                .endStop(stop1)
                .distanceMeters(20_000)
                .durationSeconds(1800)
                .polyline("old")
                .build();
        Map<String, Object> selected = new HashMap<>();
        selected.put("route", "BYPASS");
        selected.put("distanceKm", 20.0);
        selected.put("durationMinutes", 30);
        selected.put("distanceMeters", 20_000);
        selected.put("durationSeconds", 1800);
        selected.put("polyline", "kept");
        TripReroute pending = TripReroute.builder()
                .trip(trip)
                .stopId(11L)
                .stopNumber(1)
                .proposalJson(Map.of("options", List.of(selected)))
                .build();
        when(tripLookupHelper.requireTrip("TRIP-009", 1L)).thenReturn(trip);
        when(tripRerouteRepository.findFirstByTripIdOrderByRequestedAtDescIdDesc(9L)).thenReturn(Optional.of(pending));
        when(tripRerouteRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(routePlanRepository.findByTripIdAndIsActiveTrue(9L)).thenReturn(Optional.of(active));
        when(routeLegRepository.findByRoutePlanIdOrderByLegSequenceAsc(50L)).thenReturn(List.of(only));
        when(routeSuggestionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(routePlanWriter.cloneActiveWithLegOverrides(eq(trip), eq(active), anyList(), any()))
                .thenReturn(RoutePlan.builder().id(51L).planVersion(2).build());
        when(tripRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(gpsTrackingRepository.findFirstByTripIdOrderByRecordedAtDescIdDesc(9L)).thenReturn(Optional.of(gps));

        service.confirm("TRIP-009", 0, 1L, null);

        verify(goongMapsClient, never()).getDirections(any(LatLng.class), any(LatLng.class), anyBoolean());
    }
}
