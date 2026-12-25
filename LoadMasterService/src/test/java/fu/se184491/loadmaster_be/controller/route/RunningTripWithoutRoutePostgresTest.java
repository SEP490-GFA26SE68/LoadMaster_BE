package fu.se184491.loadmaster_be.controller.route;

import com.jayway.jsonpath.JsonPath;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Giám sát chuyến đang chạy mà không có tuyến, kể cả khi có điểm giao chưa có toạ độ. */
class RunningTripWithoutRoutePostgresTest extends StopOrderPostgresTestBase {

    private static final LocalDateTime PASSED = LocalDateTime.of(2020, 1, 1, 9, 0);
    private static final LocalDateTime AHEAD = LocalDateTime.of(2099, 10, 3, 18, 0);

    @Test
    void aStopWithoutCoordinatesStaysOnTheListAndIsLateOnceItsDeadlinePassed() throws Exception {
        Fixture trip = runningTrip(3);
        Long middle = trip.stops().get(1);
        customerDeadline(trip, middle, PASSED);
        loseCoordinates(middle);

        String seen = monitoring(trip);

        assertThat(stopIds(seen)).isEqualTo(trip.stops());
        assertThat(stop(seen, 1)).containsEntry("deadlineStatus", "MISSED")
                .containsEntry("deadline", "2020-01-01T09:00+07:00").doesNotContainKey("eta");
        assertThat(stop(seen, 0)).containsKey("eta");
        assertThat(stop(seen, 2)).containsKey("eta");
        // Bảng cảnh báo đòi giờ đến nên điểm này không có dòng cảnh báo
        assertThat(count("select count(*) from eta_risk_alerts where trip_id = ?", trip.tripId())).isZero();
    }

    @Test
    void aStopWithoutCoordinatesHasNoDeadlineLevelWhileItsDeadlineIsAhead() throws Exception {
        Fixture trip = runningTrip(3);
        Long first = trip.stops().getFirst();
        customerDeadline(trip, first, AHEAD);
        loseCoordinates(first);
        loseCoordinates(trip.stops().get(1));

        String seen = monitoring(trip);

        assertThat(stopIds(seen)).isEqualTo(trip.stops());
        assertThat(stop(seen, 0)).containsEntry("deadline", "2099-10-03T18:00+07:00")
                .doesNotContainKeys("eta", "deadlineStatus");
        assertThat(stop(seen, 1)).doesNotContainKeys("eta", "deadline", "deadlineStatus");
        assertThat(stop(seen, 2)).containsKey("eta");
    }

    @Test
    void reroutingNamesTheNextStopThatHasNoCoordinates() throws Exception {
        Fixture trip = runningTrip(3);
        Long next = trip.stops().getFirst();
        loseCoordinates(next);

        send(trip.dispatcher(), "DISPATCHER", post("/api/trips/" + trip.tripId() + "/reroute"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_STOP_COORDINATES"))
                .andExpect(jsonPath("$.errors.stopIds[0]").value(next));
    }

    @Test
    void theBoardAsksTheSameNumberOfQuestionsHoweverManyStopsATripHas() throws Exception {
        long few = boardStatements(3);
        long many = boardStatements(9);

        assertThat(many).as("số câu truy vấn với 9 điểm so với 3 điểm").isEqualTo(few);
    }

    private long boardStatements(int stops) throws Exception {
        Fixture trip = runningTrip(stops);
        for (Long stop : trip.stops()) {
            customerDeadline(trip, stop, AHEAD);
        }
        Statistics statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        boolean before = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        // Bộ đếm là của cả ứng dụng, việc chạy nền có lúc chen vào: lấy lượt ít câu nhất trong năm lượt
        long statements = Long.MAX_VALUE;
        String board = null;
        for (int round = 0; round < 5; round++) {
            statistics.clear();
            board = body(send(trip.dispatcher(), "DISPATCHER", get("/api/trips/monitoring")));
            statements = Math.min(statements, statistics.getPrepareStatementCount());
        }
        statistics.setStatisticsEnabled(before);
        assertThat((List<Object>) JsonPath.read(board, "$.data[0].stops[*].eta")).hasSize(stops);
        assertThat((List<Object>) JsonPath.read(board, "$.data[0].stops[*].deadline")).hasSize(stops);
        return statements;
    }

    /** Xe đang chạy và vừa gửi một điểm vị trí; chuyến không có tuyến nên không điểm nào có giờ đến kế hoạch. */
    private Fixture runningTrip(int stops) throws Exception {
        Fixture trip = trip(TripStatus.IN_TRANSIT, stops);
        String driver = addUser(trip, UserRole.DRIVER);
        jdbc.update("update trips set driver_user_id = (select id from users where keycloak_id = ?) where id = ?",
                driver, trip.tripId());
        send(driver, "DRIVER", post("/api/driver/location")
                .content("{\"tripId\":\"" + trip.tripId() + "\",\"lat\":10.80,\"lng\":106.70}"))
                .andExpect(status().is2xxSuccessful());
        return trip;
    }

    private void loseCoordinates(Long stop) {
        jdbc.update("update delivery_stops set latitude = null, longitude = null where id = ?", stop);
    }

    private String monitoring(Fixture trip) throws Exception {
        return body(send(trip.dispatcher(), "DISPATCHER", get("/api/trips/" + trip.tripId() + "/monitoring")));
    }

    private ResultActions send(String who, String role, MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(as(who, role)).contentType(MediaType.APPLICATION_JSON));
    }

    private static String body(ResultActions answer) throws Exception {
        return answer.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static List<Long> stopIds(String monitoring) {
        List<String> ids = JsonPath.read(monitoring, "$.data.stops[*].stopId");
        return ids.stream().map(Long::valueOf).toList();
    }

    private static Map<String, Object> stop(String monitoring, int index) {
        List<Map<String, Object>> stops = JsonPath.read(monitoring, "$.data.stops[*]");
        return stops.get(index);
    }
}
