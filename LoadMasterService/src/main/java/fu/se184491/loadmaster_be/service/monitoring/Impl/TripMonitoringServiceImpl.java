package fu.se184491.loadmaster_be.service.monitoring.Impl;

import fu.se184491.loadmaster_be.constant.monitoring.DeadlineStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.monitoring.EtaRiskAlertResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.LocationPointResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.MonitoringBoardResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.RouteLegGeometryResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.TripExceptionResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.TripLiveStopResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.TripMonitoringResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.TripRerouteResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.monitoring.EtaRiskAlert;
import fu.se184491.loadmaster_be.entity.monitoring.GpsTracking;
import fu.se184491.loadmaster_be.entity.monitoring.TripException;
import fu.se184491.loadmaster_be.entity.route.RouteLeg;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.monitoring.EtaRiskAlertRepository;
import fu.se184491.loadmaster_be.repository.monitoring.GpsTrackingRepository;
import fu.se184491.loadmaster_be.repository.monitoring.TripExceptionRepository;
import fu.se184491.loadmaster_be.repository.route.RouteLegRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.monitoring.EtaCalculationService;
import fu.se184491.loadmaster_be.service.monitoring.MonitoringTime;
import fu.se184491.loadmaster_be.service.monitoring.RerouteService;
import fu.se184491.loadmaster_be.service.monitoring.TripExceptionService;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.monitoring.TripMonitoringService;
import fu.se184491.loadmaster_be.service.route.RouteGuidanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TripMonitoringServiceImpl implements TripMonitoringService {

    private static final int IN_TRANSIT_REFRESH_MS = 30_000;

    private final TripLookupHelper tripLookupHelper;
    private final TripRepository tripRepository;
    private final DeliveryStopRepository deliveryStopRepository;
    private final GpsTrackingRepository gpsTrackingRepository;
    private final EtaRiskAlertRepository etaRiskAlertRepository;
    private final TripExceptionRepository tripExceptionRepository;
    private final EtaCalculationService etaCalculationService;
    private final TripExceptionService tripExceptionService;
    private final RerouteService rerouteService;
    private final UserRepository userRepository;
    private final RoutePlanRepository routePlanRepository;
    private final RouteLegRepository routeLegRepository;

    @Override
    @Transactional
    public TripMonitoringResponse getMonitoring(String tripIdOrCode, Long companyId) {
        Trip trip = tripLookupHelper.requireTrip(tripIdOrCode, companyId);
        return assemble(trip);
    }

    @Override
    @Transactional
    public List<TripMonitoringResponse> listFleetMonitoring(Long companyId) {

        List<Trip> trips = tripRepository
                .findByCompanyIdAndStatus(companyId, TripStatus.IN_TRANSIT);

        List<Long> tripIds = trips.stream()
                .map(Trip::getId)
                .toList();

        Map<Long, GpsTracking> latestGpsByTrip = new HashMap<>();

        Set<EtaCalculationService.AlertKey> existingAlertKeys =
                new HashSet<>();

        if (!tripIds.isEmpty()) {
            for (Object[] row : etaRiskAlertRepository
                    .findExistingAlertKeysByTripIds(tripIds)) {

                existingAlertKeys.add(
                        new EtaCalculationService.AlertKey(
                                (Long) row[0],
                                (Long) row[1],
                                (DeadlineStatus) row[2]
                        )
                );
            }
        }
        if (!tripIds.isEmpty()) {
            for (GpsTracking gps :
                    gpsTrackingRepository.findLatestByTripIds(tripIds)) {

                latestGpsByTrip.put(
                        gps.getTrip().getId(),
                        gps
                );
            }
        }

        Map<Long, List<DeliveryStop>> deliveryStopsByTrip =
                new HashMap<>();

        if (!tripIds.isEmpty()) {
            for (DeliveryStop stop :
                    deliveryStopRepository.findDispatcherStopsByTripIds(
                            tripIds
                    )) {

                deliveryStopsByTrip
                        .computeIfAbsent(
                                stop.getTrip().getId(),
                                ignored -> new ArrayList<>()
                        )
                        .add(stop);
            }
        }

        // 1. Tính ETA cho tất cả Trip trước.
// Giữ nguyên việc tạo/cập nhật cảnh báo.
        Map<Long, List<TripLiveStopResponse>> stopsByTrip =
                new HashMap<>();

        for (Trip trip : trips) {
            GpsTracking gps = latestGpsByTrip.get(trip.getId());

            stopsByTrip.put(
                    trip.getId(),
                    calculateStops(
                            trip,
                            gps,
                            existingAlertKeys,
                            deliveryStopsByTrip.getOrDefault(
                                    trip.getId(),
                                    List.of()
                            )
                    )
            );
        }

// 2. Đọc toàn bộ Alerts sau khi đã tính ETA.
        Map<Long, List<EtaRiskAlert>> alertsByTrip =
                new HashMap<>();

        if (!tripIds.isEmpty()) {
            for (EtaRiskAlert alert :
                    etaRiskAlertRepository.findAllByTripIds(tripIds)) {

                alertsByTrip
                        .computeIfAbsent(
                                alert.getTrip().getId(),
                                ignored -> new ArrayList<>()
                        )
                        .add(alert);
            }
        }

        Map<Long, List<TripExceptionResponse>> exceptionsByTrip =
                tripExceptionService.listByTripIds(
                        tripIds,
                        companyId
                );

        Map<Long, TripRerouteResponse> reroutesByTrip =
                rerouteService.latestConfirmedByTripIds(tripIds);

        Map<Long, OptionalActiveRoute> activeRoutesByTrip =
                loadActiveRoutes(tripIds);



// 3. Tạo response, không tính lại ETA.
        return trips.stream()
                .map(trip -> assemble(
                        trip,
                        latestGpsByTrip.get(trip.getId()),
                        stopsByTrip.getOrDefault(
                                trip.getId(), List.of()
                        ),
                        alertsByTrip.getOrDefault(
                                trip.getId(), List.of()
                        ),
                        exceptionsByTrip.getOrDefault(
                                trip.getId(), List.of()
                        ),
                        reroutesByTrip.get(trip.getId()),
                        activeRoutesByTrip.get(trip.getId())
                ))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public MonitoringBoardResponse getDashboard(Long companyId) {

        // 1. Lấy Trip + Vehicle + VehicleType + Driver
        List<Trip> trips = tripRepository.findDispatcherBoardTrips(
                companyId,
                TripStatus.IN_TRANSIT
        );

        if (trips.isEmpty()) {
            return MonitoringBoardResponse.builder()
                    .trips(List.of())
                    .userNames(Map.of())
                    .build();
        }

        List<Long> tripIds = trips.stream()
                .map(Trip::getId)
                .toList();

        // 2. Batch Delivery Stops
        Map<Long, List<DeliveryStop>> stopsByTrip = new HashMap<>();

        for (DeliveryStop stop :
                deliveryStopRepository.findDispatcherStopsByTripIds(tripIds)) {

            stopsByTrip
                    .computeIfAbsent(
                            stop.getTrip().getId(),
                            ignored -> new ArrayList<>()
                    )
                    .add(stop);
        }

        // 3. Batch Trip Exceptions
        List<TripException> allExceptions =
                tripExceptionRepository.findMonitoringExceptions(
                        companyId,
                        tripIds
                );

        Map<Long, List<TripException>> exceptionsByTrip =
                new HashMap<>();

        for (TripException exception : allExceptions) {
            exceptionsByTrip
                    .computeIfAbsent(
                            exception.getTrip().getId(),
                            ignored -> new ArrayList<>()
                    )
                    .add(exception);
        }

        // 4. Dựng Dashboard, không query Stops/Exceptions
        //    riêng từng Trip nữa
        Set<Long> userIds = new HashSet<>();

        List<MonitoringBoardResponse.MonitoringTripResponse> boardTrips =
                new ArrayList<>();

        for (Trip trip : trips) {

            List<DeliveryStop> stops =
                    stopsByTrip.getOrDefault(
                            trip.getId(),
                            List.of()
                    );

            Vehicle vehicle = trip.getVehicle();
            User driver = trip.getDriver();

            if (driver != null) {
                userIds.add(driver.getId());
            }

            List<TripException> exceptions =
                    exceptionsByTrip.getOrDefault(
                            trip.getId(),
                            List.of()
                    );

            for (TripException exception : exceptions) {
                if (exception.getReportedBy() != null) {
                    userIds.add(exception.getReportedBy().getId());
                }

                if (exception.getResolvedBy() != null) {
                    userIds.add(exception.getResolvedBy().getId());
                }

                if (exception.getEscalatedBy() != null) {
                    userIds.add(exception.getEscalatedBy().getId());
                }
            }

            boardTrips.add(
                    MonitoringBoardResponse.MonitoringTripResponse.builder()
                            .tripId(trip.getTripCode())
                            .name(trip.getTripCode())
                            .vehicleName(resolveVehicleName(vehicle))
                            .driverName(
                                    driver != null
                                            ? driver.getFullName()
                                            : null
                            )
                            .depot(resolveDepot(trip, stops))
                            .stops(
                                    stops.stream()
                                            .map(this::toBoardStop)
                                            .toList()
                            )
                            .build()
            );
        }

        // 5. Batch User Names như code cũ
        Map<String, String> userNames = new HashMap<>();

        if (!userIds.isEmpty()) {
            userRepository.findAllById(userIds).forEach(user ->
                    userNames.put(
                            String.valueOf(user.getId()),
                            user.getFullName()
                    )
            );
        }

        return MonitoringBoardResponse.builder()
                .trips(boardTrips)
                .userNames(userNames)
                .build();
    }

    private TripMonitoringResponse assemble(Trip trip) {

        GpsTracking latestGps = gpsTrackingRepository
                .findFirstByTripIdOrderByRecordedAtDescIdDesc(trip.getId())
                .orElse(null);

        return assemble(trip, latestGps);
    }

    private TripMonitoringResponse assemble(
            Trip trip,
            GpsTracking latestGps
    ) {
        List<TripLiveStopResponse> stops =
                calculateStops(trip, latestGps);

        List<EtaRiskAlert> alerts =
                etaRiskAlertRepository
                        .findByTripIdOrderByCreatedAtAsc(trip.getId());

        return assemble(trip, latestGps, stops, alerts);
    }

    private TripMonitoringResponse assemble(
            Trip trip,
            GpsTracking latestGps,
            List<TripLiveStopResponse> stops,
            List<EtaRiskAlert> etaAlerts
    ) {
        Long companyId = trip.getCompany() != null
                ? trip.getCompany().getId()
                : null;

        List<TripExceptionResponse> exceptions = companyId != null
                ? tripExceptionService.list(
                trip.getTripCode(), companyId
        )
                : List.of();

        return assemble(
                trip,
                latestGps,
                stops,
                etaAlerts,
                exceptions
        );
    }
    private TripMonitoringResponse assemble(
            Trip trip,
            GpsTracking latestGps,
            List<TripLiveStopResponse> stops,
            List<EtaRiskAlert> etaAlerts,
            List<TripExceptionResponse> exceptions
    ) {
        TripRerouteResponse reroute =
                rerouteService.latestConfirmed(trip.getId())
                        .orElse(null);

        OptionalActiveRoute activeRoute =
                loadActiveRoute(trip.getId());

        return assemble(
                trip,
                latestGps,
                stops,
                etaAlerts,
                exceptions,
                reroute,
                activeRoute
        );
    }

    private TripMonitoringResponse assemble(
            Trip trip,
            GpsTracking latestGps,
            List<TripLiveStopResponse> stops,
            List<EtaRiskAlert> etaAlerts,
            List<TripExceptionResponse> exceptions,
            TripRerouteResponse reroute,
            OptionalActiveRoute activeRoute
    ) {
        LocationPointResponse location =
                latestGps != null ? toLocation(latestGps) : null;

        List<EtaRiskAlertResponse> alerts = etaAlerts.stream()
                .map(alert -> toAlert(alert, trip.getTripCode()))
                .toList();

        Integer refreshMs =
                trip.getStatus() == TripStatus.IN_TRANSIT
                        ? IN_TRANSIT_REFRESH_MS
                        : null;

        Long activeRoutePlanId = null;
        List<RouteLegGeometryResponse> routeLegs = null;

        if (activeRoute != null) {
            activeRoutePlanId = activeRoute.plan().getId();

            routeLegs = activeRoute.legs().stream()
                    .map(this::toRouteLegGeometry)
                    .toList();
        }

        return TripMonitoringResponse.builder()
                .tripId(trip.getTripCode())
                .location(location)
                .stops(stops)
                .alerts(alerts)
                .exceptions(exceptions)
                .reroute(reroute)
                .activeRoutePlanId(activeRoutePlanId)
                .routeLegs(routeLegs)
                .refreshMs(refreshMs)
                .isMockResult(false)
                .build();
    }

    private List<TripLiveStopResponse> calculateStops(
            Trip trip,
            GpsTracking latestGps
    ) {
        if (latestGps != null
                && trip.getStatus() == TripStatus.IN_TRANSIT) {
            return etaCalculationService.recalculateAndAlert(
                    trip, latestGps
            );
        }

        return List.of();
    }

    private List<TripLiveStopResponse> calculateStops(
            Trip trip,
            GpsTracking latestGps,
            Set<EtaCalculationService.AlertKey> existingAlertKeys
    ) {
        if (latestGps != null
                && trip.getStatus() == TripStatus.IN_TRANSIT) {

            return etaCalculationService.recalculateAndAlert(
                    trip,
                    latestGps,
                    existingAlertKeys
            );
        }

        return List.of();
    }

    private OptionalActiveRoute loadActiveRoute(Long tripId) {
        return routePlanRepository.findByTripIdAndIsActiveTrue(tripId)
                .map(plan -> new OptionalActiveRoute(
                        plan,
                        routeLegRepository.findByRoutePlanIdOrderByLegSequenceAsc(plan.getId())))
                .orElse(null);
    }

    private Map<Long, OptionalActiveRoute> loadActiveRoutes(
            List<Long> tripIds
    ) {
        Map<Long, OptionalActiveRoute> result = new HashMap<>();

        if (tripIds.isEmpty()) {
            return result;
        }

        List<RoutePlan> activePlans =
                routePlanRepository.findActiveByTripIds(tripIds);

        if (activePlans.isEmpty()) {
            return result;
        }

        Map<Long, RoutePlan> planByTrip = new HashMap<>();

        for (RoutePlan plan : activePlans) {
            Long tripId = plan.getTrip().getId();

            if (planByTrip.putIfAbsent(tripId, plan) != null) {
                throw new IllegalStateException(
                        "Multiple active RoutePlans for trip " + tripId
                );
            }
        }

        List<Long> routePlanIds = activePlans.stream()
                .map(RoutePlan::getId)
                .toList();

        Map<Long, List<RouteLeg>> legsByPlan = new HashMap<>();

        for (RouteLeg leg :
                routeLegRepository.findByRoutePlanIds(routePlanIds)) {

            legsByPlan
                    .computeIfAbsent(
                            leg.getRoutePlan().getId(),
                            ignored -> new ArrayList<>()
                    )
                    .add(leg);
        }

        for (Map.Entry<Long, RoutePlan> entry :
                planByTrip.entrySet()) {

            RoutePlan plan = entry.getValue();

            result.put(
                    entry.getKey(),
                    new OptionalActiveRoute(
                            plan,
                            legsByPlan.getOrDefault(
                                    plan.getId(),
                                    List.of()
                            )
                    )
            );
        }

        return result;
    }

    private RouteLegGeometryResponse toRouteLegGeometry(RouteLeg leg) {
        return RouteLegGeometryResponse.builder()
                .legId(leg.getId())
                .legSequence(leg.getLegSequence())
                .startStopId(leg.getStartStop() != null ? leg.getStartStop().getId() : null)
                .endStopId(leg.getEndStop() != null ? leg.getEndStop().getId() : null)
                .distanceMeters(leg.getDistanceMeters())
                .durationSeconds(leg.getDurationSeconds())
                .polyline(leg.getPolyline())
                .steps(RouteGuidanceMapper.toResponses(leg.getSteps()))
                .build();
    }

    private record OptionalActiveRoute(RoutePlan plan, List<RouteLeg> legs) {
    }

    private LocationPointResponse toLocation(GpsTracking tracking) {
        return LocationPointResponse.builder()
                .lat(tracking.getLatitude().doubleValue())
                .lng(tracking.getLongitude().doubleValue())
                .speedKmh(tracking.getSpeedKmh() != null ? tracking.getSpeedKmh() : 0.0)
                .heading(tracking.getHeading() != null ? tracking.getHeading() : 0.0)
                .recordedAt(MonitoringTime.toIso(tracking.getRecordedAt()))
                .source(tracking.getSource() != null ? tracking.getSource().name() : "GPS")
                .build();
    }

    private EtaRiskAlertResponse toAlert(EtaRiskAlert alert, String tripCode) {
        return EtaRiskAlertResponse.builder()
                .eventId("ETA-" + alert.getId())
                .at(MonitoringTime.toIso(alert.getCreatedAt()))
                .tripId(tripCode)
                .stopId(alert.getStopId() != null ? String.valueOf(alert.getStopId()) : null)
                .stopNumber(alert.getStopNumber())
                .status(alert.getStatus() != null ? alert.getStatus().name() : null)
                .eta(MonitoringTime.toIso(alert.getEta()))
                .deadline(MonitoringTime.toIso(alert.getDeadline()))
                .build();
    }

    private MonitoringBoardResponse.MonitoringStopResponse toBoardStop(DeliveryStop stop) {
        MonitoringBoardResponse.MonitoringStopResponse.MonitoringStopResponseBuilder builder =
                MonitoringBoardResponse.MonitoringStopResponse.builder()
                        .id(String.valueOf(stop.getId()))
                        .number(stop.getStopSequence())
                        .name(stop.getStopName() != null ? stop.getStopName() : stop.getAddress());

        if (stop.getLatitude() != null && stop.getLongitude() != null) {
            builder.lat(stop.getLatitude().doubleValue()).lng(stop.getLongitude().doubleValue());
        }
        if (stop.getActualArrival() != null) {
            builder.arrivedAt(MonitoringTime.toIso(stop.getActualArrival()));
        }
        if (stop.getStatus() == DeliveryStopStatus.COMPLETED && stop.getActualArrival() != null) {
            builder.completedAt(MonitoringTime.toIso(stop.getActualArrival()));
        }
        return builder.build();
    }

    private String resolveVehicleName(Vehicle vehicle) {
        if (vehicle == null) {
            return "Unknown";
        }
        String plate = vehicle.getLicensePlate();
        String typeName = vehicle.getVehicleType() != null ? vehicle.getVehicleType().getName() : null;
        if (typeName != null && plate != null) {
            return typeName + " " + plate;
        }
        return plate != null ? plate : (typeName != null ? typeName : "Unknown");
    }

    private MonitoringBoardResponse.DepotResponse resolveDepot(Trip trip, List<DeliveryStop> stops) {
        // Prefer origin from Trip.routePlan cache (synced when RoutePlan is persisted).
        Map<String, Object> routePlan = trip.getRoutePlan();
        if (routePlan != null) {
            Double lat = number(routePlan.get("originLat"));
            Double lng = number(routePlan.get("originLng"));
            String name = string(routePlan.get("originName"));
            if (lat != null && lng != null) {
                return MonitoringBoardResponse.DepotResponse.builder()
                        .name(name != null ? name : "Kho")
                        .lat(lat)
                        .lng(lng)
                        .build();
            }
            Object origin = routePlan.get("origin");
            if (origin instanceof Map<?, ?> originMap) {
                lat = number(originMap.get("latitude"));
                if (lat == null) {
                    lat = number(originMap.get("lat"));
                }
                lng = number(originMap.get("longitude"));
                if (lng == null) {
                    lng = number(originMap.get("lng"));
                }
                String originName = string(originMap.get("name"));
                if (lat != null && lng != null) {
                    return MonitoringBoardResponse.DepotResponse.builder()
                            .name(originName != null ? originName : "Kho")
                            .lat(lat)
                            .lng(lng)
                            .build();
                }
            }
        }

        // Chuyến không có tuyến: kho xuất phát của chính chuyến.
        if (trip.getOriginLatitude() != null && trip.getOriginLongitude() != null) {
            String originName = trip.getOriginName();
            if (originName == null && trip.getOriginWarehouse() != null) {
                originName = trip.getOriginWarehouse().getWarehouseName();
            }
            return MonitoringBoardResponse.DepotResponse.builder()
                    .name(originName != null ? originName : "Kho")
                    .lat(trip.getOriginLatitude().doubleValue())
                    .lng(trip.getOriginLongitude().doubleValue())
                    .build();
        }

        // Fallback: start stop of first active RoutePlan leg (when JSON cache missing).
        OptionalActiveRoute activeRoute = loadActiveRoute(trip.getId());
        if (activeRoute != null && !activeRoute.legs().isEmpty()) {
            RouteLeg first = activeRoute.legs().getFirst();
            if (first.getStartStop() != null
                    && first.getStartStop().getLatitude() != null
                    && first.getStartStop().getLongitude() != null) {
                DeliveryStop start = first.getStartStop();
                return MonitoringBoardResponse.DepotResponse.builder()
                        .name(start.getStopName() != null ? start.getStopName() : "Kho")
                        .lat(start.getLatitude().doubleValue())
                        .lng(start.getLongitude().doubleValue())
                        .build();
            }
        }

        if (!stops.isEmpty()) {
            DeliveryStop first = stops.getFirst();
            if (first.getLatitude() != null && first.getLongitude() != null) {
                return MonitoringBoardResponse.DepotResponse.builder()
                        .name(first.getStopName() != null ? first.getStopName() : "Kho")
                        .lat(first.getLatitude().doubleValue())
                        .lng(first.getLongitude().doubleValue())
                        .build();
            }
        }

        return MonitoringBoardResponse.DepotResponse.builder()
                .name("Kho")
                .lat(0.0)
                .lng(0.0)
                .build();
    }

    private List<TripLiveStopResponse> calculateStops(
            Trip trip,
            GpsTracking latestGps,
            Set<EtaCalculationService.AlertKey> existingAlertKeys,
            List<DeliveryStop> allStops
    ) {
        if (latestGps != null
                && trip.getStatus() == TripStatus.IN_TRANSIT) {

            return etaCalculationService.recalculateAndAlert(
                    trip,
                    latestGps,
                    existingAlertKeys,
                    allStops
            );
        }

        return List.of();
    }

    private Double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Double.parseDouble(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
