package fu.se184491.loadmaster_be.controller.route;

import com.jayway.jsonpath.JsonPath;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.ResourceAccessException;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Thứ tự điểm giao và lần tối ưu xếp hàng: chuyến đã chốt thứ tự (không cần tuyến) mới chạy được, và lần chạy đang dở lúc
 * thứ tự đổi thì dừng, trả lại credit, không bao giờ ra phương án duyệt được.
 */
class ConfirmStopOrderLoadPlanPostgresTest extends StopOrderPostgresTestBase {

    /** Vì sao chốt xong mà không có tuyến. */
    enum NoRoute { MAP_DOWN, MISSING_COORDINATES }

    // ---------- điều kiện được chạy tối ưu xếp hàng ----------

    @Test
    void draftTripIsNotAcceptedForLoadOptimization() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.DRAFT);

        optimizeLoading(fixture, "nhap").andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("PLAN_TRIP_NOT_PLANNED"));

        assertThat(count("select count(*) from optimization_jobs where trip_id = ?", fixture.tripId())).isZero();
        assertThat(usages(fixture)).isZero();
        verify(optimizationClient, never()).createJob(any());
    }

    @ParameterizedTest
    @EnumSource(NoRoute.class)
    void confirmedTripWithoutARouteIsAcceptedForLoadOptimization(NoRoute cause) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.DRAFT);
        if (cause == NoRoute.MAP_DOWN) {
            when(goongMapsClient.getDirections(any(), any(), anyBoolean())).thenThrow(new ResourceAccessException("down"));
        } else {
            jdbc.update("update delivery_stops set latitude = null, longitude = null where id = ?", fixture.stops().get(0));
        }
        confirm(fixture, fixture.order(3, 1, 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PLANNED"))
                .andExpect(jsonPath("$.data.routeAvailable").value(false));

        optimizeLoading(fixture, "khong-tuyen").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.dispatch_status").value("ACCEPTED"));

        assertThat(activeRoutes(fixture)).isZero();
        // OptimizeService đọc thứ tự dỡ hàng từ đúng cột này.
        assertThat(savedOrder(fixture)).isEqualTo(fixture.order(3, 1, 2));
        assertThat(count("select count(*) from optimization_jobs where trip_id = ? and status = 'PENDING'",
                fixture.tripId())).isEqualTo(1);
        assertThat(usages(fixture)).isEqualTo(1);
    }

    // ---------- lần chạy đang dở lúc thứ tự đổi ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void changingTheOrderEndsTheUnfinishedLoadRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, kind);
        int balance = balance(fixture);

        confirm(fixture, fixture.order(2, 3, 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(true));

        assertRunEnded(fixture, run, kind);
        assertThat(balance(fixture)).isEqualTo(balance + 2);
    }

    @ParameterizedTest
    @EnumSource(value = Unfinished.class, names = {"OLD_RUNNING", "V2_RUNNING"})
    void approvingARouteThatChangesTheOrderEndsTheUnfinishedLoadRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.DRAFT);
        RouteOptimizationRunResponse candidates = optimizeRoute(fixture);
        confirm(fixture, fixture.order(3, 1, 2)).andExpect(status().isOk());
        String run = unfinishedRun(fixture, kind);

        approveRoute(fixture, candidates.getPlans().getFirst().getId()).andExpect(status().isOk());

        assertThat(savedOrder(fixture)).isNotEqualTo(fixture.order(3, 1, 2));
        assertRunEnded(fixture, run, kind);
    }

    @ParameterizedTest
    @EnumSource(value = Unfinished.class, names = {"OLD_RUNNING", "V2_RUNNING"})
    void keepingTheOrderLeavesTheLoadRunAlone(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, kind);

        confirm(fixture, fixture.order(1, 2, 3)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderChanged").value(false));

        assertThat(runStatus(run)).isEqualTo("RUNNING");
        assertThat(refundedUsages(run)).isZero();
    }

    @Test
    void finishedLoadRunIsLeftAlone() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.OLD_RUNNING);
        jdbc.update("update optimization_jobs set status = 'COMPLETED' where job_uuid = ?", run);

        confirm(fixture, fixture.order(3, 2, 1)).andExpect(status().isOk());

        assertThat(runStatus(run)).isEqualTo("COMPLETED");
        assertThat(refundedUsages(run)).isZero();
    }

    /** OptimizeService ghi kết quả bằng câu cập nhật có điều kiện: lần chạy đã dừng thì không còn dòng nào khớp. */
    @ParameterizedTest
    @EnumSource(value = Unfinished.class, names = {"OLD_RUNNING", "V2_RUNNING"})
    void aLateResultFindsNoRunToFinish(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, kind);

        confirm(fixture, fixture.order(3, 1, 2)).andExpect(status().isOk());

        assertThat(finishAsOptimizeService(run, kind)).isZero();
        assertThat(runStatus(run)).isEqualTo("FAILED");
    }

    /** Bấm lại đúng mã cũ sau khi lần chạy đã dừng: nhận lại lần chạy đó, không trừ credit lần nữa, không gửi đi lại. */
    @Test
    void resendingTheKeyOfAnEndedRunDoesNotChargeAgain() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = runId(optimizeLoading(fixture, "bam-lai").andExpect(status().isAccepted()).andReturn().getResponse());
        confirm(fixture, fixture.order(2, 1, 3)).andExpect(status().isOk());
        int balance = balance(fixture);

        optimizeLoading(fixture, "bam-lai").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.job_id").value(run))
                .andExpect(jsonPath("$.data.dispatch_status").value("ALREADY_ACCEPTED"));

        assertThat(balance(fixture)).isEqualTo(balance);
        assertThat(usages(fixture)).isEqualTo(1);
        verify(optimizationClient, times(1)).createJob(any());
    }

    // ---------- cùng lúc ----------

    /** Kết quả đang được ghi đúng lúc thứ tự đổi: lệnh chốt chờ ghi xong rồi cho phương án vừa ghi thành lỗi thời. */
    @ParameterizedTest
    @EnumSource(value = Unfinished.class, names = {"OLD_RUNNING", "V2_RUNNING"})
    void aResultSavedWhileTheOrderChangesIsStale(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, kind);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> confirming = new AtomicReference<>();

        Long planId = inTransaction(() -> {
            if (kind.generation != null) {
                jdbc.queryForObject("select id from optimization_jobs where job_uuid = ? for update", Long.class, run);
            }
            Long saved = savePlan(fixture, run);
            confirming.set(elsewhere(() -> confirm(fixture, fixture.order(3, 1, 2)).andReturn().getResponse()));
            waitUntilBlocked(1);
            assertThat(finishAsOptimizeService(run, kind)).isEqualTo(1);
            return saved;
        });

        MockHttpServletResponse answer = confirming.get().get(30, TimeUnit.SECONDS);
        assertThat(answer.getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(JsonPath.<Boolean>read(answer.getContentAsString(), "$.data.loadPlansMarkedStale")).isTrue();
        assertThat(savedOrder(fixture)).isEqualTo(fixture.order(3, 1, 2));
        assertThat(runStatus(run)).isEqualTo("COMPLETED");
        assertThat(loadPlanStale(planId)).isTrue();
    }

    /** Lần chạy cũ xong đúng lúc lệnh chốt đang chờ: kết quả giữ nguyên và credit đã dùng không được hoàn. */
    @Test
    void aRunFinishedWhileTheConfirmationWaitsKeepsItsResultAndItsCredit() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.OLD_RUNNING);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> confirming = new AtomicReference<>();

        inTransaction(() -> {
            assertThat(finishAsOptimizeService(run, Unfinished.OLD_RUNNING)).isEqualTo(1);
            confirming.set(elsewhere(() -> confirm(fixture, fixture.order(3, 1, 2)).andReturn().getResponse()));
            waitUntilBlocked(1);
            return null;
        });

        assertThat(confirming.get().get(30, TimeUnit.SECONDS).getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(runStatus(run)).isEqualTo("COMPLETED");
        assertThat(refundedUsages(run)).isZero();
    }

    /** Giao thức 2 khoá lần chạy rồi mới ghi chỗ xếp: lệnh chốt chờ ở lần chạy, không giữ điểm giao mà chờ. */
    @Test
    void aFencedResultWrittenWhileTheConfirmationWaitsIsStale() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> confirming = new AtomicReference<>();

        Long planId = inTransaction(() -> {
            jdbc.queryForObject("select id from optimization_jobs where job_uuid = ? for update", Long.class, run);
            confirming.set(elsewhere(() -> confirm(fixture, fixture.order(3, 1, 2)).andReturn().getResponse()));
            waitUntilBlocked(1);
            Long saved = savePlan(fixture, run);
            assertThat(finishAsOptimizeService(run, Unfinished.V2_RUNNING)).isEqualTo(1);
            return saved;
        });

        assertThat(confirming.get().get(30, TimeUnit.SECONDS).getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(loadPlanStale(planId)).isTrue();
    }

    /** Lần chạy mới xếp hàng sau lệnh đang đổi thứ tự của cùng chuyến, nên lệnh đó không bỏ sót lần chạy nào. */
    @Test
    void aNewLoadRunWaitsForAnOrderChangeInProgress() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> starting = new AtomicReference<>();

        inTransaction(() -> {
            jdbc.queryForObject("select id from trips where id = ? for no key update", Long.class, fixture.tripId());
            starting.set(elsewhere(() -> optimizeLoading(fixture, "cho").andReturn().getResponse()));
            waitUntilBlocked(1);
            assertThat(count("select count(*) from optimization_jobs where trip_id = ?", fixture.tripId())).isZero();
            return null;
        });

        assertThat(starting.get().get(30, TimeUnit.SECONDS).getStatus()).isEqualTo(HttpStatus.ACCEPTED.value());
    }
}
