package fu.se184491.loadmaster_be.controller.route;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.goong.LatLng;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import fu.se184491.loadmaster_be.exception.ServiceUnavailableException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code POST /api/trips/{id}/confirm-stop-order}: từng dòng của hợp đồng, qua HTTP và PostgreSQL thật. */
class ConfirmStopOrderPostgresTest extends StopOrderPostgresTestBase {

    // ---------- chốt được ----------

    /** Lượt ghi tuyến hỏng sau khi thứ tự đã lưu: lệnh đã có hiệu lực nên không được trả lỗi. */
    @Test
    void aRouteThatCannotBeSavedDoesNotFailTheConfirmation() throws Exception {
        Fixture fixture = draftTrip(3);
        // PostgreSQL không nhận ký tự NUL trong cột chữ: câu ghi chặng đường lỗi thật.
        when(goongMapsClient.getDirections(any(), any(), anyBoolean()))
                .thenReturn(directions(route(LEG_METERS, LEG_SECONDS, "a\u0000b")));

        confirm(fixture, fixture.order(3, 1, 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.orderChanged").value(true))
                .andExpect(jsonPath("$.data.routeAvailable").value(false))
                .andExpect(jsonPath("$.data.warnings", contains("ROUTE_SERVICE_UNAVAILABLE")));

        assertThat(savedOrder(fixture)).isEqualTo(fixture.order(3, 1, 2));
        assertThat(activeRoutes(fixture)).isZero();
    }

    @Test
    @DisplayName("Chuyến nháp ba điểm, chốt thứ tự 3, 1, 2: lưu đúng thứ tự, sang Đã lập kế hoạch, có tuyến và giờ đến")
    void draftTripWithNewOrderIsSavedPlannedAndRouted() throws Exception {
        Fixture trip = draftTrip(3);
        List<Long> order = trip.order(3, 1, 2);

        confirm(trip, order).andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.tripId").value(trip.tripId()))
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.orderChanged").value(true))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false))
                .andExpect(jsonPath("$.data.routeAvailable").value(true))
                .andExpect(jsonPath("$.data.stops[*].stopId", contains(ids(order))))
                .andExpect(jsonPath("$.data.stops[*].stopSequence", contains(1, 2, 3)))
                // 10 phút mỗi chặng, 15 phút bốc dỡ ở mỗi điểm; giờ Việt Nam, không kèm múi giờ.
                .andExpect(jsonPath("$.data.stops[*].plannedArrival",
                        contains("2099-10-03T08:10:00", "2099-10-03T08:35:00", "2099-10-03T09:00:00")))
                .andExpect(jsonPath("$.data.warnings", empty()));

        assertThat(savedOrder(trip)).isEqualTo(order);
        assertThat(savedStatus(trip)).isEqualTo("PLANNED");
        assertThat(activeRoutes(trip)).isEqualTo(1);
        assertThat(activeRouteStops(trip)).isEqualTo(order);
        assertThat(count("select count(*) from audit_logs where entity_name = 'Trip' and entity_id = ? "
                + "and action_type = 'TRIP_STATUS_TRANSITION'", String.valueOf(trip.tripId()))).isEqualTo(1);
    }

    @Test
    @DisplayName("GET /detail và /route-plans/active trả thứ tự mới ngay sau lệnh")
    void detailAndActiveRouteShowTheNewOrderRightAway() throws Exception {
        Fixture trip = draftTrip(3);
        List<Long> order = trip.order(3, 1, 2);
        confirm(trip, order).andExpect(status().isOk());

        detail(trip).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.trip.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.stops[*].id", contains(ids(order))))
                .andExpect(jsonPath("$.data.stops[*].stopSequence", contains(1, 2, 3)));
        activeRoute(trip).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.legs[*].endStopId", contains(ids(order))))
                .andExpect(jsonPath("$.data.totalDistanceMeters").value(3 * LEG_METERS));
    }

    @Test
    @DisplayName("Chuyến nháp chốt đúng thứ tự đã nhập: hai cờ false, vẫn sang Đã lập kế hoạch và tính tuyến")
    void draftTripKeepingTheEnteredOrderIsPlanned() throws Exception {
        Fixture trip = draftTrip(3);

        confirm(trip, trip.stops()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.orderChanged").value(false))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false))
                .andExpect(jsonPath("$.data.routeAvailable").value(true))
                .andExpect(jsonPath("$.data.warnings", empty()));

        assertThat(savedOrder(trip)).isEqualTo(trip.stops());
        assertThat(savedStatus(trip)).isEqualTo("PLANNED");
        assertThat(activeRouteStops(trip)).isEqualTo(trip.stops());
    }

    @Test
    @DisplayName("Chốt lại cùng thứ tự: giữ tuyến đang có, không gọi lại bản đồ, không ghi gì thêm")
    void confirmingTheSameOrderAgainKeepsTheRoute() throws Exception {
        Fixture trip = draftTrip(3);
        List<Long> order = trip.order(3, 1, 2);
        confirm(trip, order).andExpect(status().isOk());
        Long routeId = jdbc.queryForObject("select id from route_plans where trip_id = ?", Long.class, trip.tripId());
        int auditRows = auditRows(trip);

        confirm(trip, order).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.orderChanged").value(false))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false))
                .andExpect(jsonPath("$.data.routeAvailable").value(true))
                .andExpect(jsonPath("$.data.stops[*].stopId", contains(ids(order))))
                .andExpect(jsonPath("$.data.stops[*].plannedArrival",
                        contains("2099-10-03T08:10:00", "2099-10-03T08:35:00", "2099-10-03T09:00:00")))
                .andExpect(jsonPath("$.data.warnings", empty()));

        verify(goongMapsClient, times(3)).getDirections(any(), any(), anyBoolean());
        assertThat(jdbc.queryForList("select id from route_plans where trip_id = ?", Long.class, trip.tripId()))
                .containsExactly(routeId);
        assertThat(activeRoutes(trip)).isEqualTo(1);
        assertThat(auditRows(trip)).isEqualTo(auditRows);
    }

    @Test
    @DisplayName("Tuyến đang dùng đi theo thứ tự khác điểm giao thì không giữ, phải tính lại")
    void aRouteOfAnotherOrderIsNotKept() throws Exception {
        Fixture trip = draftTrip(3);
        confirm(trip, trip.order(3, 1, 2)).andExpect(status().isOk());
        jdbc.update("update delivery_stops set stop_sequence = stop_sequence + 100 where trip_id = ?", trip.tripId());
        jdbc.update("update delivery_stops set stop_sequence = 104 - stop_sequence where trip_id = ?", trip.tripId());

        confirm(trip, savedOrder(trip)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false));

        assertThat(activeRouteStops(trip)).isEqualTo(savedOrder(trip));
    }

    @Test
    @DisplayName("Điều phối viên khác vùng của chuyến bị từ chối, không đổi gì")
    void dispatcherOfAnotherRegionIsRefused() throws Exception {
        Fixture trip = draftTrip(3);
        jdbc.update("update users set region = 'II' where keycloak_id = ?", trip.dispatcher());

        confirm(trip, trip.order(3, 1, 2)).andExpect(status().isBadRequest());

        assertThat(savedOrder(trip)).isEqualTo(trip.stops());
        assertThat(savedStatus(trip)).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("Bản đồ được hỏi từng chặng, đúng chiều, theo thứ tự đã chốt")
    void theMapIsAskedLegByLegInTheConfirmedOrder() throws Exception {
        Fixture trip = draftTrip(3);

        confirm(trip, trip.order(3, 1, 2)).andExpect(status().isOk());

        ArgumentCaptor<LatLng> from = ArgumentCaptor.forClass(LatLng.class);
        ArgumentCaptor<LatLng> to = ArgumentCaptor.forClass(LatLng.class);
        verify(goongMapsClient, times(3)).getDirections(from.capture(), to.capture(), anyBoolean());
        assertThat(from.getAllValues()).extracting(LatLng::latitude).containsExactly(10.85, 10.73, 10.71);
        assertThat(to.getAllValues()).extracting(LatLng::latitude).containsExactly(10.73, 10.71, 10.72);
    }

    @Test
    @DisplayName("Toạ độ một điểm đổi trong lúc hỏi bản đồ thì không gắn tuyến vừa tính")
    void aRouteOfCoordinatesThatChangedMeanwhileIsNotAttached() throws Exception {
        Fixture trip = draftTrip(3);
        when(goongMapsClient.getDirections(any(), any(), anyBoolean())).thenAnswer(call -> {
            jdbc.update("update delivery_stops set latitude = 10.9 where id = ?", trip.stops().getFirst());
            return directions(route(LEG_METERS, LEG_SECONDS, "polyline"));
        });

        confirm(trip, trip.order(3, 1, 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routeAvailable").value(false));

        assertThat(activeRoutes(trip)).isZero();
    }

    @Test
    @DisplayName("Chuyến Đã lập kế hoạch chưa có tuyến, chốt lại cùng thứ tự: thử tính tuyến, phương án xếp hàng giữ nguyên")
    void confirmingTheSameOrderWithoutARouteTriesAgain() throws Exception {
        Fixture trip = trip(TripStatus.PLANNED, 3);
        Long loadPlan = freshApprovedLoadPlan(trip);

        confirm(trip, trip.stops()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false))
                .andExpect(jsonPath("$.data.routeAvailable").value(true));

        assertThat(loadPlanStale(loadPlan)).isFalse();
        assertThat(count("select count(*) from load_plans where id = ? and is_approved", loadPlan)).isEqualTo(1);
        assertThat(activeRouteStops(trip)).isEqualTo(trip.stops());
    }

    @Test
    @DisplayName("Đổi thứ tự: mọi phương án xếp hàng của chuyến thành lỗi thời, chuyến khác giữ nguyên; đổi tiếp thì cờ là false")
    void changedOrderMarksLoadPlansStaleOnce() throws Exception {
        Fixture trip = trip(TripStatus.PLANNED, 3);
        Long approvedPlan = freshApprovedLoadPlan(trip);
        Long otherPlan = freshLoadPlan(trip, false);
        Long planOfAnotherTrip = freshApprovedLoadPlan(trip(TripStatus.PLANNED, 2));

        confirm(trip, trip.order(2, 1, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(true))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(true));
        assertThat(loadPlanStale(approvedPlan)).isTrue();
        assertThat(loadPlanStale(otherPlan)).isTrue();
        assertThat(loadPlanStale(planOfAnotherTrip)).isFalse();
        assertThat(count("select count(*) from load_plans where id = ? and is_approved", approvedPlan)).isZero();

        confirm(trip, trip.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(true))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false));
        assertThat(savedOrder(trip)).isEqualTo(trip.stops());
    }

    // ---------- không tính được tuyến vẫn chốt được ----------

    @Test
    @DisplayName("Một điểm chưa có toạ độ: vẫn 200, lưu thứ tự, sang Đã lập kế hoạch, không gọi bản đồ, giờ đến là null")
    void missingStopCoordinatesStillConfirms() throws Exception {
        Fixture trip = draftTrip(3);
        jdbc.update("update delivery_stops set latitude = null, longitude = null where id = ?", trip.stops().get(1));
        List<Long> order = trip.order(3, 1, 2);

        confirm(trip, order).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.orderChanged").value(true))
                .andExpect(jsonPath("$.data.routeAvailable").value(false))
                .andExpect(jsonPath("$.data.stops[*].stopId", contains(ids(order))))
                .andExpect(jsonPath("$.data.stops[0]", hasKey("plannedArrival")))
                .andExpect(jsonPath("$.data.stops[0].plannedArrival", nullValue()))
                .andExpect(jsonPath("$.data.stops[2].plannedArrival", nullValue()))
                .andExpect(jsonPath("$.data.warnings", contains("MISSING_STOP_COORDINATES")));

        verify(goongMapsClient, never()).getDirections(any(), any(), anyBoolean());
        assertThat(savedOrder(trip)).isEqualTo(order);
        assertThat(savedStatus(trip)).isEqualTo("PLANNED");
        activeRoute(trip).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ROUTE_PLAN_NOT_FOUND"));
    }

    @Test
    @DisplayName("Kho đi chưa có toạ độ: vẫn 200 kèm cảnh báo thiếu toạ độ")
    void missingOriginCoordinatesStillConfirms() throws Exception {
        Fixture trip = draftTrip(2);
        jdbc.update("update trips set origin_latitude = null, origin_longitude = null where id = ?", trip.tripId());

        confirm(trip, trip.order(2, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.routeAvailable").value(false))
                .andExpect(jsonPath("$.data.warnings", contains("MISSING_STOP_COORDINATES")));

        assertThat(savedOrder(trip)).isEqualTo(trip.order(2, 1));
    }

    @Test
    @DisplayName("Dịch vụ bản đồ lỗi: vẫn 200, thứ tự vẫn lưu, tuyến cũ không còn hiệu lực, giờ đến cũ bị xoá")
    void mapFailureStillConfirmsAndDropsTheOldRoute() throws Exception {
        Fixture trip = draftTrip(3);
        confirm(trip, trip.stops()).andExpect(status().isOk()).andExpect(jsonPath("$.data.routeAvailable").value(true));
        when(goongMapsClient.getDirections(any(), any(), anyBoolean()))
                .thenThrow(new ServiceUnavailableException("Goong unavailable", new RuntimeException("timeout")));
        List<Long> order = trip.order(2, 3, 1);

        confirm(trip, order).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.orderChanged").value(true))
                .andExpect(jsonPath("$.data.routeAvailable").value(false))
                .andExpect(jsonPath("$.data.stops[0].plannedArrival", nullValue()))
                .andExpect(jsonPath("$.data.warnings", contains("ROUTE_SERVICE_UNAVAILABLE")));

        assertThat(savedOrder(trip)).isEqualTo(order);
        assertThat(activeRoutes(trip)).isZero();
        assertThat(count("select count(*) from delivery_stops where trip_id = ? and planned_arrival is not null",
                trip.tripId())).isZero();
        activeRoute(trip).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ROUTE_PLAN_NOT_FOUND"));
        detail(trip).andExpect(status().isOk()).andExpect(jsonPath("$.data.stops[*].id", contains(ids(order))));
    }

    @Test
    @DisplayName("Bản đồ trả về không có đường nào: vẫn 200 kèm ROUTE_SERVICE_UNAVAILABLE")
    void mapWithoutAnyRouteStillConfirms() throws Exception {
        Fixture trip = draftTrip(2);
        when(goongMapsClient.getDirections(any(), any(), anyBoolean())).thenReturn(directions());

        confirm(trip, trip.order(2, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.routeAvailable").value(false))
                .andExpect(jsonPath("$.data.warnings", contains("ROUTE_SERVICE_UNAVAILABLE")));
    }

    @Test
    @DisplayName("Bản đồ trả lời quá chậm: lệnh không chờ quá ngân sách, vẫn 200 kèm ROUTE_SERVICE_UNAVAILABLE")
    void slowMapDoesNotHoldTheCommand() throws Exception {
        Fixture trip = draftTrip(2);
        when(goongMapsClient.getDirections(any(), any(), anyBoolean())).thenAnswer(call -> {
            Thread.sleep(8000);
            return directions(route(LEG_METERS, LEG_SECONDS, "muộn"));
        });

        long startedAt = System.nanoTime();
        confirm(trip, trip.order(2, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routeAvailable").value(false))
                .andExpect(jsonPath("$.data.warnings", contains("ROUTE_SERVICE_UNAVAILABLE")));

        assertThat(System.nanoTime() - startedAt).isLessThan(7_000_000_000L);
        assertThat(savedOrder(trip)).isEqualTo(trip.order(2, 1));
        assertThat(activeRoutes(trip)).isZero();
    }

    // ---------- cùng với tối ưu tuyến ----------

    @Test
    @DisplayName("Duyệt tuyến xong rồi tự sắp lại: thứ tự cuối là thứ tự tự sắp, giờ đến tính lại, xếp hàng cũ lỗi thời")
    void manualOrderAfterAnApprovedRouteWins() throws Exception {
        Fixture trip = draftTrip(3);
        RouteOptimizationRunResponse run = optimizeRoute(trip);
        approveRoute(trip, run.getPlans().get(0).getId()).andExpect(status().isOk());
        assertThat(savedStatus(trip)).isEqualTo("PLANNED");
        List<Long> approvedOrder = savedOrder(trip);
        Long loadPlan = freshApprovedLoadPlan(trip);
        List<Long> manual = new ArrayList<>(approvedOrder);
        Collections.reverse(manual);

        confirm(trip, manual).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(true))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(true))
                .andExpect(jsonPath("$.data.routeAvailable").value(true))
                .andExpect(jsonPath("$.data.stops[*].plannedArrival",
                        contains("2099-10-03T08:10:00", "2099-10-03T08:35:00", "2099-10-03T09:00:00")));

        assertThat(savedOrder(trip)).isEqualTo(manual);
        assertThat(loadPlanStale(loadPlan)).isTrue();
        assertThat(activeRoutes(trip)).isEqualTo(1);
        assertThat(activeRouteStops(trip)).isEqualTo(manual);
        assertThat(count("select count(*) from route_plans where trip_id = ? and is_approved", trip.tripId())).isZero();
    }

    @Test
    @DisplayName("Duyệt tuyến xong rồi chốt đúng thứ tự đó: giữ tuyến đã duyệt và phương án xếp hàng, không hỏi lại bản đồ")
    void confirmingTheApprovedRouteKeepsIt() throws Exception {
        Fixture trip = draftTrip(3);
        Long route = optimizeRoute(trip).getPlans().get(0).getId();
        approveRoute(trip, route).andExpect(status().isOk());
        Long loadPlan = freshApprovedLoadPlan(trip);
        clearInvocations(goongMapsClient);

        confirm(trip, savedOrder(trip)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false))
                .andExpect(jsonPath("$.data.routeAvailable").value(true))
                .andExpect(jsonPath("$.data.stops[*].plannedArrival",
                        contains("2099-10-03T08:10:00", "2099-10-03T08:35:00", "2099-10-03T09:00:00")))
                .andExpect(jsonPath("$.data.warnings", empty()));

        verifyNoInteractions(goongMapsClient);
        assertThat(loadPlanStale(loadPlan)).isFalse();
        assertThat(count("select count(*) from route_plans where id = ? and is_active and is_approved", route)).isEqualTo(1);
    }

    @Test
    @DisplayName("Đề xuất A · B · C có từ trước lúc chốt tay, duyệt sau đó: đổi thứ tự theo đề xuất, xếp hàng lỗi thời")
    void approvingAnOlderCandidateAfterAManualConfirm() throws Exception {
        Fixture trip = draftTrip(3);
        RouteOptimizationRunResponse run = optimizeRoute(trip);
        List<Long> manual = new ArrayList<>(orderOf(run));
        Collections.reverse(manual);
        confirm(trip, manual).andExpect(status().isOk());
        assertThat(savedOrder(trip)).isEqualTo(manual);
        Long loadPlan = freshApprovedLoadPlan(trip);

        approveRoute(trip, run.getPlans().get(0).getId()).andExpect(status().isOk());

        assertThat(savedOrder(trip)).isEqualTo(orderOf(run));
        assertThat(loadPlanStale(loadPlan)).isTrue();
        assertThat(activeRoutes(trip)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select id from route_plans where trip_id = ? and is_active", Long.class,
                trip.tripId())).isEqualTo(run.getPlans().get(0).getId());
        assertThat(savedStatus(trip)).isEqualTo("PLANNED");
    }

    // ---------- từ chối ----------

    @Test
    @DisplayName("Danh sách rỗng, thiếu, trùng, lạ, của chuyến khác hay không có: 400 STOP_ORDER_INVALID, không đổi gì")
    void invalidStopListsAreRefused() throws Exception {
        Fixture trip = draftTrip(3);
        Fixture other = draftTrip(1);
        Long first = trip.stops().get(0);
        Long second = trip.stops().get(1);
        Long third = trip.stops().get(2);
        Map<String, String> bodies = new LinkedHashMap<>();
        bodies.put("không có trường stopIds", "{}");
        bodies.put("stopIds null", "{\"stopIds\":null}");
        bodies.put("rỗng", "{\"stopIds\":[]}");
        bodies.put("thiếu một điểm", body(List.of(first, second)));
        bodies.put("trùng một điểm", body(List.of(first, second, second)));
        bodies.put("thừa một điểm trùng", body(List.of(first, second, third, third)));
        bodies.put("mã lạ", body(List.of(first, second, 987_654_321L)));
        bodies.put("điểm của chuyến khác", body(List.of(first, second, other.stops().get(0))));
        bodies.put("phần tử null", "{\"stopIds\":[" + first + "," + second + ",null]}");
        bodies.put("không có thân", "");

        for (Map.Entry<String, String> entry : bodies.entrySet()) {
            try {
                confirm(trip.dispatcher(), "DISPATCHER", trip.tripId(), entry.getValue())
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.success").value(false))
                        .andExpect(jsonPath("$.code").value("STOP_ORDER_INVALID"));
            } catch (AssertionError failure) {
                throw new AssertionError("Trường hợp " + entry.getKey() + ": " + failure.getMessage(), failure);
            }
        }
        assertThat(savedOrder(trip)).isEqualTo(trip.stops());
        assertThat(savedStatus(trip)).isEqualTo("DRAFT");
        verify(goongMapsClient, never()).getDirections(any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("Chuyến chưa có điểm giao nào: 400 STOP_ORDER_INVALID, vẫn là bản nháp")
    void tripWithoutStopsIsRefused() throws Exception {
        Fixture trip = draftTrip(0);

        confirm(trip, List.of()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("STOP_ORDER_INVALID"));

        assertThat(savedStatus(trip)).isEqualTo("DRAFT");
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"DRAFT", "PLANNED"}, mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("Chuyến không còn DRAFT hay PLANNED: 409 TRIP_NOT_EDITABLE, không đổi gì")
    void tripPastPlanningIsRefused(TripStatus tripStatus) throws Exception {
        Fixture trip = trip(tripStatus, 2);
        Long loadPlan = freshApprovedLoadPlan(trip);

        confirm(trip, trip.order(2, 1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_NOT_EDITABLE"));

        assertThat(savedOrder(trip)).isEqualTo(trip.stops());
        assertThat(savedStatus(trip)).isEqualTo(tripStatus.name());
        assertThat(loadPlanStale(loadPlan)).isFalse();
    }

    @Test
    @DisplayName("Không có chuyến hoặc chuyến của công ty khác: 404 TRIP_NOT_FOUND")
    void unknownOrForeignTripIsNotFound() throws Exception {
        Fixture trip = draftTrip(2);
        Fixture other = draftTrip(2);

        confirm(trip.dispatcher(), "DISPATCHER", 987_654_321L, body(trip.stops()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TRIP_NOT_FOUND"));
        confirm(trip.dispatcher(), "DISPATCHER", other.tripId(), body(other.order(2, 1)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TRIP_NOT_FOUND"));

        assertThat(savedOrder(other)).isEqualTo(other.stops());
        assertThat(savedStatus(other)).isEqualTo("DRAFT");
    }

    @ParameterizedTest
    @EnumSource(value = UserRole.class, names = {"MANAGER", "DRIVER", "WAREHOUSE_WORKER", "ADMIN"})
    @DisplayName("Vai trò khác điều phối viên: 403 như tối ưu tuyến, không đổi gì")
    void otherRolesAreForbidden(UserRole role) throws Exception {
        Fixture trip = draftTrip(2);
        String user = addUser(trip, role);

        confirm(user, role.name(), trip.tripId(), body(trip.order(2, 1))).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/trips/{id}/optimize-route", trip.tripId()).with(as(user, role.name())))
                .andExpect(status().isForbidden());

        assertThat(savedOrder(trip)).isEqualTo(trip.stops());
        assertThat(savedStatus(trip)).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("Chưa đăng nhập: 401")
    void anonymousIsUnauthorized() throws Exception {
        Fixture trip = draftTrip(2);

        mockMvc.perform(post("/api/trips/{id}/confirm-stop-order", trip.tripId())
                        .contentType(MediaType.APPLICATION_JSON).content(body(trip.order(2, 1))))
                .andExpect(status().isUnauthorized());

        assertThat(savedOrder(trip)).isEqualTo(trip.stops());
    }

    // ---------- tiện ích ----------

    private static Object[] ids(List<Long> ids) {
        return ids.stream().map(Long::intValue).toArray();
    }

    private static List<Long> orderOf(RouteOptimizationRunResponse run) {
        return run.getPlans().get(0).getOrderedStops();
    }

    private int auditRows(Fixture trip) {
        return count("select count(*) from audit_logs where entity_name = 'Trip' and entity_id = ?",
                String.valueOf(trip.tripId()));
    }
}
