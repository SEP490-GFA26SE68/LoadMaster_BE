package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.client.KeycloakAdminClient;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.constant.order.OrderStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.goong.DirectionsResponse;
import fu.se184491.loadmaster_be.dto.goong.DistanceMatrixResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationResult;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.order.TransportOrder;
import fu.se184491.loadmaster_be.entity.route.RouteLeg;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.MissingCoordinatesException;
import fu.se184491.loadmaster_be.exception.RouteOptimizationUnavailableException;
import fu.se184491.loadmaster_be.exception.ServiceUnavailableException;
import fu.se184491.loadmaster_be.service.security.ServiceTokenProvider;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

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
        "app.bootstrap.admin.email=admin@test.local",
        "app.bootstrap.admin.password=test-password",
        "app.bootstrap.admin.full-name=Test Admin",
        "DEV_ADMIN_EMAIL=admin@test.local",
        "DEV_ADMIN_PASSWORD=test-password",
        "DEV_ADMIN_FULL_NAME=Test Admin",
        "app.route-optimize.kafka.enabled=false",
        "spring.task.scheduling.enabled=false"
})
@Transactional
@Import(RouteOptimizationServiceIntegrationTest.DatabaseConfig.class)
class RouteOptimizationServiceIntegrationTest {

    /** Route approval executes the production PostgreSQL ordered stale query. */
    @TestConfiguration(proxyBeanMethods = false)
    static class DatabaseConfig {
        @Bean(destroyMethod = "stop")
        PostgreSQLContainer routeOptimizationPostgres() {
            var postgres = new PostgreSQLContainer("postgres:17-alpine")
                    .withDatabaseName("route_optimization_ci_test");
            postgres.start();
            return postgres;
        }

        @Bean
        DataSource dataSource(PostgreSQLContainer routeOptimizationPostgres) {
            var uri = java.net.URI.create(routeOptimizationPostgres.getJdbcUrl().substring("jdbc:".length()));
            if (!"/route_optimization_ci_test".equals(uri.getPath())
                    || !java.util.Set.of("localhost", "127.0.0.1").contains(uri.getHost())
                    || uri.getPort() != routeOptimizationPostgres.getMappedPort(5432) || uri.getPort() == 5432) {
                throw new IllegalStateException("Only the owned random-port test container is allowed");
            }
            return new DriverManagerDataSource(routeOptimizationPostgres.getJdbcUrl(),
                    routeOptimizationPostgres.getUsername(), routeOptimizationPostgres.getPassword());
        }
    }

    private static final LocalDateTime DEPARTURE = LocalDateTime.of(2026, 10, 3, 8, 0);

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private RouteOptimizationService routeOptimizationService;

    @Autowired
    private RouteOptimizationJobService routeOptimizationJobService;

    // Infrastructure outside this database scenario stays synthetic/offline.
    @MockitoBean
    private org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory redisConnectionFactory;

    @MockitoBean
    private GoongMapsClient goongMapsClient;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private KeycloakAdminClient keycloakAdminClient;

    @MockitoBean
    private ServiceTokenProvider serviceTokenProvider;

    private Company company;
    private Trip trip;
    private DeliveryStop firstStop;
    private DeliveryStop secondStop;

    @BeforeEach
    void setUpTrip() {
        // Chuyến cần công ty, xe và người lập (các cột NOT NULL của trips, vehicles, packages).
        company = Company.builder()
                .companyCode("ROUTE-OPT")
                .companyName("Route Optimization Logistics")
                .taxCode("ROUTE-OPT-TAX")
                .billingEmail("billing@route-opt.test")
                .status(CompanyStatus.ACTIVE)
                .createdAt(Instant.now())
                .build();
        entityManager.persist(company);
        User dispatcher = User.builder()
                .keycloakId("route-opt-dispatcher")
                .company(company)
                .email("dispatcher@route-opt.test")
                .fullName("Route Dispatcher")
                .userRoleType(UserRole.DISPATCHER)
                .status(UserStatus.ACTIVE)
                .build();
        entityManager.persist(dispatcher);
        VehicleType vehicleType = VehicleType.builder()
                .company(company)
                .name("Route Truck")
                .innerLength(6000)
                .innerWidth(2400)
                .innerHeight(2400)
                .maxPayloadKg(new BigDecimal("10000"))
                .build();
        entityManager.persist(vehicleType);
        Vehicle vehicle = Vehicle.builder()
                .company(company)
                .vehicleType(vehicleType)
                .name("Route Truck 01")
                .licensePlate("51C-ROUTE-01")
                .build();
        entityManager.persist(vehicle);

        trip = Trip.builder()
                .company(company)
                .vehicle(vehicle)
                .createdByDispatcher(dispatcher)
                .tripCode("ROUTE-OPT-01")
                .departureTime(DEPARTURE)
                .status(TripStatus.DRAFT)
                .routePlan(Map.of("originLat", 10.7000000, "originLng", 106.6000000))
                .build();
        entityManager.persist(trip);

        firstStop = persistStop(1, "First", "10.8000000", "106.7000000");
        secondStop = persistStop(2, "Second", "10.7500000", "106.6500000");
        persistPackage(firstStop, "PKG-FIRST", DEPARTURE.plusHours(3));
        persistPackage(secondStop, "PKG-SECOND", DEPARTURE.plusHours(2));
        entityManager.flush();
    }

    @Test
    void optimizesThreeCandidatesThenApproveAppliesStopOrder() {
        when(goongMapsClient.getDistanceMatrix(anyList(), anyList()))
                .thenReturn(matrix(new long[][]{
                        {0, 600, 300},
                        {600, 0, 240},
                        {300, 240, 0}
                }));
        when(goongMapsClient.getDirections(any(), any(), anyBoolean()))
                .thenReturn(directions(route(4000, 320, "slow"), route(3500, 280, "origin-second")))
                .thenReturn(directions(route(2800, 250, "slow"), route(2500, 200, "second-first")));

        RouteOptimizationRunResponse run = routeOptimizationService.optimizeRoute(company.getId(), trip.getId());

        assertEquals(3, run.getPlans().size());
        assertEquals("A", run.getPlans().get(0).getLabel());
        assertEquals("B", run.getPlans().get(1).getLabel());
        assertEquals("C", run.getPlans().get(2).getLabel());
        assertEquals(List.of(secondStop.getId(), firstStop.getId()), run.getPlans().get(0).getOrderedStops());
        assertEquals(run.getPlans().get(0).getOrderedStops(), run.getPlans().get(1).getOrderedStops());
        assertTrue(run.getPlans().get(1).isSameStopOrderAsA());
        assertEquals(480, run.getPlans().get(0).getTotalTravelDurationSeconds());
        assertEquals(6000, run.getPlans().get(0).getTotalDistanceMeters());

        entityManager.flush();
        entityManager.clear();

        DeliveryStop beforeApproveSecond = entityManager.find(DeliveryStop.class, secondStop.getId());
        DeliveryStop beforeApproveFirst = entityManager.find(DeliveryStop.class, firstStop.getId());
        assertEquals(2, beforeApproveSecond.getStopSequence());
        assertEquals(1, beforeApproveFirst.getStopSequence());

        long inactiveCount = entityManager.createQuery(
                        "select count(p) from RoutePlan p where p.trip.id = :tripId and p.isActive = false",
                        Long.class)
                .setParameter("tripId", trip.getId())
                .getSingleResult();
        assertEquals(3, inactiveCount);

        RouteOptimizationResult approved = routeOptimizationService.approveRoutePlan(
                company.getId(), run.getPlans().get(0).getId(), null);

        assertEquals(List.of(secondStop.getId(), firstStop.getId()), approved.getOrderedStops());
        assertEquals(List.of("origin-second", "second-first"),
                approved.getSegments().stream().map(RouteOptimizationResult.RouteSegment::polyline).toList());

        entityManager.flush();
        entityManager.clear();

        DeliveryStop reloadedSecond = entityManager.find(DeliveryStop.class, secondStop.getId());
        DeliveryStop reloadedFirst = entityManager.find(DeliveryStop.class, firstStop.getId());
        assertEquals(1, reloadedSecond.getStopSequence());
        assertEquals(DEPARTURE.plusSeconds(280), reloadedSecond.getPlannedArrival());
        assertEquals(2, reloadedFirst.getStopSequence());
        assertEquals(DEPARTURE.plusSeconds(280 + 900 + 200), reloadedFirst.getPlannedArrival());

        Trip reloadedTrip = entityManager.find(Trip.class, trip.getId());
        assertEquals(TripStatus.PLANNED, reloadedTrip.getStatus());
        assertEquals(List.of(secondStop.getId().intValue(), firstStop.getId().intValue()),
                reloadedTrip.getRoutePlan().get("orderedStops"));
        assertNotNull(reloadedTrip.getRoutePlan().get("activeRoutePlanId"));

        RoutePlan activePlan = entityManager.createQuery(
                        "select p from RoutePlan p where p.trip.id = :tripId and p.isActive = true",
                        RoutePlan.class)
                .setParameter("tripId", trip.getId())
                .getSingleResult();
        assertEquals("A", activePlan.getCandidateLabel());
        assertTrue(activePlan.getApproved());
        assertEquals(6000, activePlan.getTotalDistanceMeters());
        assertEquals(480, activePlan.getTotalDurationSeconds());

        List<RouteLeg> legs = entityManager.createQuery(
                        "select l from RouteLeg l where l.routePlan.id = :planId order by l.legSequence",
                        RouteLeg.class)
                .setParameter("planId", activePlan.getId())
                .getResultList();
        assertEquals(2, legs.size());
        assertEquals("origin-second", legs.get(0).getPolyline());
        assertEquals("second-first", legs.get(1).getPolyline());
        assertEquals(secondStop.getId(), legs.get(0).getEndStop().getId());
        assertEquals(firstStop.getId(), legs.get(1).getEndStop().getId());

        AuditLog audit = entityManager.createQuery(
                        "select a from AuditLog a where a.entityName = 'Trip' and a.entityId = :tripId"
                                + " and a.actionType = 'ROUTE_OPTIMIZED'",
                        AuditLog.class)
                .setParameter("tripId", trip.getId().toString())
                .getSingleResult();
        assertEquals("ROUTE_OPTIMIZED", audit.getActionType());
        assertFalse(entityManager.createQuery(
                        "select a from AuditLog a where a.actionType = 'ROUTE_PLAN_APPROVED'",
                        AuditLog.class)
                .getResultList()
                .isEmpty());
    }

    @Test
    void rejectsAStopWithoutCoordinates() {
        firstStop.setLatitude(null);
        entityManager.flush();

        assertThrows(
                MissingCoordinatesException.class,
                () -> routeOptimizationService.optimizeRoute(company.getId(), trip.getId()));
    }

    @Test
    void reportsRouteOptimizationUnavailableWhenGoongIsUnavailable() {
        when(goongMapsClient.getDistanceMatrix(anyList(), anyList()))
                .thenThrow(new ServiceUnavailableException("Goong unavailable", new RuntimeException()));

        assertThrows(
                RouteOptimizationUnavailableException.class,
                () -> routeOptimizationService.optimizeRoute(company.getId(), trip.getId()));
    }

    @Test
    void submitIsIdempotentForTheSameStopSet() {
        var first = routeOptimizationJobService.submit(company.getId(), trip.getId(), null);
        var second = routeOptimizationJobService.submit(company.getId(), trip.getId(), null);
        assertEquals(first.getJobUuid(), second.getJobUuid());
        assertEquals("ALREADY_ACCEPTED", second.getMessageCode());
    }

    private DeliveryStop persistStop(int sequence, String name, String latitude, String longitude) {
        DeliveryStop stop = DeliveryStop.builder()
                .trip(trip)
                .stopSequence(sequence)
                .stopName(name)
                .latitude(new BigDecimal(latitude))
                .longitude(new BigDecimal(longitude))
                .status(DeliveryStopStatus.PENDING)
                .build();
        entityManager.persist(stop);
        return stop;
    }

    private void persistPackage(DeliveryStop stop, String barcode, LocalDateTime deadline) {
        TransportOrder order = TransportOrder.builder()
                .company(company)
                .deliveryStop(stop)
                .orderCode("ORDER-" + barcode)
                .timeWindowEnd(deadline)
                .status(OrderStatus.ASSIGNED)
                .build();
        entityManager.persist(order);
        entityManager.persist(CargoPackage.builder()
                .company(company)
                .order(order)
                .trackingBarcode(barcode)
                .actualWeightKg(BigDecimal.ONE)
                .status(PackageStatus.PLANNED)
                .build());
    }

    private static DistanceMatrixResponse matrix(long[][] durations) {
        return new DistanceMatrixResponse(java.util.Arrays.stream(durations)
                .map(row -> new DistanceMatrixResponse.Row(java.util.Arrays.stream(row)
                        .mapToObj(value -> new DistanceMatrixResponse.Element(
                                "OK", new DistanceMatrixResponse.Measure("", value),
                                new DistanceMatrixResponse.Measure("", value * 10)))
                        .toList()))
                .toList());
    }

    private static DirectionsResponse directions(DirectionsResponse.Route... routes) {
        return new DirectionsResponse(List.of(routes));
    }

    private static DirectionsResponse.Route route(long distance, long duration, String polyline) {
        return new DirectionsResponse.Route(
                List.of(new DirectionsResponse.Leg(
                        new DistanceMatrixResponse.Measure("", distance),
                        new DistanceMatrixResponse.Measure("", duration))),
                new DirectionsResponse.OverviewPolyline(polyline));
    }
}
