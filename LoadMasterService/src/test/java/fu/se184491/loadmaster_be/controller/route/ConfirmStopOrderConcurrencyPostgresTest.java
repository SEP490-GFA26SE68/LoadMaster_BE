package fu.se184491.loadmaster_be.controller.route;

import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Hai người cùng đổi thứ tự điểm giao của một chuyến: thứ tự cuối luôn là trọn thứ tự của một lệnh, tuyến khớp thứ tự đó. */
class ConfirmStopOrderConcurrencyPostgresTest extends StopOrderPostgresTestBase {

    @Test
    @DisplayName("Có người chốt thứ tự khác trong lúc lệnh trước đang hỏi bản đồ: giữ thứ tự và tuyến của lệnh sau")
    void laterOrderWinsWhileTheFirstIsAskingTheMap() throws Exception {
        Fixture trip = draftTrip(3);
        CountDownLatch firstIsAsking = new CountDownLatch(1);
        CountDownLatch secondIsDone = new CountDownLatch(1);
        AtomicBoolean firstCall = new AtomicBoolean(true);
        when(goongMapsClient.getDirections(any(), any(), anyBoolean())).thenAnswer(call -> {
            if (firstCall.getAndSet(false)) {
                firstIsAsking.countDown();
                assertThat(secondIsDone.await(10, TimeUnit.SECONDS)).isTrue();
            }
            return directions(route(LEG_METERS, LEG_SECONDS, "polyline"));
        });

        CompletableFuture<ResultActions> first = elsewhere(() -> confirm(trip, trip.order(3, 1, 2)));
        assertThat(firstIsAsking.await(10, TimeUnit.SECONDS)).isTrue();
        confirm(trip, trip.order(2, 3, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routeAvailable").value(true));
        secondIsDone.countDown();

        first.get(20, TimeUnit.SECONDS).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routeAvailable").value(false))
                .andExpect(jsonPath("$.data.warnings", contains("ROUTE_SERVICE_UNAVAILABLE")));
        assertThat(savedOrder(trip)).isEqualTo(trip.order(2, 3, 1));
        assertOneRouteOfTheSavedOrder(trip);
    }

    @Test
    @DisplayName("Hai người bấm chốt hai thứ tự khác nhau cùng lúc: cả hai được nhận lần lượt, không trộn thứ tự")
    void twoOrdersAtTheSameTimeLeaveOneWholeOrder() throws Exception {
        Fixture trip = draftTrip(4);
        List<Long> one = trip.order(3, 1, 4, 2);
        List<Long> two = trip.order(4, 2, 1, 3);

        for (ResultActions answer : atTheSameTime(trip, () -> confirm(trip, one), () -> confirm(trip, two))) {
            answer.andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PLANNED"));
        }

        assertThat(savedOrder(trip)).isIn(one, two);
        assertOneRouteOfTheSavedOrder(trip);
    }

    @Test
    @DisplayName("Một người duyệt tuyến, một người chốt thứ tự cùng lúc: tuyến còn hiệu lực đúng với thứ tự cuối")
    void approvingARouteWhileConfirmingLeavesOneWholeOrder() throws Exception {
        Fixture trip = draftTrip(3);
        RouteOptimizationRunResponse run = optimizeRoute(trip);
        List<Long> proposed = run.getPlans().getFirst().getOrderedStops();
        List<Long> manual = proposed.reversed();

        for (ResultActions answer : atTheSameTime(trip, () -> approveRoute(trip, run.getPlans().getFirst().getId()),
                () -> confirm(trip, manual))) {
            answer.andExpect(status().isOk());
        }

        assertThat(savedStatus(trip)).isEqualTo("PLANNED");
        assertThat(savedOrder(trip)).isIn(proposed, manual);
        assertOneRouteOfTheSavedOrder(trip);
    }

    @Test
    @DisplayName("Đang chờ bản đồ thì không giữ kết nối cơ sở dữ liệu nào")
    void waitingForTheMapHoldsNoDatabaseConnection() throws Exception {
        Fixture trip = draftTrip(2);
        AtomicInteger connections = new AtomicInteger(-1);
        when(goongMapsClient.getDirections(any(), any(), anyBoolean())).thenAnswer(call -> {
            connections.compareAndSet(-1, connectionsAfterSettling());
            return directions(route(LEG_METERS, LEG_SECONDS, "polyline"));
        });

        confirm(trip, trip.order(2, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routeAvailable").value(true));

        assertThat(connections.get()).isZero();
        assertOneRouteOfTheSavedOrder(trip);
    }

    /** Giữ khoá dòng chuyến tới khi cả hai lệnh cùng đang đợi khoá đó, rồi thả. */
    private List<ResultActions> atTheSameTime(Fixture trip, Callable<ResultActions> one, Callable<ResultActions> two)
            throws Exception {
        List<CompletableFuture<ResultActions>> answers = inTransaction(() -> {
            entityManager.createNativeQuery("select id from trips where id = :id for update")
                    .setParameter("id", trip.tripId()).getSingleResult();
            List<CompletableFuture<ResultActions>> started = List.of(elsewhere(one), elsewhere(two));
            waitUntilBlocked(2);
            return started;
        });
        return List.of(answers.get(0).get(20, TimeUnit.SECONDS), answers.get(1).get(20, TimeUnit.SECONDS));
    }

    private void assertOneRouteOfTheSavedOrder(Fixture trip) {
        assertThat(count("select count(distinct stop_sequence) from delivery_stops where trip_id = ? "
                + "and stop_sequence between 1 and ?", trip.tripId(), trip.stops().size())).isEqualTo(trip.stops().size());
        assertThat(activeRoutes(trip)).isEqualTo(1);
        assertThat(activeRouteStops(trip)).isEqualTo(savedOrder(trip));
    }

    /** Số kết nối khác đang mở; phiên vừa đóng cần vài mili giây mới biến khỏi {@code pg_stat_activity} nên chờ tối đa một giây. */
    private int connectionsAfterSettling() throws SQLException, InterruptedException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            int open = -1;
            for (int attempt = 0; attempt < 20 && open != 0; attempt++) {
                if (attempt > 0) {
                    Thread.sleep(50);
                }
                try (ResultSet rows = statement.executeQuery("select count(*) from pg_stat_activity "
                        + "where datname = current_database() and pid <> pg_backend_pid()")) {
                    rows.next();
                    open = rows.getInt(1);
                }
            }
            return open;
        }
    }
}
