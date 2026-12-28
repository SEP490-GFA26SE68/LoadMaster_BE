package fu.se184491.loadmaster_be.service.monitoring.Impl;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.constant.monitoring.RerouteRouteType;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.goong.DirectionsResponse;
import fu.se184491.loadmaster_be.dto.goong.LatLng;
import fu.se184491.loadmaster_be.dto.response.monitoring.RerouteOptionResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.RerouteProposalResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.TripRerouteResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.monitoring.GpsTracking;
import fu.se184491.loadmaster_be.entity.monitoring.TripReroute;
import fu.se184491.loadmaster_be.entity.route.RouteLeg;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.route.RouteSuggestion;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.exception.ServiceUnavailableException;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.monitoring.GpsTrackingRepository;
import fu.se184491.loadmaster_be.repository.monitoring.TripRerouteRepository;
import fu.se184491.loadmaster_be.repository.route.RouteLegRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.route.RouteSuggestionRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.monitoring.EtaCalculationService;
import fu.se184491.loadmaster_be.service.monitoring.MonitoringTime;
import fu.se184491.loadmaster_be.service.monitoring.RerouteService;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.route.RoutePlanWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Slf4j
public class RerouteServiceImpl implements RerouteService {

    private static final double FALLBACK_SPEED_KMH = 30.0;
    /** Tuyến thay thế (ước lượng): quãng đường dài thêm so với đường gốc và tốc độ trung bình. */
    static final double BYPASS_DISTANCE_FACTOR = 1.15;
    static final double BYPASS_SPEED_KMH = 50.0;
    static final double RING_ROAD_DISTANCE_FACTOR = 1.30;
    static final double RING_ROAD_SPEED_KMH = 55.0;
    static final double HIGHWAY_DISTANCE_FACTOR = 1.50;
    static final double HIGHWAY_SPEED_KMH = 80.0;
    /** Cao tốc chỉ đề xuất khi chặng đủ dài (fallback ước lượng). */
    static final double HIGHWAY_MIN_KM = 15.0;
    static final double BYPASS_RATIO_MAX = 1.08;
    static final double HIGHWAY_RATIO_MIN = 1.15;

    private final TripLookupHelper tripLookupHelper;
    private final GpsTrackingRepository gpsTrackingRepository;
    private final DeliveryStopRepository deliveryStopRepository;
    private final TripRerouteRepository tripRerouteRepository;
    private final GoongMapsClient goongMapsClient;
    private final UserRepository userRepository;
    private final RoutePlanRepository routePlanRepository;
    private final RouteLegRepository routeLegRepository;
    private final RouteSuggestionRepository routeSuggestionRepository;
    private final RoutePlanWriter routePlanWriter;
    private final TripRepository tripRepository;
    private final EtaCalculationService etaCalculationService;

    @Override
    @Transactional
    public RerouteProposalResponse propose(String tripIdOrCode, Long companyId) {
        Trip trip = tripLookupHelper.requireTrip(tripIdOrCode, companyId);
        if (trip.getStatus() != TripStatus.IN_TRANSIT) {
            throw new AppException(ErrorCode.GPS_TRIP_NOT_IN_TRANSIT);
        }

        GpsTracking gps = gpsTrackingRepository.findFirstByTripIdOrderByRecordedAtDescIdDesc(trip.getId())
                .orElseThrow(() -> new AppException(ErrorCode.NO_GPS_LOCATION));

        DeliveryStop nextStop = deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(trip.getId()).stream()
                .filter(stop -> EnumSet.of(DeliveryStopStatus.PENDING, DeliveryStopStatus.ARRIVED).contains(stop.getStatus()))
                .findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.NO_PENDING_DELIVERY_STOP));
        if (nextStop.getLatitude() == null || nextStop.getLongitude() == null) {
            throw new AppException(ErrorCode.MISSING_STOP_COORDINATES, Map.of("stopIds", List.of(nextStop.getId())));
        }

        LatLng from = new LatLng(gps.getLatitude().doubleValue(), gps.getLongitude().doubleValue());
        LatLng to = new LatLng(nextStop.getLatitude().doubleValue(), nextStop.getLongitude().doubleValue());
        LocalDateTime requestedAt = MonitoringTime.now();

        List<DirectionsResponse.Route> goongRoutes = directionsRoutes(from, to, true);
        boolean mock = goongRoutes.size() < 2;
        List<ProposedRoute> proposed = mock
                ? scaledFallback(goongRoutes, from, to, requestedAt)
                : fromGoong(goongRoutes, requestedAt);

        List<RerouteOptionResponse> options = proposed.stream().map(ProposedRoute::option).toList();
        RerouteProposalResponse proposal = RerouteProposalResponse.builder()
                .tripId(trip.getTripCode())
                .requestedAt(MonitoringTime.toIso(requestedAt))
                .stopId(String.valueOf(nextStop.getId()))
                .stopNumber(nextStop.getStopSequence())
                .options(options)
                .isMockResult(mock)
                .build();

        tripRerouteRepository.save(TripReroute.builder()
                .trip(trip)
                .stopId(nextStop.getId())
                .stopNumber(nextStop.getStopSequence())
                .proposalJson(toProposalMap(proposal, proposed))
                .requestedAt(requestedAt)
                .build());

        return proposal;
    }

    @Override
    @Transactional
    public TripRerouteResponse confirm(String tripIdOrCode, int routeIndex, Long companyId, Long confirmerUserId) {
        Trip trip = tripLookupHelper.requireTrip(tripIdOrCode, companyId);
        TripReroute latest = tripRerouteRepository.findFirstByTripIdOrderByRequestedAtDescIdDesc(trip.getId())
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_REROUTE_INDEX));

        if (latest.getConfirmedAt() != null) {
            throw new AppException(ErrorCode.INVALID_REROUTE_INDEX);
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> optionMaps = (List<Map<String, Object>>) latest.getProposalJson().get("options");
        if (optionMaps == null || routeIndex < 0 || routeIndex >= optionMaps.size()) {
            throw new AppException(ErrorCode.INVALID_REROUTE_INDEX);
        }

        Map<String, Object> selected = optionMaps.get(routeIndex);
        User confirmer = confirmerUserId != null
                ? userRepository.findById(confirmerUserId).orElse(null)
                : null;
        LocalDateTime confirmedAt = MonitoringTime.now();

        TripRerouteResponse response = TripRerouteResponse.builder()
                .index(routeIndex)
                .route(stringVal(selected.get("route")))
                .distanceKm(doubleVal(selected.get("distanceKm")))
                .durationMinutes(intVal(selected.get("durationMinutes")))
                .extraMs(longVal(selected.get("extraMs")))
                .eta(stringVal(selected.get("eta")))
                .stopNumber(latest.getStopNumber())
                .confirmedAt(MonitoringTime.toIso(confirmedAt))
                .confirmedBy(confirmer != null ? String.valueOf(confirmer.getId()) : null)
                .build();

        latest.setSelectedIndex(routeIndex);
        latest.setConfirmedAt(confirmedAt);
        latest.setConfirmedBy(confirmer);
        latest.setConfirmedJson(toConfirmedMap(response));
        tripRerouteRepository.save(latest);

        applyConfirmedRerouteToRoutePlan(trip, latest, selected, confirmedAt);
        refreshEtas(trip);

        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, TripRerouteResponse> latestConfirmedByTripIds(
            Collection<Long> tripIds
    ) {
        Map<Long, TripRerouteResponse> result = new HashMap<>();

        if (tripIds == null || tripIds.isEmpty()) {
            return result;
        }

        List<TripReroute> reroutes =
                tripRerouteRepository.findLatestConfirmedByTripIds(tripIds);

        for (TripReroute reroute : reroutes) {
            TripRerouteResponse response = fromEntity(reroute);

            if (response != null) {
                result.put(reroute.getTrip().getId(), response);
            }
        }

        return result;
    }

    /**
     * Bridges monitoring TripReroute into canonical RouteSuggestion + new RoutePlan version.
     * Uses the chosen proposal polyline; remaining PENDING legs are recomputed with Goong.
     */
    private void applyConfirmedRerouteToRoutePlan(
            Trip trip,
            TripReroute reroute,
            Map<String, Object> selected,
            LocalDateTime confirmedAt
    ) {
        Optional<RoutePlan> activeOpt = routePlanRepository.findByTripIdAndIsActiveTrue(trip.getId());
        if (activeOpt.isEmpty()) {
            log.debug("No active RoutePlan for trip {} — skip route bridge on reroute confirm", trip.getId());
            return;
        }
        RoutePlan active = activeOpt.get();
        List<RouteLeg> legs = routeLegRepository.findByRoutePlanIdOrderByLegSequenceAsc(active.getId());
        if (legs.isEmpty()) {
            return;
        }

        RouteLeg targetLeg = legs.stream()
                .filter(leg -> reroute.getStopId() != null
                        && leg.getEndStop() != null
                        && reroute.getStopId().equals(leg.getEndStop().getId()))
                .findFirst()
                .orElse(legs.getFirst());

        int selectedDistanceMeters = metersOf(selected, targetLeg.getDistanceMeters());
        int selectedDurationSeconds = secondsOf(selected, targetLeg.getDurationSeconds());
        String polyline = stringVal(selected.get("polyline"));
        List<Map<String, Object>> steps = stepsVal(selected.get("steps"));
        if (polyline == null || polyline.isBlank()) {
            DirectionsResponse.Route refreshed = refreshDirections(trip, targetLeg);
            if (refreshed != null) {
                if (refreshed.getPolyline() != null) {
                    polyline = refreshed.getPolyline();
                }
                List<Map<String, Object>> guidance = refreshed.toGuidanceSteps();
                if (!guidance.isEmpty()) {
                    steps = guidance;
                }
                if (refreshed.getDistanceMeters() > 0) {
                    selectedDistanceMeters = (int) refreshed.getDistanceMeters();
                }
                if (refreshed.getDurationSeconds() > 0) {
                    selectedDurationSeconds = (int) refreshed.getDurationSeconds();
                }
            } else {
                polyline = targetLeg.getPolyline();
                if (steps == null) {
                    steps = targetLeg.getSteps();
                }
            }
        }

        Integer distanceDiff = selectedDistanceMeters - zero(targetLeg.getDistanceMeters());
        Integer durationDiff = selectedDurationSeconds - zero(targetLeg.getDurationSeconds());
        String suggestionType = stringVal(selected.get("route"));
        if (suggestionType == null) {
            suggestionType = "REROUTE";
        }

        RouteSuggestion suggestion = routeSuggestionRepository.save(RouteSuggestion.builder()
                .routeLeg(targetLeg)
                .suggestionType(suggestionType)
                .distanceDiffMeters(distanceDiff)
                .durationDiffSeconds(durationDiff)
                .proposedPolyline(polyline)
                .isAccepted(true)
                .build());

        LocalDateTime etaAtTarget = confirmedAt.plusSeconds(selectedDurationSeconds);
        Map<Long, RoutePlanWriter.LegOverride> overrides = new LinkedHashMap<>();
        overrides.put(targetLeg.getId(), new RoutePlanWriter.LegOverride(
                selectedDistanceMeters, selectedDurationSeconds, polyline, steps));
        overrides.putAll(remainingLegOverrides(targetLeg, legs, etaAtTarget));

        RoutePlan newPlan = routePlanWriter.cloneActiveWithLegOverrides(trip, active, legs, overrides);

        Map<String, Object> cache = trip.getRoutePlan() != null
                ? new HashMap<>(trip.getRoutePlan())
                : new HashMap<>();
        cache.put("activeRoutePlanId", newPlan.getId());
        cache.put("planVersion", newPlan.getPlanVersion());
        cache.put("totalDistanceMeters", newPlan.getTotalDistanceMeters());
        cache.put("totalTravelDurationSeconds", newPlan.getTotalDurationSeconds());
        cache.put("lastRerouteSuggestionId", suggestion.getId());
        trip.setRoutePlan(cache);
        tripRepository.save(trip);
    }

    private Map<Long, RoutePlanWriter.LegOverride> remainingLegOverrides(
            RouteLeg targetLeg,
            List<RouteLeg> legs,
            LocalDateTime etaAtTarget
    ) {
        Map<Long, RoutePlanWriter.LegOverride> overrides = new LinkedHashMap<>();
        LocalDateTime eta = etaAtTarget;
        DeliveryStop previousEnd = targetLeg.getEndStop();
        int targetSequence = targetLeg.getLegSequence() == null ? 0 : targetLeg.getLegSequence();
        for (RouteLeg leg : legs) {
            int sequence = leg.getLegSequence() == null ? 0 : leg.getLegSequence();
            if (sequence <= targetSequence) {
                continue;
            }
            DeliveryStop end = leg.getEndStop();
            if (end != null && end.getStatus() == DeliveryStopStatus.COMPLETED) {
                previousEnd = end;
                eta = eta.plusSeconds(zero(leg.getDurationSeconds()));
                continue;
            }
            LatLng from = coords(previousEnd);
            LatLng to = coords(end);
            if (from == null || to == null) {
                eta = eta.plusSeconds(zero(leg.getDurationSeconds()));
                previousEnd = end != null ? end : previousEnd;
                continue;
            }
            try {
                DirectionsResponse directions = goongMapsClient.getDirections(from, to, true);
                List<DirectionsResponse.Route> routes = routesOf(directions);
                if (routes.isEmpty()) {
                    eta = eta.plusSeconds(zero(leg.getDurationSeconds()));
                    previousEnd = end != null ? end : previousEnd;
                    continue;
                }
                DirectionsResponse.Route chosen = pickForDeadline(routes, eta, end == null ? null : end.getPlannedArrival());
                int distance = (int) Math.max(1, chosen.getDistanceMeters());
                int duration = (int) Math.max(1, chosen.getDurationSeconds());
                List<Map<String, Object>> guidance = chosen.toGuidanceSteps();
                overrides.put(leg.getId(), new RoutePlanWriter.LegOverride(
                        distance,
                        duration,
                        chosen.getPolyline(),
                        guidance.isEmpty() ? leg.getSteps() : guidance));
                eta = eta.plusSeconds(duration);
            } catch (ServiceUnavailableException ex) {
                log.debug("Goong unavailable for remaining reroute leg {}: {}", leg.getId(), ex.getMessage());
                eta = eta.plusSeconds(zero(leg.getDurationSeconds()));
            } catch (Exception ex) {
                log.debug("Goong failed for remaining reroute leg {}: {}", leg.getId(), ex.getMessage());
                eta = eta.plusSeconds(zero(leg.getDurationSeconds()));
            }
            previousEnd = end != null ? end : previousEnd;
        }
        return overrides;
    }

    static DirectionsResponse.Route pickForDeadline(
            List<DirectionsResponse.Route> routes,
            LocalDateTime start,
            LocalDateTime deadline
    ) {
        DirectionsResponse.Route recommended = routes.getFirst();
        if (deadline == null) {
            return recommended;
        }
        LocalDateTime eta = start.plusSeconds(Math.max(0, recommended.getDurationSeconds()));
        if (!eta.isAfter(deadline)) {
            return recommended;
        }
        DirectionsResponse.Route fastest = recommended;
        for (DirectionsResponse.Route route : routes) {
            if (route.getDurationSeconds() > 0 && route.getDurationSeconds() < fastest.getDurationSeconds()) {
                fastest = route;
            }
        }
        return fastest;
    }

    private void refreshEtas(Trip trip) {
        GpsTracking gps = gpsTrackingRepository.findFirstByTripIdOrderByRecordedAtDescIdDesc(trip.getId()).orElse(null);
        if (gps == null) {
            return;
        }
        try {
            etaCalculationService.recalculateAndAlert(trip, gps);
        } catch (Exception ex) {
            log.debug("ETA refresh after reroute failed for trip {}: {}", trip.getId(), ex.getMessage());
        }
    }

    @Override
    public Optional<TripRerouteResponse> latestConfirmed(Long tripId) {
        return tripRerouteRepository.findFirstByTripIdAndConfirmedAtIsNotNullOrderByConfirmedAtDescIdDesc(tripId)
                .map(this::fromEntity);
    }

    private TripRerouteResponse fromEntity(TripReroute entity) {
        Map<String, Object> confirmed = entity.getConfirmedJson();
        if (confirmed == null) {
            return null;
        }
        return TripRerouteResponse.builder()
                .index(intVal(confirmed.get("index")))
                .route(stringVal(confirmed.get("route")))
                .distanceKm(doubleVal(confirmed.get("distanceKm")))
                .durationMinutes(intVal(confirmed.get("durationMinutes")))
                .extraMs(longVal(confirmed.get("extraMs")))
                .eta(stringVal(confirmed.get("eta")))
                .stopNumber(entity.getStopNumber())
                .confirmedAt(stringVal(confirmed.get("confirmedAt")))
                .confirmedBy(stringVal(confirmed.get("confirmedBy")))
                .build();
    }

    private List<DirectionsResponse.Route> directionsRoutes(LatLng from, LatLng to, boolean alternatives) {
        try {
            return routesOf(goongMapsClient.getDirections(from, to, alternatives));
        } catch (ServiceUnavailableException ex) {
            log.debug("Goong unavailable for reroute: {}", ex.getMessage());
        } catch (Exception ex) {
            log.debug("Goong failed for reroute: {}", ex.getMessage());
        }
        return List.of();
    }

    private static List<DirectionsResponse.Route> routesOf(DirectionsResponse directions) {
        if (directions == null || directions.getRoutes() == null) {
            return List.of();
        }
        return directions.getRoutes().stream()
                .filter(route -> route.getDistanceMeters() > 0 && route.getDurationSeconds() > 0)
                .toList();
    }

    static List<ProposedRoute> fromGoong(List<DirectionsResponse.Route> routes, LocalDateTime requestedAt) {
        DirectionsResponse.Route baselineRoute = routes.getFirst();
        LegMetrics baseline = new LegMetrics(
                baselineRoute.getDistanceMeters() / 1000.0,
                baselineRoute.getDurationSeconds());
        Set<RerouteRouteType> used = new LinkedHashSet<>();
        List<ProposedRoute> proposed = new ArrayList<>();
        int index = 0;
        for (DirectionsResponse.Route route : routes) {
            if (index >= 3) {
                break;
            }
            double km = route.getDistanceMeters() / 1000.0;
            long seconds = route.getDurationSeconds();
            RerouteRouteType type = labelOf(km, seconds, baseline, used);
            used.add(type);
            proposed.add(new ProposedRoute(
                    option(index, type, km, seconds, baseline, requestedAt),
                    (int) route.getDistanceMeters(),
                    (int) seconds,
                    route.getPolyline(),
                    route.toGuidanceSteps()));
            index++;
        }
        return proposed;
    }

    static RerouteRouteType labelOf(
            double distanceKm,
            long durationSeconds,
            LegMetrics baseline,
            Set<RerouteRouteType> used
    ) {
        double ratio = baseline.distanceKm <= 0 ? 1.0 : distanceKm / baseline.distanceKm;
        boolean faster = durationSeconds < baseline.durationSeconds;
        RerouteRouteType preferred;
        if (ratio <= BYPASS_RATIO_MAX) {
            preferred = RerouteRouteType.BYPASS;
        } else if (faster && ratio >= HIGHWAY_RATIO_MIN) {
            preferred = RerouteRouteType.HIGHWAY;
        } else {
            preferred = RerouteRouteType.RING_ROAD;
        }
        if (!used.contains(preferred)) {
            return preferred;
        }
        for (RerouteRouteType type : RerouteRouteType.values()) {
            if (!used.contains(type)) {
                return type;
            }
        }
        return preferred;
    }

    private List<ProposedRoute> scaledFallback(
            List<DirectionsResponse.Route> goongRoutes,
            LatLng from,
            LatLng to,
            LocalDateTime requestedAt
    ) {
        LegMetrics baseline;
        String polyline = null;
        List<Map<String, Object>> steps = List.of();
        if (!goongRoutes.isEmpty()) {
            DirectionsResponse.Route first = goongRoutes.getFirst();
            baseline = new LegMetrics(first.getDistanceMeters() / 1000.0, first.getDurationSeconds());
            polyline = first.getPolyline();
            steps = first.toGuidanceSteps();
        } else {
            double haversineKm = haversineKm(from.latitude(), from.longitude(), to.latitude(), to.longitude());
            long haversineSeconds = Math.max(1, Math.round((haversineKm / FALLBACK_SPEED_KMH) * 3600));
            baseline = new LegMetrics(haversineKm, haversineSeconds);
        }
        List<ProposedRoute> proposed = new ArrayList<>();
        int index = 0;
        for (RerouteOptionResponse option : buildOptions(baseline, requestedAt)) {
            boolean first = index == 0;
            proposed.add(new ProposedRoute(
                    option,
                    (int) Math.round(option.getDistanceKm() * 1000),
                    option.getDurationMinutes() * 60,
                    first ? polyline : null,
                    first ? steps : List.of()));
            index++;
        }
        return proposed;
    }

    /** Hai tuyến (đường tránh, vành đai), thêm cao tốc khi chặng đủ dài; thời gian = quãng đường / tốc độ của loại đường. */
    static List<RerouteOptionResponse> buildOptions(LegMetrics baseline, LocalDateTime requestedAt) {
        List<RerouteOptionResponse> options = new ArrayList<>();
        options.add(routeOption(0, RerouteRouteType.BYPASS, BYPASS_DISTANCE_FACTOR, BYPASS_SPEED_KMH, baseline, requestedAt));
        options.add(routeOption(1, RerouteRouteType.RING_ROAD, RING_ROAD_DISTANCE_FACTOR, RING_ROAD_SPEED_KMH, baseline, requestedAt));
        if (baseline.distanceKm >= HIGHWAY_MIN_KM) {
            options.add(routeOption(2, RerouteRouteType.HIGHWAY, HIGHWAY_DISTANCE_FACTOR, HIGHWAY_SPEED_KMH, baseline, requestedAt));
        }
        return options;
    }

    private static RerouteOptionResponse routeOption(int index, RerouteRouteType route, double distanceFactor,
                                                     double speedKmh, LegMetrics baseline, LocalDateTime requestedAt) {
        double km = baseline.distanceKm * distanceFactor;
        double seconds = Math.max(1, Math.round(km / speedKmh * 3600));
        return option(index, route, km, seconds, baseline, requestedAt);
    }

    private static RerouteOptionResponse option(
            int index,
            RerouteRouteType route,
            double distanceKm,
            double durationSeconds,
            LegMetrics baseline,
            LocalDateTime requestedAt
    ) {
        long durationMs = Math.round(durationSeconds * 1000);
        long baselineMs = baseline.durationSeconds * 1000;
        return RerouteOptionResponse.builder()
                .index(index)
                .route(route.name())
                .distanceKm(Math.round(distanceKm * 10.0) / 10.0)
                .durationMinutes((int) Math.max(1, Math.round(durationSeconds / 60.0)))
                .extraMs(Math.max(0, durationMs - baselineMs))
                .eta(MonitoringTime.toIso(requestedAt.plusSeconds(Math.round(durationSeconds))))
                .build();
    }

    private Map<String, Object> toProposalMap(RerouteProposalResponse proposal, List<ProposedRoute> proposed) {
        Map<String, Object> map = new HashMap<>();
        map.put("tripId", proposal.getTripId());
        map.put("requestedAt", proposal.getRequestedAt());
        map.put("stopId", proposal.getStopId());
        map.put("stopNumber", proposal.getStopNumber());
        map.put("isMockResult", proposal.getIsMockResult());
        List<Map<String, Object>> options = new ArrayList<>();
        for (ProposedRoute item : proposed) {
            RerouteOptionResponse option = item.option();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", option.getIndex());
            row.put("route", option.getRoute());
            row.put("distanceKm", option.getDistanceKm());
            row.put("durationMinutes", option.getDurationMinutes());
            row.put("extraMs", option.getExtraMs());
            row.put("eta", option.getEta());
            row.put("distanceMeters", item.distanceMeters());
            row.put("durationSeconds", item.durationSeconds());
            if (item.polyline() != null) {
                row.put("polyline", item.polyline());
            }
            if (item.steps() != null && !item.steps().isEmpty()) {
                row.put("steps", item.steps());
            }
            options.add(row);
        }
        map.put("options", options);
        return map;
    }

    private Map<String, Object> toConfirmedMap(TripRerouteResponse response) {
        Map<String, Object> map = new HashMap<>();
        map.put("index", response.getIndex());
        map.put("route", response.getRoute());
        map.put("distanceKm", response.getDistanceKm());
        map.put("durationMinutes", response.getDurationMinutes());
        map.put("extraMs", response.getExtraMs());
        map.put("eta", response.getEta());
        map.put("stopNumber", response.getStopNumber());
        map.put("confirmedAt", response.getConfirmedAt());
        map.put("confirmedBy", response.getConfirmedBy());
        return map;
    }

    private DirectionsResponse.Route refreshDirections(Trip trip, RouteLeg targetLeg) {
        DeliveryStop end = targetLeg.getEndStop();
        LatLng to = coords(end);
        if (to == null) {
            return null;
        }
        GpsTracking gps = gpsTrackingRepository.findFirstByTripIdOrderByRecordedAtDescIdDesc(trip.getId()).orElse(null);
        if (gps == null || gps.getLatitude() == null || gps.getLongitude() == null) {
            return null;
        }
        List<DirectionsResponse.Route> routes = directionsRoutes(
                new LatLng(gps.getLatitude().doubleValue(), gps.getLongitude().doubleValue()),
                to,
                false);
        return routes.isEmpty() ? null : routes.getFirst();
    }

    private LatLng coords(DeliveryStop stop) {
        if (stop == null || stop.getLatitude() == null || stop.getLongitude() == null) {
            return null;
        }
        return new LatLng(stop.getLatitude().doubleValue(), stop.getLongitude().doubleValue());
    }

    private double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double earthRadiusKm = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return earthRadiusKm * c;
    }

    private String stringVal(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private Double doubleVal(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return value != null ? Double.parseDouble(String.valueOf(value)) : null;
    }

    private Integer intVal(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value != null ? Integer.parseInt(String.valueOf(value)) : null;
    }

    private Long longVal(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return value != null ? Long.parseLong(String.valueOf(value)) : null;
    }

    private int metersOf(Map<String, Object> selected, Integer fallback) {
        Integer meters = intVal(selected.get("distanceMeters"));
        if (meters != null && meters > 0) {
            return meters;
        }
        Double km = doubleVal(selected.get("distanceKm"));
        if (km != null) {
            return (int) Math.round(km * 1000);
        }
        return zero(fallback);
    }

    private int secondsOf(Map<String, Object> selected, Integer fallback) {
        Integer seconds = intVal(selected.get("durationSeconds"));
        if (seconds != null && seconds > 0) {
            return seconds;
        }
        Integer minutes = intVal(selected.get("durationMinutes"));
        if (minutes != null) {
            return minutes * 60;
        }
        return zero(fallback);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> stepsVal(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() != null) {
                        copy.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
                steps.add(copy);
            }
        }
        return steps.isEmpty() ? null : steps;
    }

    private static int zero(Integer value) {
        return value == null ? 0 : value;
    }

    record LegMetrics(double distanceKm, long durationSeconds) {
    }

    record ProposedRoute(
            RerouteOptionResponse option,
            int distanceMeters,
            int durationSeconds,
            String polyline,
            List<Map<String, Object>> steps
    ) {
    }
}
