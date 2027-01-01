package fu.se184491.loadmaster_be.service.assistant.tool.data;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.request.trip.RejectTripClaimRequest;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.service.notification.NotificationService;
import fu.se184491.loadmaster_be.entity.trip.TripClaim;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.service.trip.TripClaimService;
import fu.se184491.loadmaster_be.service.trip.TripService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:driver-assignment;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class DriverAssignmentIntegrationTest {
    @Autowired private EntityManager em;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private TripService trips;
    @Autowired private TripClaimService claims;
    @MockitoBean private JwtDecoder jwtDecoder;

    @Autowired private NotificationService notifications;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void decisionsWithinTripRegion(boolean approveFirst) throws Exception {
        String suffix = approveFirst ? "A" : "B";
        var tx = new TransactionTemplate(transactions);
        Long tripId = tx.execute(status -> {
            var data = new ToolFixtures(em);
            var company = data.company("CLAIMS" + suffix, "Claims");
            var actor = data.user(company, "decider" + suffix, UserRole.DISPATCHER, "Minh");
            actor.setRegion(Region.III);
            data.user(company, "peer" + suffix, UserRole.DISPATCHER, "Peer").setRegion(Region.III);
            data.user(company, "away" + suffix, UserRole.DISPATCHER, "Away").setRegion(Region.I);
            data.user(data.company("OTHER" + suffix, "Other"), "external" + suffix, UserRole.DISPATCHER, "Other").setRegion(Region.III);
            var depot = CompanyWarehouse.builder().company(company).warehouseName("Depot")
                    .address("Depot").region(Region.III).isActive(true).build();
            em.persist(depot);
            var start = LocalDateTime.now();
            var vehicle = data.vehicle(company, "51A-11111" + suffix);
            for (int i = 0; i < 2; i++) {
                var driver = data.user(company, "candidate" + suffix + i, UserRole.DRIVER, "Driver" + i);
                driver.setRegion(i == 0 ? Region.I : Region.III);
                var prior = data.trip(company, vehicle, actor, driver, "PREV" + suffix + i, "Delivered",
                        TripStatus.DELIVERED, start.minusDays(1));
                prior.setDestinationWarehouse(depot);
                prior.setCompletedAt(start.minusHours(1));
                prior.setRegion(driver.getRegion());
            }
            var trip = data.trip(company, vehicle, actor, null, "OPEN" + suffix, "Open", TripStatus.PLANNED, start.plusHours(1));
            trip.setRegion(Region.III);
            return trip.getId();
        });
        try {
            ToolFixtures.signIn("candidate" + suffix + "0");
            var first = claims.claimTrip(tripId, null);
            ToolFixtures.signIn("candidate" + suffix + "1");
            var second = claims.claimTrip(tripId, null);
            ToolFixtures.signIn("decider" + suffix);
            if (approveFirst) {
                var gate = new CyclicBarrier(2);
                try (var pool = Executors.newFixedThreadPool(2)) {
                    var a = pool.submit(() -> decide(new Request("decider" + suffix, tripId, first.id()), gate));
                    var b = pool.submit(() -> decide(new Request("peer" + suffix, tripId, second.id()), gate));
                    String one = a.get(20, TimeUnit.SECONDS);
                    String two = b.get(20, TimeUnit.SECONDS);
                    if ("approved".equals(one)) assertThat(two).isEqualTo("Minh");
                    else assertThat(List.of(one, two)).containsExactly("Peer", "approved");
                }
                assertThat(claims.listPendingClaims()).isEmpty();
                return;
            }
            claims.rejectClaim(tripId, first.id(), new RejectTripClaimRequest("Thiếu giấy tờ"));
            ToolFixtures.signIn("candidate" + suffix + "1");
            assertThat(claims.getOpenTrips()).hasSize(1);
            assertThat(notifications.list().getItems()).isEmpty();
            ToolFixtures.signIn("peer" + suffix);
            assertThat(claims.listPendingClaims()).hasSize(1);
            assertThat(notifications.list().getItems()).singleElement().satisfies(n -> {
                assertThat(n.getActorName()).isEqualTo("Minh");
                assertThat(n.getActionType()).isEqualTo("TRIP_CLAIM_REJECTED");
            });
            var error = assertThrows(AppException.class,
                    () -> claims.approveClaim(tripId, first.id()));
            assertThat(error.getDetails()).isEqualTo(Map.of("decision", "REJECTED", "decidedByName", "Minh"));
            claims.approveClaim(tripId, second.id());
            ToolFixtures.signIn("candidate" + suffix + "0");
            assertThat(notifications.list().getItems()).singleElement().satisfies(n ->
                    assertThat(n.getNewValues().get("reason")).isEqualTo("Thiếu giấy tờ"));
            ToolFixtures.signIn("decider" + suffix);
            assertThat(notifications.list().getItems()).singleElement().satisfies(n ->
                    assertThat(n.getActionType()).isEqualTo("TRIP_CLAIM_APPROVED"));
            for (String user : List.of("external" + suffix, "away" + suffix)) {
                ToolFixtures.signIn(user);
                assertThat(notifications.list().getItems()).isEmpty();
            }
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private record Request(String dispatcher, Long tripId, Long claimId) {}

    @Test
    void onlyOneDispatcherCanApproveAfterSameDayDelivery() throws Exception {
        var requests = new Request[2];
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var data = new ToolFixtures(em);
            var company = data.company("BUSY", "Busy driver test");
            var driver = data.user(company, "busy-driver", UserRole.DRIVER, "Driver");
            driver.setRegion(Region.I);
            var warehouse = CompanyWarehouse.builder().company(company).warehouseName("Depot")
                    .address("Depot").region(Region.I).isActive(true).build();
            em.persist(warehouse);
            var start = LocalDateTime.of(2026, 12, 9, 10, 0);
            for (int i = 0; i < 2; i++) {
                String key = "dispatch-" + i;
                var dispatcher = data.user(company, key, UserRole.DISPATCHER, key);
                dispatcher.setRegion(Region.I);
                var vehicle = data.vehicle(company, "51A-0010" + i);
                if (i == 0) {
                    var prior = data.trip(company, vehicle, dispatcher, driver, "OLD", "Delivered",
                            TripStatus.DELIVERED, start.minusHours(2));
                    prior.setDestinationWarehouse(warehouse);
                    prior.setCompletedAt(start.minusHours(1));
                    prior.setRegion(Region.I);
                }
                var trip = data.trip(company, vehicle, dispatcher, null, "NEW" + i, key, TripStatus.PLANNED, start);
                trip.setRegion(Region.I);
                var claim = TripClaim.builder().company(company).driver(driver).trip(trip).build();
                em.persist(claim);
                requests[i] = new Request(key, trip.getId(), claim.getId());
            }
        });

        ToolFixtures.signIn(requests[0].dispatcher());
        try (var pool = Executors.newFixedThreadPool(2)) {
            assertThat(trips.getDrivers()).singleElement().satisfies(d -> assertThat(d.busy()).isFalse());
            var gate = new CyclicBarrier(2);
            var first = pool.submit(() -> approve(requests[0], gate));
            var second = pool.submit(() -> approve(requests[1], gate));
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("approved", "DRIVER_TRIP_UNFINISHED");
            assertThat(trips.getDrivers()).singleElement().satisfies(d -> assertThat(d.busy()).isTrue());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private String decide(Request request, CyclicBarrier gate) throws Exception {
        ToolFixtures.signIn(request.dispatcher());
        try {
            gate.await(10, TimeUnit.SECONDS);
            claims.approveClaim(request.tripId(), request.claimId());
            return "approved";
        } catch (AppException ex) {
            Map<?, ?> details = (Map<?, ?>) ex.getDetails();
            assertThat(details.get("decision")).isEqualTo("APPROVED");
            return (String) details.get("decidedByName");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private String approve(Request request, CyclicBarrier gate) throws Exception {
        ToolFixtures.signIn(request.dispatcher());
        try {
            gate.await(10, TimeUnit.SECONDS);
            claims.approveClaim(request.tripId(), request.claimId());
            return "approved";
        } catch (AppException ex) {
            return ex.getErrorCode().name();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
