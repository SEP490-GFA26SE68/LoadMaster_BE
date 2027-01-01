package fu.se184491.loadmaster_be.controller.route;

import com.jayway.jsonpath.JsonPath;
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
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.order.TransportOrder;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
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
import org.springframework.mock.web.MockHttpServletResponse;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

    /** Lần chạy chưa xong ở hai giao thức: giao thức cũ không có số thế hệ, giao thức 2 có. */
    enum Unfinished {
        OLD_PENDING("PENDING", null),
        OLD_RUNNING("RUNNING", null),
        V2_PENDING("PENDING", 0L),
        V2_RUNNING("RUNNING", 1L);

        final String status;
        final Long generation;

        Unfinished(String status, Long generation) {
            this.status = status;
            this.generation = generation;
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
            return savePlan(fixture, job, approved);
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

    /** Một yêu cầu giao đang chờ có một kiện, đưa vào chuyến qua API: chuyến thêm một điểm giao và về Nháp. */
    void addRequirement(Fixture fixture) throws Exception {
        assignRequirement(fixture, pendingRequirement(fixture)).andExpect(status().is2xxSuccessful());
    }

    ResultActions assignRequirement(Fixture fixture, Long requirement) throws Exception {
        return mockMvc.perform(post("/api/trips/{trip}/delivery-requirements/{requirement}", fixture.tripId(), requirement)
                .with(as(fixture.dispatcher(), "DISPATCHER")));
    }

    /** Một yêu cầu giao đang chờ có một kiện 1 × 1 × 1 m; trả mã yêu cầu. */
    Long pendingRequirement(Fixture fixture) {
        return inTransaction(() -> {
            Company company = entityManager.find(Company.class, fixture.companyId());
            String code = "PKG-" + SEQUENCE.incrementAndGet();
            CargoPackage cargo = CargoPackage.builder().company(company).trackingBarcode(code)
                    .actualLength(new BigDecimal("1000")).actualWidth(new BigDecimal("1000"))
                    .actualHeight(new BigDecimal("1000")).actualWeightKg(new BigDecimal("100"))
                    .status(PackageStatus.PENDING).build();
            entityManager.persist(cargo);
            DeliveryRequirement added = DeliveryRequirement.builder().company(company).region(Region.I)
                    .destination("Điểm thêm").destinationLat(new BigDecimal("10.7900000"))
                    .destinationLng(new BigDecimal("106.6900000")).deadline(DEPARTURE.plusDays(1))
                    .expectedPackageCount(1).build();
            added.getPackages().add(cargo);
            entityManager.persist(added);
            entityManager.flush();
            return added.getId();
        });
    }

    /** Ba đề xuất tuyến A · B · C của tối ưu tuyến; chưa đề xuất nào được duyệt. */
    RouteOptimizationRunResponse optimizeRoute(Fixture fixture) {
        int points = savedOrder(fixture).size() + 1;
        long[][] durations = new long[points][points];
        for (int from = 0; from < points; from++) {
            for (int to = 0; to < points; to++) {
                durations[from][to] = from == to ? 0 : 60L * (1 + Math.abs(from - to));
            }
        }
        when(goongMapsClient.getDistanceMatrix(anyList(), anyList())).thenReturn(matrix(durations));
        return routeOptimizationService.optimizeRoute(fixture.companyId(), fixture.tripId(), fixture.dispatcherId());
    }

    // ---------- lần tối ưu xếp hàng ----------

    /** Duyệt phương án xếp hàng qua API; OptimizeService giả ghi dấu duyệt như thật. */
    ResultActions approveLoadPlan(Fixture fixture, Long planId) throws Exception {
        doAnswer(call -> jdbc.update("update load_plans set is_approved = true, approved_by = ? where id = ?",
                (Long) call.getArgument(1), (Long) call.getArgument(0)))
                .when(optimizationClient).approvePlan(anyLong(), anyLong());
        return mockMvc.perform(post("/api/load-plans/{plan}/approve", planId)
                .with(as(fixture.dispatcher(), "DISPATCHER")).contentType(MediaType.APPLICATION_JSON));
    }

    /** Chuyến ba điểm giao, mỗi điểm một kiện, công ty đủ credit để chạy. */
    Fixture tripWithCargo(TripStatus status) {
        Fixture fixture = trip(status, 3);
        addPackages(fixture);
        creditService.grantMonthlyCredits(fixture.companyId(), 100);
        return fixture;
    }

    /** Lần chạy đã trừ credit, bấm qua API như thật rồi đưa về dạng {@code kind}; trả mã lần chạy. */
    String unfinishedRun(Fixture fixture, Unfinished kind) throws Exception {
        String run = runId(optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isAccepted())
                .andReturn().getResponse());
        jdbc.update("update optimization_jobs set status = ?, execution_generation = ?, "
                + "execution_started_at = case when ? = 'RUNNING' then clock_timestamp() end where job_uuid = ?",
                kind.status, kind.generation, kind.status, run);
        return run;
    }

    static String runId(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.data.job_id");
    }

    void assertRunEnded(Fixture fixture, String run, Unfinished kind) throws Exception {
        assertRunEnded(fixture, run, kind, "STOP_ORDER_CHANGED");
    }

    /** Lần chạy đã dừng với mã lý do {@code code} và credit của nó được hoàn đúng một lần. */
    void assertRunEnded(Fixture fixture, String run, Unfinished kind, String code) throws Exception {
        mockMvc.perform(get("/api/trips/optimization-jobs/{run}", run).with(as(fixture.dispatcher(), "DISPATCHER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.failureCode").value(code))
                .andExpect(jsonPath("$.data.creditStatus").value("REFUNDED"));
        assertThat(refundedUsages(run)).isEqualTo(1);
        // Giao thức 2: tăng số thế hệ để tiến trình đang chạy không còn là chủ của lần chạy.
        assertThat(jdbc.queryForObject("select execution_generation from optimization_jobs where job_uuid = ?", Long.class,
                run)).isEqualTo(kind.generation == null ? null : kind.generation + 1);
    }

    String runStatus(String run) {
        return jdbc.queryForObject("select status from optimization_jobs where job_uuid = ?", String.class, run);
    }

    /** Câu kết thúc của OptimizeService: chỉ khớp khi lần chạy còn dở và (giao thức 2) đúng số thế hệ đang giữ. */
    int finishAsOptimizeService(String run, Unfinished kind) {
        return kind.generation == null
                ? jdbc.update("update optimization_jobs set status = 'COMPLETED' where job_uuid = ? "
                        + "and execution_generation is null and status in ('PENDING', 'RUNNING')", run)
                : jdbc.update("update optimization_jobs set status = 'COMPLETED' where job_uuid = ? "
                        + "and execution_generation = ? and status = 'RUNNING'", run, kind.generation);
    }

    /** Một phương án xếp mọi kiện của chuyến, mỗi chỗ xếp gắn với điểm giao như OptimizeService ghi. */
    Long savePlan(Fixture fixture, String run) {
        OptimizationJob job = entityManager.createQuery("select j from OptimizationJob j where j.jobUuid = :run",
                OptimizationJob.class).setParameter("run", run).getSingleResult();
        return savePlan(fixture, job, false);
    }

    private Long savePlan(Fixture fixture, OptimizationJob job, boolean approved) {
        LoadPlan plan = LoadPlan.builder().job(job).planName("Phương án A").approved(approved).version(1).build();
        entityManager.persist(plan);
        int step = 0;
        for (CargoPackage cargo : entityManager.createQuery("select p from CargoPackage p "
                + "where p.order.deliveryStop.trip.id = :trip order by p.id", CargoPackage.class)
                .setParameter("trip", fixture.tripId()).getResultList()) {
            entityManager.persist(PackagePlacement.builder().loadPlan(plan).cargoPackage(cargo)
                    .stopZone(cargo.getOrder().getDeliveryStop())
                    .posX(step * 1000).posY(0).posZ(0).packedLength(1000).packedWidth(1000).packedHeight(1000)
                    .rotationType(0).stepSequence(++step).pinned(false).build());
        }
        entityManager.flush();
        return plan.getId();
    }

    int balance(Fixture fixture) {
        return count("select balance from credit_accounts where company_id = ?", fixture.companyId());
    }

    int usages(Fixture fixture) {
        return count("select count(*) from credit_transactions t join credit_accounts a on a.id = t.credit_account_id "
                + "where a.company_id = ? and t.type = 'USAGE'", fixture.companyId());
    }

    int refundedUsages(String run) {
        return count("select count(*) from credit_transactions where reference = ? and type = 'USAGE' and refunded", run);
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

    /** Điểm giao nhận một yêu cầu giao có hạn của khách. */
    void customerDeadline(Fixture trip, Long stop, LocalDateTime deadline) {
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

    /** Xe của chuyến đang đứng ở kho {@code depot}, nhân viên nào cũng thuộc kho đó. */
    void vehicleStandsAt(Fixture trip, Long depot) {
        when(presenceStore.assigned(anyLong(), anyLong(), anyLong())).thenReturn(true);
        when(presenceStore.lockAssignment(anyLong(), anyLong(), anyLong())).thenReturn(true);
        when(presenceStore.presence(anyLong(), anyLong())).thenReturn(new VehiclePresenceStore.Presence(
                trip.vehicleId(), trip.companyId(), depot, "AT_WAREHOUSE", Instant.now(), 1L, "Kho", 1L));
        when(presenceStore.lockVehicle(anyLong(), anyLong())).thenReturn(Map.of("region", "I", "status", "AVAILABLE"));
        when(presenceStore.lockWarehouse(anyLong(), anyLong())).thenReturn(true);
        when(presenceStore.warehouseInRegion(anyLong(), anyLong(), any())).thenReturn(true);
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
