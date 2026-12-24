package fu.se184491.loadmaster_be.controller.route;

import com.jayway.jsonpath.JsonPath;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.ResourceAccessException;

import java.util.List;
import java.util.UUID;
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

    /** Lần chạy chưa xong ở hai giao thức: giao thức cũ không có số thế hệ, giao thức 2 có. */
    enum Unfinished {
        OLD_PENDING("PENDING", null),
        OLD_RUNNING("RUNNING", null),
        V2_PENDING("PENDING", 0L),
        V2_RUNNING("RUNNING", 1L);

        private final String status;
        private final Long generation;

        Unfinished(String status, Long generation) {
            this.status = status;
            this.generation = generation;
        }
    }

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

    // ---------- dựng dữ liệu và đọc lại ----------

    /** Chuyến ba điểm giao, mỗi điểm một kiện, công ty đủ credit để chạy. */
    private Fixture tripWithCargo(TripStatus status) {
        Fixture fixture = trip(status, 3);
        addPackages(fixture);
        creditService.grantMonthlyCredits(fixture.companyId(), 100);
        return fixture;
    }

    /** Lần chạy đã trừ credit, bấm qua API như thật rồi đưa về dạng {@code kind}; trả mã lần chạy. */
    private String unfinishedRun(Fixture fixture, Unfinished kind) throws Exception {
        String run = runId(optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isAccepted())
                .andReturn().getResponse());
        jdbc.update("update optimization_jobs set status = ?, execution_generation = ?, "
                + "execution_started_at = case when ? = 'RUNNING' then clock_timestamp() end where job_uuid = ?",
                kind.status, kind.generation, kind.status, run);
        return run;
    }

    private static String runId(MockHttpServletResponse response) throws Exception {
        return JsonPath.read(response.getContentAsString(), "$.data.job_id");
    }

    private void assertRunEnded(Fixture fixture, String run, Unfinished kind) throws Exception {
        mockMvc.perform(get("/api/trips/optimization-jobs/{run}", run).with(as(fixture.dispatcher(), "DISPATCHER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.failureCode").value("STOP_ORDER_CHANGED"))
                .andExpect(jsonPath("$.data.creditStatus").value("REFUNDED"));
        assertThat(refundedUsages(run)).isEqualTo(1);
        // Giao thức 2: tăng số thế hệ để tiến trình đang chạy không còn là chủ của lần chạy.
        assertThat(jdbc.queryForObject("select execution_generation from optimization_jobs where job_uuid = ?", Long.class,
                run)).isEqualTo(kind.generation == null ? null : kind.generation + 1);
    }

    private String runStatus(String run) {
        return jdbc.queryForObject("select status from optimization_jobs where job_uuid = ?", String.class, run);
    }

    /** Câu kết thúc của OptimizeService: chỉ khớp khi lần chạy còn dở và (giao thức 2) đúng số thế hệ đang giữ. */
    private int finishAsOptimizeService(String run, Unfinished kind) {
        return kind.generation == null
                ? jdbc.update("update optimization_jobs set status = 'COMPLETED' where job_uuid = ? "
                        + "and execution_generation is null and status in ('PENDING', 'RUNNING')", run)
                : jdbc.update("update optimization_jobs set status = 'COMPLETED' where job_uuid = ? "
                        + "and execution_generation = ? and status = 'RUNNING'", run, kind.generation);
    }

    /** Một phương án có một kiện, vùng xếp gắn với điểm giao như OptimizeService ghi. */
    private Long savePlan(Fixture fixture, String run) {
        OptimizationJob job = entityManager.createQuery("select j from OptimizationJob j where j.jobUuid = :run",
                OptimizationJob.class).setParameter("run", run).getSingleResult();
        LoadPlan plan = LoadPlan.builder().job(job).planName("Phương án A").approved(false).version(1).build();
        entityManager.persist(plan);
        CargoPackage cargo = entityManager.createQuery("select p from CargoPackage p where p.order.deliveryStop.id = :stop",
                CargoPackage.class).setParameter("stop", fixture.stops().getFirst()).getSingleResult();
        entityManager.persist(PackagePlacement.builder().loadPlan(plan).cargoPackage(cargo)
                .stopZone(entityManager.find(DeliveryStop.class, fixture.stops().getFirst()))
                .posX(0).posY(0).posZ(0).packedLength(1000).packedWidth(1000).packedHeight(1000)
                .rotationType(0).stepSequence(1).pinned(false).build());
        entityManager.flush();
        return plan.getId();
    }

    private int balance(Fixture fixture) {
        return count("select balance from credit_accounts where company_id = ?", fixture.companyId());
    }

    private int usages(Fixture fixture) {
        return count("select count(*) from credit_transactions t join credit_accounts a on a.id = t.credit_account_id "
                + "where a.company_id = ? and t.type = 'USAGE'", fixture.companyId());
    }

    private int refundedUsages(String run) {
        return count("select count(*) from credit_transactions where reference = ? and type = 'USAGE' and refunded", run);
    }
}
