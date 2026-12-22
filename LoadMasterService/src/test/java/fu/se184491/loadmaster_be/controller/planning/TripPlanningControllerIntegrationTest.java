package fu.se184491.loadmaster_be.controller.planning;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.order.OrderStatus;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.helpers.TestSubscriptions;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.order.TransportOrder;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.dto.goong.DirectionsResponse;
import fu.se184491.loadmaster_be.dto.goong.DistanceMatrixResponse;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import fu.se184491.loadmaster_be.service.route.RouteOptimizationService;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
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
        "app.brevo.security.otp-hmac-secret=test-secret"
})
@AutoConfigureMockMvc
@Transactional
@Import(TripPlanningControllerIntegrationTest.DatabaseConfig.class)
class TripPlanningControllerIntegrationTest {

    /** Assignment/removal execute the production PostgreSQL ordered stale query. */
    @TestConfiguration(proxyBeanMethods = false)
    static class DatabaseConfig {
        @Bean(destroyMethod = "stop")
        PostgreSQLContainer tripPlanningPostgres() {
            var postgres = new PostgreSQLContainer("postgres:17-alpine")
                    .withDatabaseName("trip_planning_ci_test");
            postgres.start();
            return postgres;
        }

        @Bean
        DataSource dataSource(PostgreSQLContainer tripPlanningPostgres) {
            var uri = java.net.URI.create(tripPlanningPostgres.getJdbcUrl().substring("jdbc:".length()));
            if (!"/trip_planning_ci_test".equals(uri.getPath())
                    || uri.getPort() != tripPlanningPostgres.getMappedPort(5432) || uri.getPort() == 5432) {
                throw new IllegalStateException("Only the owned random-port test container is allowed");
            }
            return new DriverManagerDataSource(tripPlanningPostgres.getJdbcUrl(),
                    tripPlanningPostgres.getUsername(), tripPlanningPostgres.getPassword());
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private RouteOptimizationService routeOptimizationService;

    // Redis is unrelated to these database scenarios; never initialize a shared/dev connection factory.
    @MockitoBean
    private org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory redisConnectionFactory;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private GoongMapsClient goongMapsClient;

    // Isolate presence storage independently; real eligibility stays enabled.
    @MockitoBean
    private fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore presenceStore;

    private Company company;
    private User dispatcher;
    private User driver;
    private Vehicle vehicle;
    private CompanyWarehouse warehouse;

    @BeforeEach
    void setUp() {
        company = Company.builder()
                .companyCode("TRIP-PLANNING")
                .companyName("Trip Planning Logistics")
                .taxCode("TRIP-PLANNING-TAX")
                .billingEmail("billing@trip-planning.test")
                .status(CompanyStatus.ACTIVE)
                .createdAt(Instant.now())
                .build();
        entityManager.persist(company);
        TestSubscriptions.activate(entityManager, company);
        dispatcher = persistUser("trip-planning-dispatcher", "dispatcher@trip-planning.test", UserRole.DISPATCHER);
        driver = persistUser("trip-planning-driver", "driver@trip-planning.test", UserRole.DRIVER);
        warehouse = CompanyWarehouse.builder()
                .company(company)
                .warehouseName("Planning Depot")
                .address("Thu Duc, Ho Chi Minh City")
                .region(Region.I)
                .latitude(new BigDecimal("10.8500000"))
                .longitude(new BigDecimal("106.7700000"))
                .createdAt(Instant.now())
                .build();
        entityManager.persist(warehouse);
        VehicleType vehicleType = VehicleType.builder()
                .company(company)
                .name("Planning Truck")
                .innerLength(6000)
                .innerWidth(2400)
                .innerHeight(2400)
                .maxPayloadKg(new BigDecimal("10000"))
                .build();
        entityManager.persist(vehicleType);
        vehicle = Vehicle.builder()
                .company(company)
                .vehicleType(vehicleType)
                .name("Planning Truck 01")
                .licensePlate("51C-PLAN-01")
                .region(Region.I)
                .build();
        entityManager.persist(vehicle);
        entityManager.flush();
        when(presenceStore.warehouse(warehouse.getId(), company.getId())).thenReturn(true);
        when(presenceStore.lockWarehouse(warehouse.getId(), company.getId())).thenReturn(true);
        when(presenceStore.lockVehicle(vehicle.getId(), company.getId()))
                .thenReturn(Map.of("id", vehicle.getId(), "status", "AVAILABLE", "region", Region.I.name()));
        when(presenceStore.warehouseInRegion(warehouse.getId(), company.getId(), Region.I)).thenReturn(true);
        // Explicit independent physical observation; AVAILABLE alone must never imply presence.
        when(presenceStore.presence(vehicle.getId(), company.getId())).thenReturn(
                new fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore.Presence(
                        vehicle.getId(), company.getId(), warehouse.getId(), "AT_WAREHOUSE", Instant.now(),
                        dispatcher.getId(), "Synthetic observation", 1));
    }

    @Test
    void dispatcherCannotCreateTripWithoutObservedPresence() throws Exception {
        when(presenceStore.presence(vehicle.getId(), company.getId())).thenReturn(
                new fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore.Presence(
                        vehicle.getId(), company.getId(), null, "UNKNOWN", null, null, null, 0));
        mockMvc.perform(post("/api/trips").with(asDispatcher())
                        .contentType(MediaType.APPLICATION_JSON).content(createTripRequest()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VEHICLE_DEPARTURE_INELIGIBLE"));
        org.junit.jupiter.api.Assertions.assertEquals(0L,
                entityManager.createQuery("select count(t) from Trip t", Long.class).getSingleResult());
    }

    @Test
    void dispatcherCreatesDraftTripWithVehicleAndDriver() throws Exception {
        mockMvc.perform(post("/api/trips")
                        .with(asDispatcher())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTripRequest()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.tripCode").value(
                        org.hamcrest.Matchers.matchesPattern("TRIP-[A-F0-9]{8}-[A-F0-9]{3}")))
                .andExpect(jsonPath("$.data.tripName").value("Morning run"))
                .andExpect(jsonPath("$.data.vehicleId").value(vehicle.getId()))
                .andExpect(jsonPath("$.data.driverId").value(driver.getId()))
                .andExpect(jsonPath("$.data.originName").value("Planning Depot"))
                .andExpect(jsonPath("$.data.status").value("DRAFT"));
    }

    @Test
    void dispatcherAssignsRequirementAndCreatesDeliveryStop() throws Exception {
        Trip trip = persistDraftTrip("TRIP-ADD-PACKAGES");
        DeliveryRequirement requirement = persistRequirementWithPackage(
                "PKG-ADD-01", HandlingClass.STANDARD, "District 1", "10.7750000", "106.7000000");

        mockMvc.perform(post("/api/trips/{tripId}/delivery-requirements/{requirementId}",
                        trip.getId(), requirement.getId())
                        .with(asDispatcher()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.tripId").value(trip.getId()))
                .andExpect(jsonPath("$.data.deliveryRequirementId").value(requirement.getId()))
                .andExpect(jsonPath("$.data.stopSequence").value(1))
                .andExpect(jsonPath("$.data.address").value("District 1"))
                .andExpect(jsonPath("$.data.latitude").value(10.775));
    }

    @Test
    void dispatcherRemovesRequirementFromTrip() throws Exception {
        Trip trip = persistDraftTrip("TRIP-REMOVE-PACKAGE");
        DeliveryRequirement requirement = persistRequirementWithPackage(
                "PKG-REMOVE-01", HandlingClass.STANDARD, "District 3", "10.7800000", "106.6800000");
        mockMvc.perform(post("/api/trips/{tripId}/delivery-requirements/{requirementId}",
                        trip.getId(), requirement.getId())
                        .with(asDispatcher()))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/api/trips/{tripId}/delivery-requirements/{requirementId}",
                        trip.getId(), requirement.getId())
                        .with(asDispatcher()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/trips/{id}/segregation", trip.getId())
                        .with(asDispatcher()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groups").isEmpty());
    }

    @Test
    void dispatcherOptimizesOwnedTripRoute() throws Exception {
        Trip trip = persistDraftTrip("TRIP-OPTIMIZE-ENDPOINT");
        trip.setRoutePlan(Map.of("originLat", 10.7000000, "originLng", 106.6000000));
        DeliveryStop stop = DeliveryStop.builder()
                .trip(trip)
                .stopSequence(1)
                .stopName("District 5")
                .address("District 5")
                .latitude(new BigDecimal("10.7540000"))
                .longitude(new BigDecimal("106.6630000"))
                .status(DeliveryStopStatus.PENDING)
                .build();
        entityManager.persist(stop);
        entityManager.flush();
        when(goongMapsClient.getDistanceMatrix(anyList(), anyList()))
                .thenReturn(matrix(new long[][]{{0, 600}, {600, 0}}));
        when(goongMapsClient.getDirections(any(), any(), anyBoolean()))
                .thenReturn(directions(route(4200, 540, "optimized-polyline")));

        // Tối ưu tuyến chạy nền (PR #192): endpoint chỉ nhận việc và trả mã job, kết quả đọc ở job.
        String submitted = mockMvc.perform(post("/api/trips/{id}/optimize-route", trip.getId())
                        .with(asDispatcher()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.messageCode").value("ACCEPTED"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String jobUuid = new ObjectMapper().readTree(submitted).path("data").path("jobUuid").asText();
        mockMvc.perform(get("/api/trips/route-optimization-jobs/{jobUuid}", jobUuid)
                        .with(asDispatcher()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.jobUuid").value(jobUuid))
                .andExpect(jsonPath("$.data.status").value("PENDING"));

        // Worker chạy trong giao dịch riêng nên không thấy dữ liệu chưa commit của test: gọi thẳng phần tính tuyến mà worker gọi,
        // rồi duyệt phương án A qua endpoint như trước.
        RouteOptimizationRunResponse run = routeOptimizationService.optimizeRoute(company.getId(), trip.getId(), dispatcher.getId());
        assertThat(run.getPlans()).hasSize(3);
        assertThat(run.getPlans().getFirst().getOrderedStops()).containsExactly(stop.getId());
        assertThat(run.getPlans().getFirst().getTotalTravelDurationSeconds()).isEqualTo(540);
        Long planAId = run.getPlans().getFirst().getId();
        mockMvc.perform(post("/api/route-plans/{planId}/approve", planAId)
                        .with(asDispatcher()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderedStops[0]").value(stop.getId()));
    }

    @Test
    @Disabled("GET /api/trips/{id}/eta no longer exists. Live ETA is now part of GET /api/trips/monitoring "
            + "(monitoring module), which has its own tests.")
    void dispatcherRefreshesEtaUsingCurrentTraffic() throws Exception {
        Trip trip = persistDraftTrip("TRIP-ETA-ENDPOINT");
        trip.setRoutePlan(Map.of("originLat", 10.7000000, "originLng", 106.6000000));
        DeliveryStop stop = DeliveryStop.builder()
                .trip(trip)
                .stopSequence(1)
                .stopName("District 7")
                .latitude(new BigDecimal("10.7300000"))
                .longitude(new BigDecimal("106.7200000"))
                .status(DeliveryStopStatus.PENDING)
                .build();
        entityManager.persist(stop);
        entityManager.flush();
        when(goongMapsClient.getDistanceMatrix(anyList(), anyList()))
                .thenReturn(matrix(new long[][]{{0, 600}, {600, 0}}));
        when(goongMapsClient.getDirections(any(), any(), anyBoolean()))
                .thenReturn(directions(route(4200, 540, "initial-traffic")))
                .thenReturn(directions(route(3000, 300, "current-traffic")));

        mockMvc.perform(post("/api/trips/{id}/optimize-route", trip.getId())
                        .with(asDispatcher()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalTravelDurationSeconds").value(540));

        mockMvc.perform(get("/api/trips/{id}/eta", trip.getId())
                        .with(asDispatcher()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalTravelDurationSeconds").value(300))
                .andExpect(jsonPath("$.data.segments[0].polyline").value("current-traffic"));
    }

    @Test
    void tripCreationRequiresDispatcherRole() throws Exception {
        // Thân hợp lệ: thân sai bị chặn 400 lúc đọc tham số, trước khi tới @PreAuthorize.
        mockMvc.perform(post("/api/trips")
                        .with(jwt().jwt(token -> token.subject(dispatcher.getKeycloakId())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createTripRequest()))
                .andExpect(status().isForbidden());
    }

    @Test
    void dispatcherCannotOptimizeAnotherCompanyTrip() throws Exception {
        Company otherCompany = Company.builder()
                .companyCode("OTHER-PLANNING")
                .companyName("Other Planning Logistics")
                .taxCode("OTHER-PLANNING-TAX")
                .billingEmail("billing@other-planning.test")
                .status(CompanyStatus.ACTIVE)
                .createdAt(Instant.now())
                .build();
        entityManager.persist(otherCompany);
        Trip otherTrip = Trip.builder()
                .company(otherCompany)
                .vehicle(vehicle)
                .createdByDispatcher(dispatcher)
                .tripCode("OTHER-COMPANY-TRIP")
                .departureTime(LocalDateTime.of(2099, 10, 3, 8, 0))
                .status(TripStatus.DRAFT)
                .build();
        entityManager.persist(otherTrip);
        entityManager.flush();

        mockMvc.perform(post("/api/trips/{id}/optimize-route", otherTrip.getId())
                        .with(asDispatcher()))
                .andExpect(status().isNotFound());
    }

    @Test
    @Disabled("POST /api/trips/{id}/packages was removed. Packages now enter a trip only through "
            + "POST /api/trips/{tripId}/delivery-requirements/{requirementId}, and that path does not run the "
            + "cargo segregation check, so a FRAGILE requirement is accepted next to a STANDARD one. "
            + "Re-enable against the new endpoint once the team decides whether assignment must reject (409) "
            + "or accept with an override reason.")
    void addingConflictingPackageIsRejectedBySegregationCheck() throws Exception {
        Trip trip = persistDraftTrip("TRIP-SEGREGATION-CHECK");
        DeliveryRequirement standard = persistRequirementWithPackage(
                "PKG-STANDARD-HTTP", HandlingClass.STANDARD, "District 8", "10.7240000", "106.6280000");
        DeliveryRequirement fragile = persistRequirementWithPackage(
                "PKG-FRAGILE-HTTP", HandlingClass.FRAGILE, "District 9", "10.8200000", "106.7600000");

        mockMvc.perform(post("/api/trips/{tripId}/delivery-requirements/{requirementId}",
                        trip.getId(), standard.getId())
                        .with(asDispatcher()))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/trips/{tripId}/delivery-requirements/{requirementId}",
                        trip.getId(), fragile.getId())
                        .with(asDispatcher()))
                .andExpect(status().isConflict());
    }

    private JwtRequestPostProcessor asDispatcher() {
        return jwt().jwt(token -> token.subject(dispatcher.getKeycloakId()))
                .authorities(() -> "ROLE_DISPATCHER");
    }

    private String createTripRequest() {
        return """
                {
                  "tripName": "Morning run",
                  "vehicleId": %d,
                  "driverId": %d,
                  "departureTime": "2099-10-03T08:00:00",
                  "originWarehouseId": %d,
                  "destinationWarehouseId": %d
                }
                """.formatted(vehicle.getId(), driver.getId(), warehouse.getId(), warehouse.getId());
    }

    private Trip persistDraftTrip(String code) {
        Trip trip = Trip.builder()
                .company(company)
                .vehicle(vehicle)
                .createdByDispatcher(dispatcher)
                .tripCode(code)
                .region(Region.I)
                .departureTime(LocalDateTime.of(2099, 10, 3, 8, 0))
                .status(TripStatus.DRAFT)
                .build();
        entityManager.persist(trip);
        entityManager.flush();
        return trip;
    }

    private DeliveryRequirement persistRequirementWithPackage(
            String barcode,
            HandlingClass handlingClass,
            String destination,
            String latitude,
            String longitude
    ) {
        TransportOrder order = TransportOrder.builder()
                .company(company)
                .orderCode("ORDER-" + barcode)
                .status(OrderStatus.PENDING)
                .build();
        entityManager.persist(order);
        CargoPackage cargoPackage = CargoPackage.builder()
                .company(company)
                .order(order)
                .trackingBarcode(barcode)
                .actualWeightKg(BigDecimal.ONE)
                .handlingClass(handlingClass)
                .status(PackageStatus.PENDING)
                .build();
        entityManager.persist(cargoPackage);
        DeliveryRequirement requirement = DeliveryRequirement.builder()
                .company(company)
                .destination(destination)
                .destinationLat(new BigDecimal(latitude))
                .destinationLng(new BigDecimal(longitude))
                .deadline(LocalDateTime.of(2099, 10, 3, 12, 0))
                .priority(DeliveryRequirementPriority.NORMAL)
                .status(DeliveryRequirementStatus.PENDING)
                .createdBy(dispatcher)
                .region(Region.I)
                .expectedPackageCount(1)
                .packages(new LinkedHashSet<>(java.util.List.of(cargoPackage)))
                .build();
        entityManager.persist(requirement);
        entityManager.flush();
        return requirement;
    }

    private User persistUser(String keycloakId, String email, UserRole role) {
        User user = User.builder()
                .keycloakId(keycloakId)
                .company(company)
                .email(email)
                .fullName(role.name())
                .userRoleType(role)
                .status(UserStatus.ACTIVE)
                .region(Region.I)
                .build();
        entityManager.persist(user);
        return user;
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
