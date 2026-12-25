package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.goong.LatLng;
import fu.se184491.loadmaster_be.dto.response.trip.ConfirmStopOrderResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationResult;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.route.RouteLegRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.audit.AuditCompany;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.engine.spi.SessionImplementor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Điều phối viên chốt thứ tự điểm giao đã nhập hoặc đã tự sắp lại; tối ưu tuyến là tuỳ chọn, không bắt buộc.
 *
 * <p>Ba bước: lưu thứ tự và đưa chuyến sang Đã lập kế hoạch (transaction ngắn, giữ khoá chuyến) → hỏi bản đồ quãng đường và giờ
 * đến cho <b>đúng thứ tự đó</b>, ngoài mọi transaction và có giới hạn thời gian → gắn tuyến vào chuyến (transaction ngắn, chỉ khi
 * chuyến vẫn đúng như lúc hỏi). Thiếu toạ độ hay bản đồ lỗi thì thứ tự đã lưu vẫn giữ, chuyến chỉ không có tuyến.
 */
@Slf4j
@Service
public class StopOrderConfirmationService {

    static final String MISSING_STOP_COORDINATES = ErrorCode.MISSING_STOP_COORDINATES.name();
    static final String ROUTE_SERVICE_UNAVAILABLE = "ROUTE_SERVICE_UNAVAILABLE";

    private static final int COORDINATE_SCALE = 7;

    private final TripRepository tripRepository;
    private final DeliveryStopRepository deliveryStopRepository;
    private final RoutePlanRepository routePlanRepository;
    private final RouteLegRepository routeLegRepository;
    private final RoutePlanWriter routePlanWriter;
    private final StopOrderWriter stopOrderWriter;
    private final TripStatusService tripStatusService;
    private final AuditLogRepository auditLogRepository;
    private final RouteBuilder routeBuilder;
    private final TransactionTemplate transaction;
    private final long mapBudgetMs;

    @PersistenceContext
    private EntityManager entityManager;

    public StopOrderConfirmationService(
            TripRepository tripRepository,
            DeliveryStopRepository deliveryStopRepository,
            RoutePlanRepository routePlanRepository,
            RouteLegRepository routeLegRepository,
            RoutePlanWriter routePlanWriter,
            StopOrderWriter stopOrderWriter,
            TripStatusService tripStatusService,
            AuditLogRepository auditLogRepository,
            GoongMapsClient goongMapsClient,
            PlatformTransactionManager transactionManager,
            @Value("${app.route-optimize.confirm-budget-ms:10000}") long mapBudgetMs
    ) {
        this.tripRepository = tripRepository;
        this.deliveryStopRepository = deliveryStopRepository;
        this.routePlanRepository = routePlanRepository;
        this.routeLegRepository = routeLegRepository;
        this.routePlanWriter = routePlanWriter;
        this.stopOrderWriter = stopOrderWriter;
        this.tripStatusService = tripStatusService;
        this.auditLogRepository = auditLogRepository;
        this.routeBuilder = new RouteBuilder(goongMapsClient);
        this.transaction = new TransactionTemplate(transactionManager);
        this.mapBudgetMs = mapBudgetMs;
    }

    public ConfirmStopOrderResponse confirm(User dispatcher, Long tripId, List<Long> stopIds) {
        Settled settled = transaction.execute(status -> save(dispatcher, tripId, stopIds));
        if (settled.arrivals() != null) {
            return response(settled, settled.arrivals(), List.of());
        }
        if (!settled.input().hasCoordinates()) {
            return response(settled, null, List.of(MISSING_STOP_COORDINATES));
        }
        releaseConnection();
        RouteOptimizationResult route = askMap(settled);
        Map<Long, LocalDateTime> arrivals = route == null ? null : saveRoute(settled, route);
        return response(settled, arrivals, arrivals == null ? List.of(ROUTE_SERVICE_UNAVAILABLE) : List.of());
    }

    private Settled save(User dispatcher, Long tripId, List<Long> stopIds) {
        tripRepository.findByIdAndCompanyIdForUpdate(tripId, dispatcher.getCompany().getId())
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
        Trip trip = tripStatusService.lockForTransition(tripId);
        if (trip.getRegion() != null) {
            Region.requireSame(trip.getRegion(), dispatcher.getRegion());
        }
        if (!inPlanning(trip)) {
            throw new AppException(ErrorCode.TRIP_NOT_EDITABLE);
        }

        List<DeliveryStop> stops = stopsOf(tripId);
        List<Long> previousOrder = stops.stream().map(DeliveryStop::getId).toList();
        boolean wasDraft = trip.getStatus() == TripStatus.DRAFT;
        boolean orderChanged = stopOrderWriter.reorder(trip, stops, stopIds);
        List<DeliveryStop> ordered = stops.stream().sorted(Comparator.comparing(DeliveryStop::getStopSequence)).toList();
        boolean loadPlansMarkedStale = orderChanged
                ? stopOrderWriter.markLoadPlansStale(tripId)
                : stopOrderWriter.markMismatchedLoadPlansStale(tripId);

        Map<Long, LocalDateTime> arrivals = orderChanged ? null : arrivalsOfActiveRoute(tripId, ordered);
        if (arrivals == null) {
            dropRoute(trip);
        }
        if (orderChanged || wasDraft) {
            auditLogRepository.save(AuditLog.builder()
                    .companyId(AuditCompany.ofTrip(trip))
                    .actionType("TRIP_STOP_ORDER_CONFIRMED")
                    .entityName("Trip")
                    .entityId(tripId.toString())
                    .user(dispatcher)
                    .oldValues(Map.of("stopIds", previousOrder))
                    .newValues(Map.of("stopIds", List.copyOf(stopIds)))
                    .createdAt(Instant.now())
                    .build());
            stopOrderWriter.settle(trip, ordered, dispatcher.getId());
        }
        return new Settled(tripId, orderChanged, loadPlansMarkedStale, RouteInput.of(trip, ordered), arrivals);
    }

    /** Không tuyến cũ nào còn hiệu lực hay còn mang dấu đã duyệt; nơi xuất phát của chuyến vẫn giữ. */
    private void dropRoute(Trip trip) {
        for (RoutePlan plan : routePlanRepository.findByTripId(trip.getId())) {
            plan.setIsActive(false);
            plan.setApproved(false);
        }
        if (trip.getOriginLatitude() == null || trip.getOriginLongitude() == null) {
            RouteBuilder.originOf(trip).ifPresent(origin -> {
                trip.setOriginLatitude(coordinate(origin.latitude()));
                trip.setOriginLongitude(coordinate(origin.longitude()));
            });
        }
        tripStatusService.clearRoute(trip);
    }

    /**
     * Trả kết nối cơ sở dữ liệu trước khi chờ mạng: với open-in-view, phiên Hibernate của yêu cầu HTTP giữ kết nối tới hết yêu cầu,
     * nên vài lệnh chốt gặp lúc bản đồ chậm là hết kết nối cho mọi người khác. Lượt đọc ghi sau tự lấy kết nối mới.
     */
    private void releaseConnection() {
        EntityManager session = EntityManagerFactoryUtils.getTransactionalEntityManager(entityManager.getEntityManagerFactory());
        if (session != null) {
            session.unwrap(SessionImplementor.class).getJdbcCoordinator().getLogicalConnection().manualDisconnect();
        }
    }

    /** Hỏi bản đồ khi không giữ transaction nào; không trả lời kịp hay trả lời hỏng thì {@code null}. */
    private RouteOptimizationResult askMap(Settled settled) {
        RouteInput input = settled.input();
        if (input.departure() == null) {
            return null;
        }
        FutureTask<RouteOptimizationResult> task = new FutureTask<>(() -> routeBuilder.build(
                input.origin(), input.departure(), input.points(), false, new HashMap<>(), input::missedDeadlines));
        Thread.startVirtualThread(task);
        try {
            return task.get(mapBudgetMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            task.cancel(true);
            log.warn("Chốt thứ tự chuyến {}: bản đồ chưa trả lời sau {} ms", settled.tripId(), mapBudgetMs);
        } catch (ExecutionException exception) {
            // Chỉ ghi loại lỗi: thông điệp của lỗi mạng có thể chứa địa chỉ kèm khoá bản đồ
            log.warn("Chốt thứ tự chuyến {}: không tính được tuyến ({})",
                    settled.tripId(), exception.getCause().getClass().getSimpleName());
        } catch (InterruptedException exception) {
            task.cancel(true);
            Thread.currentThread().interrupt();
        }
        return null;
    }

    /** Ghi tuyến là bước phụ: thứ tự đã lưu xong từ trước, nên ghi hỏng thì chuyến chỉ chưa có tuyến. */
    private Map<Long, LocalDateTime> saveRoute(Settled settled, RouteOptimizationResult route) {
        try {
            return transaction.execute(status -> attach(settled, route));
        } catch (RuntimeException exception) {
            log.warn("Chốt thứ tự chuyến {}: không ghi được tuyến ({})",
                    settled.tripId(), exception.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * Gắn tuyến vừa tính vào chuyến, chỉ khi thứ tự, toạ độ, giờ và nơi xuất phát vẫn đúng như lúc hỏi bản đồ.
     *
     * @return giờ đến của từng điểm; {@code null} khi chuyến đã đổi trong lúc hỏi nên tuyến không còn dùng được
     */
    private Map<Long, LocalDateTime> attach(Settled settled, RouteOptimizationResult route) {
        // Một yêu cầu HTTP dùng chung một phiên Hibernate (open-in-view): bỏ bản ghi của lượt lưu để đọc lại sau khi có khoá
        entityManager.clear();
        Trip trip = tripStatusService.lockForTransition(settled.tripId());
        List<DeliveryStop> stops = stopsOf(settled.tripId());
        if (!inPlanning(trip) || !RouteInput.of(trip, stops).equals(settled.input())) {
            return null;
        }
        Map<Long, LocalDateTime> arrivals = arrivalsOfActiveRoute(settled.tripId(), stops);
        if (arrivals != null) {
            return arrivals;
        }

        Map<Long, DeliveryStop> stopsById = stops.stream()
                .collect(Collectors.toMap(DeliveryStop::getId, Function.identity()));
        RoutePlan plan = routePlanWriter.persistNewActivePlan(
                trip,
                Math.toIntExact(route.getTotalDistanceMeters()),
                route.getTotalTravelDurationSeconds(),
                RouteOptimizationService.legDrafts(route, stopsById),
                RouteOptimizationService.routePlan(route));
        Map<String, Object> routePlanCache = RouteOptimizationService.routePlan(route);
        routePlanCache.put("activeRoutePlanId", plan.getId());
        routePlanCache.put("planVersion", plan.getPlanVersion());
        trip.setRoutePlan(routePlanCache);

        arrivals = new HashMap<>();
        for (RouteOptimizationResult.StopSchedule schedule : route.getStopSchedules()) {
            stopsById.get(schedule.stopId()).setPlannedArrival(schedule.plannedArrival());
            arrivals.put(schedule.stopId(), schedule.plannedArrival());
        }
        return arrivals;
    }

    /** Giờ đến theo tuyến đang hiệu lực, khi tuyến đó đi đúng thứ tự {@code ordered}; không có tuyến như vậy thì {@code null}. */
    private Map<Long, LocalDateTime> arrivalsOfActiveRoute(Long tripId, List<DeliveryStop> ordered) {
        List<RoutePlan> active = routePlanRepository.findByTripId(tripId).stream()
                .filter(plan -> Boolean.TRUE.equals(plan.getIsActive()))
                .toList();
        if (active.size() != 1) {
            return null;
        }
        List<Long> routed = routeLegRepository.findByRoutePlanIdOrderByLegSequenceAsc(active.getFirst().getId()).stream()
                .map(leg -> leg.getEndStop().getId())
                .toList();
        Map<Long, LocalDateTime> arrivals = new HashMap<>();
        for (DeliveryStop stop : ordered) {
            if (stop.getPlannedArrival() != null) {
                arrivals.put(stop.getId(), stop.getPlannedArrival());
            }
        }
        boolean sameOrder = routed.equals(ordered.stream().map(DeliveryStop::getId).toList());
        return sameOrder && arrivals.size() == ordered.size() ? arrivals : null;
    }

    private List<DeliveryStop> stopsOf(Long tripId) {
        return deliveryStopRepository.findByTripIdWithRequirementOrderByStopSequenceAsc(tripId);
    }

    private static boolean inPlanning(Trip trip) {
        return trip.getStatus() == TripStatus.DRAFT || trip.getStatus() == TripStatus.PLANNED;
    }

    private static BigDecimal coordinate(double value) {
        return BigDecimal.valueOf(value).setScale(COORDINATE_SCALE, RoundingMode.HALF_UP);
    }

    private static ConfirmStopOrderResponse response(
            Settled settled, Map<Long, LocalDateTime> arrivals, List<String> warnings) {
        List<ConfirmStopOrderResponse.Stop> stops = new ArrayList<>();
        for (StopInput stop : settled.input().stops()) {
            stops.add(new ConfirmStopOrderResponse.Stop(
                    stop.stopId(), stops.size() + 1, arrivals == null ? null : arrivals.get(stop.stopId())));
        }
        return new ConfirmStopOrderResponse(settled.tripId(), TripStatus.PLANNED, settled.orderChanged(),
                settled.loadPlansMarkedStale(), arrivals != null, stops, warnings);
    }

    /** Kết quả của lượt lưu, chỉ gồm giá trị thường. {@code arrivals} khác {@code null} khi tuyến đang có vẫn dùng được. */
    private record Settled(Long tripId, boolean orderChanged, boolean loadPlansMarkedStale, RouteInput input,
                           Map<Long, LocalDateTime> arrivals) {
    }

    private record StopInput(Long stopId, LatLng position, LocalDateTime deadline) {
    }

    /** Mọi thứ quyết định một tuyến: hai lần đọc bằng nhau thì tuyến tính ở lần trước vẫn đúng. */
    private record RouteInput(LatLng origin, LocalDateTime departure, List<StopInput> stops) {

        static RouteInput of(Trip trip, List<DeliveryStop> ordered) {
            return new RouteInput(
                    RouteBuilder.originOf(trip).orElse(null),
                    trip.getDepartureTime(),
                    ordered.stream()
                            .map(stop -> new StopInput(stop.getId(), RouteBuilder.positionOf(stop), stop.customerDeadline()))
                            .toList());
        }

        boolean hasCoordinates() {
            return origin != null && stops.stream().allMatch(stop -> stop.position() != null);
        }

        List<RouteBuilder.Point> points() {
            return stops.stream().map(stop -> new RouteBuilder.Point(stop.stopId(), stop.position())).toList();
        }

        List<Long> missedDeadlines(List<RouteOptimizationResult.StopSchedule> schedules) {
            List<Long> missed = new ArrayList<>();
            for (int index = 0; index < stops.size(); index++) {
                LocalDateTime deadline = stops.get(index).deadline();
                if (deadline != null && schedules.get(index).plannedArrival().isAfter(deadline)) {
                    missed.add(stops.get(index).stopId());
                }
            }
            return missed;
        }
    }
}
