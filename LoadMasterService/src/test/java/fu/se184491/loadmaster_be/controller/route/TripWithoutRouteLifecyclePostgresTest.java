package fu.se184491.loadmaster_be.controller.route;

import com.jayway.jsonpath.JsonPath;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.monitoring.DeadlineStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.exception.ServiceUnavailableException;
import fu.se184491.loadmaster_be.repository.monitoring.EtaRiskAlertRepository;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Chuyến chốt thứ tự 3, 1, 2 lúc dịch vụ bản đồ hỏng: đi hết vòng đời mà không lúc nào có tuyến. */
class TripWithoutRouteLifecyclePostgresTest extends StopOrderPostgresTestBase {

    private static final double DEPOT_LAT = 10.85;
    private static final double DEPOT_LNG = 106.77;

    @Autowired private EtaRiskAlertRepository alerts;

    @Test
    void runsFromStopOrderToReport() throws Exception {
        Crew crew = crewWithATripReadyToLoad();
        Fixture trip = crew.trip();
        List<Long> order = trip.order(3, 1, 2);
        String id = trip.tripId().toString();

        String confirmed = text(confirm(trip, order).andReturn().getResponse());
        assertThat((Boolean) JsonPath.read(confirmed, "$.data.routeAvailable")).isFalse();
        assertThat(savedOrder(trip)).isEqualTo(order);

        Long plan = loadPlanFor(trip);
        dispatcher(trip, post("/api/load-plans/" + plan + "/approve"));
        load(crew, plan);
        assertThat(savedStatus(trip)).isEqualTo("LOADING");
        driver(crew, post("/api/driver/trips/" + id + "/start"));
        assertThat(savedStatus(trip)).isEqualTo("IN_TRANSIT");

        String stops = driver(crew, get("/api/driver/trips/" + id + "/stops"));
        assertThat(ids(stops, "$.data.stops[*].stopId")).isEqualTo(order);
        assertThat((List<Object>) JsonPath.read(stops, "$.data.stops[*].plannedArrival")).containsOnlyNulls();
        for (Long stop : order) {
            String current = driver(crew, get("/api/driver/trips/" + id + "/current-stop"));
            assertThat(ids(current, "$.data..stopId")).contains(stop);
            driver(crew, post("/api/driver/stops/" + stop + "/arrive"));
            Long cargo = jdbc.queryForObject("select p.id from packages p join orders o on o.id = p.order_id "
                    + "where o.delivery_stop_id = ?", Long.class, stop);
            driver(crew, post("/api/driver/packages/" + cargo + "/unload").content("{\"method\":\"QR\"}"));
            driver(crew, post("/api/driver/stops/" + stop + "/complete"));
        }
        assertThat(savedStatus(trip)).isEqualTo("DELIVERED");

        String report = dispatcher(trip, get("/api/trips/" + id + "/report"));
        assertThat(ids(report, "$.data.stops[*].stopId")).isEqualTo(order);
        assertThat((List<Object>) JsonPath.read(report, "$.data.stops[*].plannedArrival")).containsOnlyNulls();
        assertThat((List<Object>) JsonPath.read(report, "$.data.stops[*].completed")).containsOnly(true);
        assertThat((Integer) JsonPath.read(report, "$.data.packages.delivered")).isEqualTo(3);
        assertThat(activeRoutes(trip)).isZero();
    }

    @Test
    void everyScreenOfARunningTripAnswers() throws Exception {
        Crew crew = crewOfARunningTrip();
        Fixture trip = crew.trip();
        List<Long> order = trip.order(3, 1, 2);
        String id = trip.tripId().toString();

        String board = dispatcher(trip, get("/api/dispatcher/dashboard"));
        assertThat(ids(board, "$.data.trips[0].stops[*].id")).isEqualTo(order);
        assertThat((String) JsonPath.read(board, "$.data.trips[0].depot.name")).isEqualTo("Kho Linh Trung");
        assertThat((Double) JsonPath.read(board, "$.data.trips[0].depot.lat")).isEqualTo(DEPOT_LAT);
        assertThat((Double) JsonPath.read(board, "$.data.trips[0].depot.lng")).isEqualTo(DEPOT_LNG);

        String monitoring = dispatcher(trip, get("/api/trips/" + id + "/monitoring"));
        assertThat(ids(monitoring, "$.data.stops[*].stopId")).isEqualTo(order);
        assertThat((List<Object>) JsonPath.read(monitoring, "$.data.stops[*].eta")).hasSize(3).doesNotContainNull();
        assertThat((List<Object>) JsonPath.read(monitoring, "$.data.alerts")).isEmpty();

        dispatcher(trip, get("/api/trips/" + id + "/detail"));
        dispatcher(trip, get("/api/trips/monitoring"));
        dispatcher(trip, get("/api/notifications"));
        driver(crew, get("/api/driver/trips?driverId=" + userId(crew.driver())));
        driver(crew, get("/api/driver/trips/" + id + "/detail"));
        driver(crew, get("/api/driver/trips/" + id + "/load-plan"));
        driver(crew, get("/api/driver/payroll?period=2099-10"));
        driver(crew, get("/api/notifications"));
        send(crew.manager(), "MANAGER", get("/api/manager/dashboard?from=2099-10-01&to=2099-10-31"));
        send(crew.keeper(), "WAREHOUSE_WORKER", get("/api/warehouse/tasks"));
    }

    @Test
    void lateRiskFollowsTheCustomerDeadline() throws Exception {
        Crew crew = crewOfARunningTrip();
        Fixture trip = crew.trip();
        Long late = trip.order(1).getFirst();
        LocalDateTime passed = LocalDateTime.of(2020, 1, 1, 9, 0);
        customerDeadline(trip, late, passed);
        customerDeadline(trip, trip.order(2).getFirst(), LocalDateTime.of(2099, 1, 1, 9, 0));

        String monitoring = dispatcher(trip, get("/api/trips/" + trip.tripId() + "/monitoring"));

        assertThat(ids(monitoring, "$.data.stops[?(@.deadlineStatus == 'MISSED')].stopId")).containsExactly(late);
        assertThat(ids(monitoring, "$.data.stops[?(@.deadlineStatus == 'OK')].stopId"))
                .isEqualTo(trip.order(2));
        assertThat(jdbc.queryForList("select stop_id from eta_risk_alerts where trip_id = ?", Long.class, trip.tripId()))
                .containsExactly(late);
        var counted = alerts.countStopsAtRiskByTrip(trip.companyId(), TripStatus.IN_TRANSIT,
                EnumSet.of(DeadlineStatus.AT_RISK, DeadlineStatus.MISSED), DeliveryStopStatus.COMPLETED);
        assertThat(counted).singleElement().extracting(row -> row.getTotal()).isEqualTo(1L);
    }

    private record Crew(Fixture trip, String driver, String keeper, String manager) {
    }

    /** Chuyến nháp ba điểm, mỗi điểm một kiện, có tài xế, kho và xe đang ở kho; bản đồ hỏng suốt. */
    private Crew crewWithATripReadyToLoad() {
        Fixture trip = draftTrip(3);
        addPackages(trip);
        jdbc.update("update packages set package_code = tracking_barcode where company_id = ?", trip.companyId());
        creditService.grantMonthlyCredits(trip.companyId(), 100);
        Crew crew = new Crew(trip, addUser(trip, UserRole.DRIVER), addUser(trip, UserRole.WAREHOUSE_WORKER),
                addUser(trip, UserRole.MANAGER));
        Long depot = jdbc.queryForObject("insert into company_warehouses (company_id, region, warehouse_name, address, "
                        + "latitude, longitude, is_default, is_active, created_at) "
                        + "values (?, 'I', 'Kho Linh Trung', 'Thủ Đức', ?, ?, true, true, now()) returning id",
                Long.class, trip.companyId(), DEPOT_LAT, DEPOT_LNG);
        jdbc.update("update trips set driver_user_id = ?, origin_warehouse_id = ? where id = ?",
                userId(crew.driver()), depot, trip.tripId());
        when(goongMapsClient.getDirections(any(), any(), anyBoolean()))
                .thenThrow(new ServiceUnavailableException("Goong unavailable", new RuntimeException("timeout")));
        doAnswer(call -> jdbc.update("update load_plans set is_approved = true, approved_by = ? where id = ?",
                (Long) call.getArgument(1), (Long) call.getArgument(0)))
                .when(optimizationClient).approvePlan(anyLong(), anyLong());
        vehicleStandsAt(trip, depot);
        return crew;
    }

    private void vehicleStandsAt(Fixture trip, Long depot) {
        when(presenceStore.assigned(anyLong(), anyLong(), anyLong())).thenReturn(true);
        when(presenceStore.lockAssignment(anyLong(), anyLong(), anyLong())).thenReturn(true);
        when(presenceStore.presence(anyLong(), anyLong())).thenReturn(new VehiclePresenceStore.Presence(
                trip.vehicleId(), trip.companyId(), depot, "AT_WAREHOUSE", Instant.now(), 1L, "Kho", 1L));
        when(presenceStore.lockVehicle(anyLong(), anyLong())).thenReturn(Map.of("region", "I", "status", "AVAILABLE"));
        when(presenceStore.lockWarehouse(anyLong(), anyLong())).thenReturn(true);
        when(presenceStore.warehouseInRegion(anyLong(), anyLong(), any())).thenReturn(true);
    }

    /** Xe đã rời kho và gửi một điểm vị trí, chưa tới điểm giao nào. */
    private Crew crewOfARunningTrip() throws Exception {
        Crew crew = crewWithATripReadyToLoad();
        Fixture trip = crew.trip();
        confirm(trip, trip.order(3, 1, 2));
        Long plan = loadPlanFor(trip);
        dispatcher(trip, post("/api/load-plans/" + plan + "/approve"));
        load(crew, plan);
        driver(crew, post("/api/driver/trips/" + trip.tripId() + "/start"));
        driver(crew, post("/api/driver/location")
                .content("{\"tripId\":\"" + trip.tripId() + "\",\"lat\":10.80,\"lng\":106.70}"));
        return crew;
    }

    private void load(Crew crew, Long plan) throws Exception {
        String task = "/api/warehouse/tasks/" + crew.trip().tripId();
        keeper(crew, post(task + "/start").content("{\"staging\":true}"));
        List<Map<String, Object>> steps = jdbc.queryForList("select pl.id, pl.package_id, pk.tracking_barcode "
                + "from package_placements pl join packages pk on pk.id = pl.package_id "
                + "where pl.load_plan_id = ? order by pl.step_sequence", plan);
        assertThat(steps).hasSize(3);
        for (Map<String, Object> step : steps) {
            keeper(crew, post(task + "/staging/packages/" + step.get("package_id") + "/confirm")
                    .content("{\"method\":\"QR\",\"code\":\"" + step.get("tracking_barcode") + "\"}"));
        }
        for (Map<String, Object> step : steps) {
            keeper(crew, post("/api/warehouse/placements/" + step.get("id") + "/confirm")
                    .content("{\"tripId\":" + crew.trip().tripId() + ",\"method\":\"QR\",\"code\":\""
                            + step.get("tracking_barcode") + "\"}"));
        }
        keeper(crew, post(task + "/complete"));
    }

    /** Lần tối ưu xếp hàng được nhận rồi chạy xong: hàng của điểm giao sau nằm phía trong. */
    private Long loadPlanFor(Fixture trip) throws Exception {
        String accepted = text(optimizeLoading(trip, UUID.randomUUID().toString()).andReturn().getResponse());
        String run = JsonPath.read(accepted, "$.data.job_id");
        Long planId = inTransaction(() -> {
            OptimizationJob job = entityManager.createQuery("select j from OptimizationJob j where j.jobUuid = :run",
                    OptimizationJob.class).setParameter("run", run).getSingleResult();
            LoadPlan plan = LoadPlan.builder().job(job).planName("Phương án A").approved(false).version(1).build();
            entityManager.persist(plan);
            List<CargoPackage> cargo = entityManager.createQuery("select p from CargoPackage p "
                            + "where p.order.deliveryStop.trip.id = :trip "
                            + "order by p.order.deliveryStop.stopSequence desc", CargoPackage.class)
                    .setParameter("trip", trip.tripId()).getResultList();
            for (int step = 1; step <= cargo.size(); step++) {
                CargoPackage item = cargo.get(step - 1);
                entityManager.persist(PackagePlacement.builder().loadPlan(plan).cargoPackage(item)
                        .stopZone(entityManager.find(DeliveryStop.class, item.getOrder().getDeliveryStop().getId()))
                        .posX((step - 1) * 1000).posY(0).posZ(0)
                        .packedLength(1000).packedWidth(1000).packedHeight(1000)
                        .rotationType(0).stepSequence(step).pinned(false).build());
            }
            entityManager.flush();
            return plan.getId();
        });
        jdbc.update("update optimization_jobs set status = 'COMPLETED' where job_uuid = ?", run);
        return planId;
    }

    private void customerDeadline(Fixture trip, Long stop, LocalDateTime deadline) {
        Long requirement = inTransaction(() -> {
            DeliveryRequirement saved = DeliveryRequirement.builder()
                    .company(entityManager.getReference(Company.class, trip.companyId()))
                    .destination("Điểm giao " + stop).deadline(deadline).expectedPackageCount(1).build();
            entityManager.persist(saved);
            entityManager.flush();
            return saved.getId();
        });
        jdbc.update("update delivery_stops set delivery_requirement_id = ? where id = ?", requirement, stop);
    }

    private Long userId(String keycloakId) {
        return jdbc.queryForObject("select id from users where keycloak_id = ?", Long.class, keycloakId);
    }

    private String dispatcher(Fixture trip, MockHttpServletRequestBuilder request) throws Exception {
        return send(trip.dispatcher(), "DISPATCHER", request);
    }

    private String driver(Crew crew, MockHttpServletRequestBuilder request) throws Exception {
        return send(crew.driver(), "DRIVER", request);
    }

    private String keeper(Crew crew, MockHttpServletRequestBuilder request) throws Exception {
        return send(crew.keeper(), "WAREHOUSE_WORKER", request);
    }

    private String send(String who, String role, MockHttpServletRequestBuilder request) throws Exception {
        var result = mockMvc.perform(request.with(as(who, role)).contentType(MediaType.APPLICATION_JSON)).andReturn();
        String body = text(result.getResponse());
        assertThat(result.getResponse().getStatus())
                .as("%s %s: %s", result.getRequest().getMethod(), result.getRequest().getRequestURI(), body)
                .isBetween(200, 299);
        return body;
    }

    private static String text(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    /** Mã trong JSON có nơi là số, có nơi là chuỗi. */
    private static List<Long> ids(String json, String path) {
        List<Object> found = JsonPath.read(json, path);
        return found.stream().map(value -> Long.valueOf(value.toString())).toList();
    }
}
