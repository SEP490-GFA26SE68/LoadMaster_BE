package fu.se184491.loadmaster_be.controller.route;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.client.OptimizationClient;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.order.OrderStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.goong.DirectionsResponse;
import fu.se184491.loadmaster_be.dto.goong.DistanceMatrixResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.order.TransportOrder;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.helpers.TestSubscriptions;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import fu.se184491.loadmaster_be.service.route.RouteOptimizationService;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.net.URI;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Nền chung cho test chốt thứ tự điểm giao: gọi qua HTTP, PostgreSQL thật trong Testcontainers, bản đồ Goong và
 * OptimizeService giả.
 *
 * <p>Test <b>không</b> chạy trong một giao dịch bao ngoài: lệnh chốt tự mở và đóng giao dịch của nó, còn hai người bấm cùng
 * lúc thì cần hai giao dịch thật. Mỗi test tự dựng chuyến riêng (mã sinh theo bộ đếm) nên không dọn bảng giữa các test. Mọi
 * lớp con dùng chung một ngữ cảnh Spring và một container.
 */
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.show-sql=false",
        "spring.flyway.enabled=false",
        "spring.security.oauth2.client.registration.optimization-client.client-secret=test",
        "spring.security.oauth2.client.registration.keycloak-admin-client.client-secret=test",
        "app.brevo.api-key=test",
        "app.brevo.sender-email=test@example.com",
        "app.brevo.sender-name=Test",
        "app.brevo.security.otp-hmac-secret=test-secret",
        "app.route-optimize.confirm-budget-ms=3000"
})
@AutoConfigureMockMvc
@Import(StopOrderPostgresTestBase.DatabaseConfig.class)
abstract class StopOrderPostgresTestBase {

    /** Mỗi chặng giả dài 4,2 km và đi mất 10 phút. */
    static final int LEG_METERS = 4200;
    static final int LEG_SECONDS = 600;
    /** Giờ xuất phát của mọi chuyến trong test: 08:00 (giờ Việt Nam, không múi giờ). */
    static final LocalDateTime DEPARTURE = LocalDateTime.of(2099, 10, 3, 8, 0);

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final ExecutorService OTHER_PEOPLE = Executors.newVirtualThreadPerTaskExecutor();

    @TestConfiguration(proxyBeanMethods = false)
    static class DatabaseConfig {
        @Bean(destroyMethod = "stop")
        PostgreSQLContainer stopOrderPostgres() {
            PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")
                    .withDatabaseName("confirm_stop_order_ci_test");
            postgres.start();
            return postgres;
        }

        @Bean
        DataSource dataSource(PostgreSQLContainer stopOrderPostgres) {
            URI uri = URI.create(stopOrderPostgres.getJdbcUrl().substring("jdbc:".length()));
            if (!"/confirm_stop_order_ci_test".equals(uri.getPath())
                    || uri.getPort() != stopOrderPostgres.getMappedPort(5432) || uri.getPort() == 5432) {
                throw new IllegalStateException("Chỉ được dùng container PostgreSQL do chính test này dựng");
            }
            return new DriverManagerDataSource(stopOrderPostgres.getJdbcUrl(),
                    stopOrderPostgres.getUsername(), stopOrderPostgres.getPassword());
        }
    }

    /** Chuyến mẫu của một công ty riêng; {@code stops} theo thứ tự đã nhập. */
    record Fixture(Long companyId, Long dispatcherId, String dispatcher, Long vehicleId, Long tripId, List<Long> stops) {
        /** Mã điểm giao theo số thứ tự đã nhập, ví dụ {@code order(3, 1, 2)}. */
        List<Long> order(int... numbers) {
            return Arrays.stream(numbers).mapToObj(number -> stops.get(number - 1)).toList();
        }
    }

    @Autowired
    MockMvc mockMvc;
    @Autowired
    EntityManager entityManager;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    DataSource dataSource;
    @Autowired
    RouteOptimizationService routeOptimizationService;
    @Autowired
    CreditService creditService;
    @MockitoBean
    LettuceConnectionFactory redisConnectionFactory;
    @MockitoBean
    JwtDecoder jwtDecoder;
    @MockitoBean
    GoongMapsClient goongMapsClient;
    @MockitoBean
    OptimizationClient optimizationClient;
    @MockitoBean
    VehiclePresenceStore presenceStore;

    @BeforeEach
    void outsideServicesAnswer() {
        when(goongMapsClient.getDirections(any(), any(), anyBoolean()))
                .thenReturn(directions(route(LEG_METERS, LEG_SECONDS, "polyline")));
        // OptimizeService nhận việc và trả lại đúng mã lần chạy.
        when(optimizationClient.createJob(any())).thenAnswer(call -> "{\"success\":true,\"data\":{\"job_id\":\""
                + ((Map<?, ?>) call.getArgument(0)).get("job_uuid") + "\"}}");
    }

    // ---------- dữ liệu ----------

    /** Chuyến {@code DRAFT} có đủ toạ độ, {@code stopCount} điểm giao đã nhập theo thứ tự 1, 2, 3… */
    Fixture draftTrip(int stopCount) {
        return trip(TripStatus.DRAFT, stopCount);
    }

    Fixture trip(TripStatus status, int stopCount) {
        return inTransaction(() -> {
            String code = "CSO-" + SEQUENCE.incrementAndGet();
            Company company = Company.builder().companyCode(code).companyName("Vận tải " + code)
                    .taxCode("TAX-" + code).billingEmail(code.toLowerCase() + "@example.com")
                    .status(CompanyStatus.ACTIVE).createdAt(Instant.now()).build();
            entityManager.persist(company);
            TestSubscriptions.activate(entityManager, company);
            User dispatcher = user(company, code, UserRole.DISPATCHER);
            VehicleType type = VehicleType.builder().company(company).name("Xe " + code)
                    .innerLength(6000).innerWidth(2400).innerHeight(2400)
                    .maxPayloadKg(new BigDecimal("10000")).build();
            entityManager.persist(type);
            Vehicle vehicle = Vehicle.builder().company(company).vehicleType(type).name("Xe " + code)
                    .licensePlate("51C-" + code).region(Region.I).build();
            entityManager.persist(vehicle);
            Trip trip = Trip.builder().company(company).vehicle(vehicle).createdByDispatcher(dispatcher)
                    .tripCode("TRIP-" + code).region(Region.I).departureTime(DEPARTURE)
                    .originLatitude(new BigDecimal("10.8500000")).originLongitude(new BigDecimal("106.7700000"))
                    .status(status).build();
            entityManager.persist(trip);
            List<Long> stops = new ArrayList<>();
            for (int number = 1; number <= stopCount; number++) {
                DeliveryStop stop = DeliveryStop.builder().trip(trip).stopSequence(number)
                        .stopName("Điểm " + number).address("Địa chỉ " + number)
                        .latitude(new BigDecimal("10.7" + number + "00000"))
                        .longitude(new BigDecimal("106.6" + number + "00000"))
                        .status(DeliveryStopStatus.PENDING).build();
                entityManager.persist(stop);
                stops.add(stop.getId());
            }
            return new Fixture(company.getId(), dispatcher.getId(), dispatcher.getKeycloakId(), vehicle.getId(),
                    trip.getId(), List.copyOf(stops));
        });
    }

    /** Thêm một người của công ty với vai trò khác; trả mã đăng nhập. */
    String addUser(Fixture fixture, UserRole role) {
        return inTransaction(() -> user(entityManager.find(Company.class, fixture.companyId()),
                "U" + SEQUENCE.incrementAndGet(), role).getKeycloakId());
    }

    private User user(Company company, String code, UserRole role) {
        User user = User.builder().keycloakId("kc-" + role.name().toLowerCase() + "-" + code).company(company)
                .email(role.name().toLowerCase() + "-" + code.toLowerCase() + "@example.com")
                .fullName("Người dùng " + code).userRoleType(role).status(UserStatus.ACTIVE).region(Region.I).build();
        entityManager.persist(user);
        return user;
    }

    /** Một phương án xếp hàng đã duyệt, còn hiệu lực, thuộc lần chạy đã xong. */
    Long freshApprovedLoadPlan(Fixture fixture) {
        return freshLoadPlan(fixture, true);
    }

    /** Một phương án xếp hàng còn hiệu lực của một lần chạy đã xong riêng. */
    Long freshLoadPlan(Fixture fixture, boolean approved) {
        return inTransaction(() -> {
            OptimizationJob job = OptimizationJob.builder().trip(entityManager.find(Trip.class, fixture.tripId()))
                    .jobUuid(UUID.randomUUID().toString()).status(OptimizationJobStatus.COMPLETED).build();
            entityManager.persist(job);
            LoadPlan plan = LoadPlan.builder().job(job).planName("Phương án A").approved(approved).version(1).build();
            entityManager.persist(plan);
            return plan.getId();
        });
    }

    /** Mỗi điểm giao một kiện 1 × 1 × 1 m nặng 100 kg; trả mã kiện theo thứ tự điểm đã nhập. */
    List<Long> addPackages(Fixture fixture) {
        return inTransaction(() -> {
            Company company = entityManager.find(Company.class, fixture.companyId());
            List<Long> packages = new ArrayList<>();
            for (Long stopId : fixture.stops()) {
                String code = "PKG-" + SEQUENCE.incrementAndGet();
                TransportOrder order = TransportOrder.builder().company(company)
                        .deliveryStop(entityManager.find(DeliveryStop.class, stopId)).orderCode("ORDER-" + code)
                        .status(OrderStatus.ASSIGNED).build();
                entityManager.persist(order);
                CargoPackage cargo = CargoPackage.builder().company(company).order(order).trackingBarcode(code)
                        .actualLength(new BigDecimal("1000")).actualWidth(new BigDecimal("1000"))
                        .actualHeight(new BigDecimal("1000")).actualWeightKg(new BigDecimal("100"))
                        .status(PackageStatus.PLANNED).build();
                entityManager.persist(cargo);
                packages.add(cargo.getId());
            }
            return packages;
        });
    }

    /** Ba đề xuất tuyến A · B · C của tối ưu tuyến; chưa đề xuất nào được duyệt. */
    RouteOptimizationRunResponse optimizeRoute(Fixture fixture) {
        int points = fixture.stops().size() + 1;
        long[][] durations = new long[points][points];
        for (int from = 0; from < points; from++) {
            for (int to = 0; to < points; to++) {
                durations[from][to] = from == to ? 0 : 60L * (1 + Math.abs(from - to));
            }
        }
        when(goongMapsClient.getDistanceMatrix(anyList(), anyList())).thenReturn(matrix(durations));
        return routeOptimizationService.optimizeRoute(fixture.companyId(), fixture.tripId(), fixture.dispatcherId());
    }

    // ---------- gọi API ----------

    static JwtRequestPostProcessor as(String keycloakId, String role) {
        return jwt().jwt(token -> token.subject(keycloakId)).authorities(() -> "ROLE_" + role);
    }

    /** Điều phối viên của chuyến chốt thứ tự. */
    ResultActions confirm(Fixture fixture, List<Long> stopIds) throws Exception {
        return confirm(fixture.dispatcher(), "DISPATCHER", fixture.tripId(), body(stopIds));
    }

    ResultActions confirm(String keycloakId, String role, Long tripId, String body) throws Exception {
        return mockMvc.perform(post("/api/trips/{id}/confirm-stop-order", tripId)
                .with(as(keycloakId, role)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(List<Long> stopIds) {
        return "{\"stopIds\":" + stopIds.stream().map(String::valueOf).collect(Collectors.joining(",", "[", "]")) + "}";
    }

    ResultActions detail(Fixture fixture) throws Exception {
        return mockMvc.perform(get("/api/trips/{id}/detail", fixture.tripId())
                .with(as(fixture.dispatcher(), "DISPATCHER")));
    }

    ResultActions activeRoute(Fixture fixture) throws Exception {
        return mockMvc.perform(get("/api/trips/{id}/route-plans/active", fixture.tripId())
                .with(as(fixture.dispatcher(), "DISPATCHER")));
    }

    ResultActions approveRoute(Fixture fixture, Long planId) throws Exception {
        return mockMvc.perform(post("/api/route-plans/{id}/approve", planId)
                .with(as(fixture.dispatcher(), "DISPATCHER")));
    }

    /** Chạy tối ưu xếp hàng; {@code key} là mã chống gửi trùng của lần bấm. */
    ResultActions optimizeLoading(Fixture fixture, String key) throws Exception {
        return mockMvc.perform(post("/api/trips/{id}/optimize-loading", fixture.tripId())
                .with(as(fixture.dispatcher(), "DISPATCHER")).header("Idempotency-Key", key));
    }

    // ---------- nhiều người cùng lúc ----------

    /** Chạy ở một luồng khác, như một người khác đang bấm cùng lúc. */
    static <T> CompletableFuture<T> elsewhere(Callable<T> call) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return call.call();
            } catch (Exception ex) {
                throw new CompletionException(ex);
            }
        }, OTHER_PEOPLE);
    }

    /**
     * Chờ tới khi đúng {@code sessions} phiên của cơ sở dữ liệu đang đợi khoá. Đọc bằng kết nối riêng: trong một giao dịch
     * PostgreSQL chỉ chụp số liệu này một lần.
     */
    void waitUntilBlocked(int sessions) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        int blocked = -1;
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            while (System.nanoTime() < deadline) {
                try (ResultSet rows = statement.executeQuery("select count(*) from pg_stat_activity "
                        + "where datname = current_database() and wait_event_type = 'Lock'")) {
                    rows.next();
                    blocked = rows.getInt(1);
                }
                if (blocked == sessions) {
                    return;
                }
                Thread.sleep(50);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
        throw new AssertionError("Chờ " + sessions + " phiên đợi khoá nhưng đang có " + blocked);
    }

    // ---------- đọc thẳng cơ sở dữ liệu ----------

    /** Mã điểm giao theo thứ tự đang lưu; đồng thời kiểm số thứ tự là 1..n liền nhau. */
    List<Long> savedOrder(Fixture fixture) {
        List<Integer> sequences = jdbc.queryForList(
                "select stop_sequence from delivery_stops where trip_id = ? order by stop_sequence", Integer.class,
                fixture.tripId());
        for (int index = 0; index < sequences.size(); index++) {
            if (sequences.get(index) != index + 1) {
                throw new AssertionError("Số thứ tự điểm giao không liền nhau: " + sequences);
            }
        }
        return jdbc.queryForList("select id from delivery_stops where trip_id = ? order by stop_sequence", Long.class,
                fixture.tripId());
    }

    String savedStatus(Fixture fixture) {
        return jdbc.queryForObject("select status from trips where id = ?", String.class, fixture.tripId());
    }

    /** Điểm đến của từng chặng của tuyến đang dùng, theo thứ tự chặng; rỗng khi không có tuyến đang dùng. */
    List<Long> activeRouteStops(Fixture fixture) {
        return jdbc.queryForList("select l.end_stop_id from route_legs l join route_plans p on p.id = l.route_plan_id "
                + "where p.trip_id = ? and p.is_active order by p.id, l.leg_sequence", Long.class, fixture.tripId());
    }

    int count(String sql, Object... arguments) {
        Integer count = jdbc.queryForObject(sql, Integer.class, arguments);
        return count == null ? 0 : count;
    }

    int activeRoutes(Fixture fixture) {
        return count("select count(*) from route_plans where trip_id = ? and is_active", fixture.tripId());
    }

    boolean loadPlanStale(Long planId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select coalesce(is_stale, false) from load_plans where id = ?",
                Boolean.class, planId));
    }

    <T> T inTransaction(java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    // ---------- câu trả lời giả của bản đồ ----------

    static DirectionsResponse directions(DirectionsResponse.Route... routes) {
        return new DirectionsResponse(List.of(routes));
    }

    static DirectionsResponse.Route route(long meters, long seconds, String polyline) {
        return new DirectionsResponse.Route(List.of(new DirectionsResponse.Leg(
                new DistanceMatrixResponse.Measure("", meters), new DistanceMatrixResponse.Measure("", seconds))),
                new DirectionsResponse.OverviewPolyline(polyline));
    }

    static DistanceMatrixResponse matrix(long[][] durations) {
        return new DistanceMatrixResponse(Arrays.stream(durations)
                .map(row -> new DistanceMatrixResponse.Row(Arrays.stream(row)
                        .mapToObj(value -> new DistanceMatrixResponse.Element("OK",
                                new DistanceMatrixResponse.Measure("", value),
                                new DistanceMatrixResponse.Measure("", value * 10)))
                        .toList()))
                .toList());
    }
}
