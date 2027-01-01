package fu.se184491.loadmaster_be.controller.route;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.MediaType;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Chốt thứ tự mà giữ nguyên thứ tự cũ: phương án xếp hàng chỉ còn hiệu lực khi vẫn đúng xe, đúng hàng, đúng điểm giao của
 * chuyến. Phương án thiếu kiện không bao giờ duyệt được, còn phương án đúng thì không bị bỏ oan.
 */
class ConfirmStopOrderPlanMatchPostgresTest extends StopOrderPostgresTestBase {

    // ---------- hàng đổi trong lúc lần chạy còn dở ----------

    @Test
    void aPlanFinishedWithoutTheAddedCargoIsStaleAndRefused() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        addRequirement(fixture);
        String run = unfinishedRunOfDraft(fixture, Unfinished.OLD_RUNNING);
        Long plan = finishWithPlan(fixture, run, Unfinished.OLD_RUNNING);
        assertThat(loadPlanStale(plan)).isFalse();

        confirm(fixture, savedOrder(fixture)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(true));

        assertThat(loadPlanStale(plan)).isTrue();
        approveLoadPlan(fixture, plan).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PLAN_STALE"));
    }

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void confirmingADraftEndsTheUnfinishedRunEvenWhenTheOrderStays(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        addRequirement(fixture);
        String run = unfinishedRunOfDraft(fixture, kind);

        confirm(fixture, savedOrder(fixture)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false));

        assertRunEnded(fixture, run, kind);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
    }

    @Test
    void approvingARouteOfADraftEndsTheUnfinishedRunEvenWhenTheOrderStays() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        addRequirement(fixture);
        String run = unfinishedRunOfDraft(fixture, Unfinished.V2_RUNNING);
        Long route = optimizeRoute(fixture).getPlans().getFirst().getId();
        keepSavedOrder(fixture, route);

        approveRoute(fixture, route).andExpect(status().isOk());

        assertRunEnded(fixture, run, Unfinished.V2_RUNNING);
    }

    @Test
    void aPlannedTripKeepsTheRunAndItsPlan() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false));

        assertThat(runStatus(run)).isEqualTo("RUNNING");
        Long plan = finishWithPlan(fixture, run, Unfinished.V2_RUNNING);
        approveLoadPlan(fixture, plan).andExpect(status().isOk());
    }

    // ---------- phương án vẫn đúng ----------

    @Test
    void changingOnlyTheDepartureKeepsThePlan() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long plan = finishWithPlan(fixture, unfinishedRun(fixture, Unfinished.OLD_RUNNING), Unfinished.OLD_RUNNING);
        Long depot = jdbc.queryForObject("insert into company_warehouses (company_id, region, warehouse_name, address, "
                        + "latitude, longitude, is_default, is_active, created_at) "
                        + "values (?, 'I', 'Kho Linh Trung', 'Thủ Đức', 10.85, 106.77, true, true, now()) returning id",
                Long.class, fixture.companyId());
        jdbc.update("update trips set origin_warehouse_id = ? where id = ?", depot, fixture.tripId());
        vehicleStandsAt(fixture, depot);
        mockMvc.perform(patch("/api/trips/{id}", fixture.tripId()).with(as(fixture.dispatcher(), "DISPATCHER"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"departureTime\":\"" + DEPARTURE.plusHours(2) + ":00\"}")).andExpect(status().isOk());
        assertThat(savedStatus(fixture)).isEqualTo("DRAFT");

        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false));

        assertThat(loadPlanStale(plan)).isFalse();
        approveLoadPlan(fixture, plan).andExpect(status().isOk());
    }

    @Test
    void cargoLeftOffTheTruckStillBelongsToThePlan() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long plan = freshLoadPlan(fixture, false);
        leaveLastPackageOff(plan);
        // Bản chỉnh tay không chép danh sách kiện chưa xếp của phương án nguồn.
        Long edited = editedCopyOf(plan);

        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false));

        assertThat(loadPlanStale(plan)).isFalse();
        assertThat(loadPlanStale(edited)).isFalse();
    }

    // ---------- phương án lệch ----------

    @Test
    void onlyThePlansThatNoLongerMatchBecomeStale() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long matching = freshLoadPlan(fixture, true);
        Long missingCargo = freshLoadPlan(fixture, false);
        jdbc.update("delete from package_placements where id = (select max(id) from package_placements "
                + "where load_plan_id = ?)", missingCargo);

        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(true));

        assertThat(loadPlanStale(missingCargo)).isTrue();
        assertThat(loadPlanStale(matching)).isFalse();
        assertThat(count("select count(*) from load_plans where id = ? and is_approved", matching)).isEqualTo(1);

        // Lần sau không còn phương án nào để đánh dấu.
        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(false));
    }

    @Test
    void cargoThatLeftTheTripMakesThePlanStale() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long plan = freshLoadPlan(fixture, false);
        jdbc.update("update packages set order_id = null where id = (select max(package_id) from package_placements "
                + "where load_plan_id = ?)", plan);

        assertMarkedStale(fixture, plan);
    }

    @Test
    void aPlanOfAnotherVehicleIsStale() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long plan = finishWithPlan(fixture, unfinishedRun(fixture, Unfinished.OLD_RUNNING), Unfinished.OLD_RUNNING);
        jdbc.update("update optimization_jobs set vehicle_id = ? where trip_id = ?",
                trip(TripStatus.DRAFT, 1).vehicleId(), fixture.tripId());

        assertMarkedStale(fixture, plan);
    }

    @Test
    void aPackagePlannedForAnotherStopMakesThePlanStale() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long plan = freshLoadPlan(fixture, false);
        jdbc.update("update package_placements set stop_zone_id = null where load_plan_id = ? and step_sequence = 2", plan);
        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk());
        // Phương án cũ không lưu điểm giao của kiện thì chỉ so xe và kiện.
        assertThat(loadPlanStale(plan)).isFalse();

        jdbc.update("update package_placements set stop_zone_id = ? where load_plan_id = ? and step_sequence = 1",
                fixture.stops().get(2), plan);

        assertMarkedStale(fixture, plan);
    }

    // ---------- dựng dữ liệu ----------

    /**
     * Lần chạy còn dở của chuyến đã về Nháp. Đổi hàng nay tự kết thúc lần chạy, nên trường hợp này chỉ còn ở dữ liệu có từ trước:
     * dựng bằng cách đưa chuyến về Đã lập kế hoạch đúng lúc nhận việc.
     */
    private String unfinishedRunOfDraft(Fixture fixture, Unfinished kind) throws Exception {
        jdbc.update("update trips set status = 'PLANNED' where id = ?", fixture.tripId());
        String run = unfinishedRun(fixture, kind);
        jdbc.update("update trips set status = 'DRAFT' where id = ?", fixture.tripId());
        return run;
    }

    private void assertMarkedStale(Fixture fixture, Long plan) throws Exception {
        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false))
                .andExpect(jsonPath("$.data.loadPlansMarkedStale").value(true));
        assertThat(loadPlanStale(plan)).isTrue();
    }

    private Long finishWithPlan(Fixture fixture, String run, Unfinished kind) {
        return inTransaction(() -> {
            Long plan = savePlan(fixture, run);
            assertThat(finishAsOptimizeService(run, kind)).isEqualTo(1);
            return plan;
        });
    }

    private void leaveLastPackageOff(Long plan) {
        jdbc.update("insert into unplaced_packages (load_plan_id, package_id, rejection_reason) select load_plan_id, "
                + "package_id, 'OUT_OF_SPACE' from package_placements where load_plan_id = ? and step_sequence = 3", plan);
        jdbc.update("delete from package_placements where load_plan_id = ? and step_sequence = 3", plan);
    }

    private Long editedCopyOf(Long plan) {
        Long copy = jdbc.queryForObject("insert into load_plans (job_id, plan_name, version, parent_plan_id, is_approved, "
                + "is_stale) select job_id, plan_name, 2, id, false, false from load_plans where id = ? returning id",
                Long.class, plan);
        jdbc.update("insert into package_placements (load_plan_id, package_id, stop_zone_id, pos_x, pos_y, pos_z, "
                + "packed_length, packed_width, packed_height, rotation_type, step_sequence, pinned) select ?, package_id, "
                + "stop_zone_id, pos_x, pos_y, pos_z, packed_length, packed_width, packed_height, rotation_type, "
                + "step_sequence, pinned from package_placements where load_plan_id = ?", copy, plan);
        return copy;
    }

    /** Đề xuất tuyến đi đúng thứ tự đang lưu của chuyến. */
    private void keepSavedOrder(Fixture fixture, Long route) {
        List<Long> order = savedOrder(fixture);
        jdbc.update("update route_plans set proposal_json = jsonb_set(proposal_json::jsonb, '{orderedStops}', ?::jsonb)::json where id = ?",
                order.toString(), route);
    }
}
