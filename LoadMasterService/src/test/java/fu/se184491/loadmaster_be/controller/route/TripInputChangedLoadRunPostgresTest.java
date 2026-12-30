package fu.se184491.loadmaster_be.controller.route;

import fu.se184491.loadmaster_be.constant.cargo.PackageFlag;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.service.optimization.OptimizationLifecycleReconciler;
import fu.se184491.loadmaster_be.service.optimization.OptimizationLifecycleScheduler;
import fu.se184491.loadmaster_be.service.warehouse.LoadingReplanService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Hàng hoặc xe của chuyến đổi trong lúc đang tối ưu xếp hàng: lần chạy đó dừng, trả lại credit, kết quả về muộn không ghi được;
 * điều không ảnh hưởng tới cách xếp thì lần chạy vẫn tiếp tục.
 */
class TripInputChangedLoadRunPostgresTest extends StopOrderPostgresTestBase {

    private static final String CODE = "TRIP_INPUT_CHANGED";

    @Autowired
    LoadingReplanService loadingReplanService;

    @Autowired
    OptimizationLifecycleReconciler lifecycleReconciler;

    // ---------- đổi xe của chuyến ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void changingTheVehicleEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripAtAWarehouse();
        Long next = vehicle(fixture, vehicleType(fixture, 7000));
        String run = unfinishedRun(fixture, kind);
        int balance = balance(fixture);

        editTrip(fixture, "{\"vehicleId\":" + next + "}").andExpect(status().isOk());

        assertRunEnded(fixture, run, kind, CODE);
        assertThat(balance(fixture)).isEqualTo(balance + 2);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
        optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isAccepted());
    }

    /** Gửi lại đúng xe đang dùng, đổi tên, đổi giờ: cách xếp không đổi nên lần chạy vẫn tiếp tục. */
    @Test
    void editingOtherTripFieldsKeepsTheRun() throws Exception {
        Fixture fixture = tripAtAWarehouse();
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editTrip(fixture, "{\"tripName\":\"Tuyến miền Đông\",\"departureTime\":\"2099-10-04T09:00:00\",\"vehicleId\":"
                + fixture.vehicleId() + "}").andExpect(status().isOk());

        assertRunKept(run, Unfinished.V2_RUNNING);
    }

    // ---------- thêm, gỡ yêu cầu giao ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void addingARequirementEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long requirement = pendingRequirement(fixture);
        String run = unfinishedRun(fixture, kind);

        assignRequirement(fixture, requirement).andExpect(status().is2xxSuccessful());

        assertRunEnded(fixture, run, kind, CODE);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
        confirm(fixture, savedOrder(fixture)).andExpect(status().isOk());
        optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isAccepted());
    }

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void removingARequirementEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.DRAFT);
        Long requirement = pendingRequirement(fixture);
        assignRequirement(fixture, requirement).andExpect(status().is2xxSuccessful());
        confirm(fixture, savedOrder(fixture)).andExpect(status().isOk());
        String run = unfinishedRun(fixture, kind);

        mockMvc.perform(delete("/api/trips/{trip}/delivery-requirements/{requirement}", fixture.tripId(), requirement)
                .with(as(fixture.dispatcher(), "DISPATCHER"))).andExpect(status().is2xxSuccessful());

        assertRunEnded(fixture, run, kind, CODE);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
    }

    /** Kết quả đang được ghi đúng lúc thêm yêu cầu: lệnh thêm chờ ghi xong rồi cho phương án vừa ghi thành lỗi thời. */
    @Test
    void aResultSavedWhileARequirementIsAddedIsStale() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long requirement = pendingRequirement(fixture);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> adding = new AtomicReference<>();

        Long planId = inTransaction(() -> {
            jdbc.queryForObject("select id from optimization_jobs where job_uuid = ? for update", Long.class, run);
            adding.set(elsewhere(() -> assignRequirement(fixture, requirement).andReturn().getResponse()));
            waitUntilBlocked(1);
            Long saved = savePlan(fixture, run);
            assertThat(finishAsOptimizeService(run, Unfinished.V2_RUNNING)).isEqualTo(1);
            return saved;
        });

        assertThat(answer(adding).getStatus()).isLessThan(300);
        assertThat(runStatus(run)).isEqualTo("COMPLETED");
        assertThat(refundedUsages(run)).isZero();
        assertThat(loadPlanStale(planId)).isTrue();
    }

    // ---------- sửa xe, loại xe ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void changingTheTypeOfAVehicleEndsTheRunsOfItsTrips(Unfinished kind) throws Exception {
        Fixture first = tripWithCargo(TripStatus.PLANNED);
        Fixture second = tripOfTheSameVehicle(first);
        Long nextType = vehicleType(first, 7000);
        String firstRun = unfinishedRun(first, kind);
        String secondRun = unfinishedRun(second, kind);
        int balance = balance(first);

        editVehicle(first, "Xe mới", nextType).andExpect(status().isOk());

        assertRunEnded(first, firstRun, kind, CODE);
        assertRunEnded(second, secondRun, kind, CODE);
        assertThat(balance(first)).isEqualTo(balance + 4);
        assertThat(finishAsOptimizeService(firstRun, kind)).isZero();
        optimizeLoading(first, UUID.randomUUID().toString()).andExpect(status().isAccepted());
    }

    @Test
    void renamingAVehicleKeepsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editVehicle(fixture, "Tên khác", typeOf(fixture)).andExpect(status().isOk());

        assertRunKept(run, Unfinished.V2_RUNNING);
    }

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void changingTheSizeOfAVehicleTypeEndsTheRuns(Unfinished kind) throws Exception {
        Fixture first = tripWithCargo(TripStatus.PLANNED);
        Fixture second = tripOfTheSameVehicle(first);
        String firstRun = unfinishedRun(first, kind);
        String secondRun = unfinishedRun(second, kind);

        editVehicleType(first, "Xe", 5000).andExpect(status().isOk());

        assertRunEnded(first, firstRun, kind, CODE);
        assertRunEnded(second, secondRun, kind, CODE);
        assertThat(finishAsOptimizeService(firstRun, kind)).isZero();
        optimizeLoading(first, UUID.randomUUID().toString()).andExpect(status().isAccepted());
    }

    @Test
    void renamingAVehicleTypeKeepsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editVehicleType(fixture, "Tên khác", 6000).andExpect(status().isOk());

        assertRunKept(run, Unfinished.V2_RUNNING);
    }

    // ---------- kho đưa chuyến về lập kế hoạch ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void returningToPlanningEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long approved = freshApprovedLoadPlan(fixture);
        String run = unfinishedRun(fixture, kind);
        jdbc.update("update trips set status = 'LOADING' where id = ?", fixture.tripId());

        inTransaction(() -> {
            jdbc.queryForObject("select id from trips where id = ? for no key update", Long.class, fixture.tripId());
            LoadingExecution execution = LoadingExecution.builder().loadPlan(entityManager.find(LoadPlan.class, approved))
                    .status(LoadingExecutionStatus.IN_PROGRESS).startedAt(LocalDateTime.now()).build();
            entityManager.persist(execution);
            loadingReplanService.returnToPlanning(entityManager.find(Trip.class, fixture.tripId()), execution, null,
                    PackageFlag.DAMAGED, entityManager.find(User.class, fixture.dispatcherId()));
            return null;
        });

        assertThat(savedStatus(fixture)).isEqualTo("PLANNED");
        assertRunEnded(fixture, run, kind, CODE);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
        assertThat(loadPlanStale(approved)).isTrue();
        optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isAccepted());
    }

    // ---------- chuyến không còn chờ xếp ----------

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"LOADING", "IN_TRANSIT", "DELIVERED", "CANCELLED"})
    void aTripPastPlanningIsNotAcceptedForLoadOptimization(TripStatus status) throws Exception {
        Fixture fixture = tripWithCargo(status);

        optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("TRIP_LOCKED"));

        assertThat(count("select count(*) from optimization_jobs where trip_id = ?", fixture.tripId())).isZero();
        assertThat(usages(fixture)).isZero();
        verify(optimizationClient, never()).createJob(any());
    }

    /** Bấm lại đúng mã đã nhận lúc chuyến còn chờ xếp: trả lại lần chạy đó, không từ chối, không trừ thêm. */
    @Test
    void resendingAnAcceptedKeyAfterLoadingStartedReturnsTheSameRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String key = UUID.randomUUID().toString();
        String run = runId(optimizeLoading(fixture, key).andExpect(status().isAccepted()).andReturn().getResponse());
        jdbc.update("update trips set status = 'LOADING' where id = ?", fixture.tripId());
        clearInvocations(optimizationClient);

        optimizeLoading(fixture, key).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.job_id").value(run));

        assertThat(usages(fixture)).isEqualTo(1);
    }

    // ---------- cùng lúc ----------

    /** Sửa loại xe đứng sau lần nhận chạy đang dở của chuyến, nên không bỏ sót lần chạy vừa nhận. */
    @Test
    void aRunAcceptedJustBeforeAVehicleTypeChangeIsEnded() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        jdbc.update("update optimization_jobs set status = 'COMPLETED' where job_uuid = ?", run);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        inTransaction(() -> {
            holdTrip(fixture);
            editing.set(elsewhere(() -> editVehicleType(fixture, "Xe", 5000).andReturn().getResponse()));
            waitUntilBlocked(1);
            // Chuyến → xe là thứ tự khoá của mọi lệnh sửa chuyến: người đang giữ chuyến phải khoá được xe ngay.
            lockVehicleNow(fixture.vehicleId());
            return jdbc.update("update optimization_jobs set status = 'RUNNING' where job_uuid = ?", run);
        });

        assertThat(answer(editing).getStatus()).isEqualTo(HttpStatus.OK.value());
        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    /** Đổi loại của xe lấy khoá chuyến trước khoá xe, như lệnh sửa chuyến: hai lệnh cùng lúc không khoá chéo. */
    @Test
    void changingTheTypeOfAVehicleWaitsForTheTripBeforeHoldingTheVehicle() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long nextType = vehicleType(fixture, 7000);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        vehicleRowsAreReallyLocked();
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        inTransaction(() -> {
            holdTrip(fixture);
            editing.set(elsewhere(() -> editVehicle(fixture, "Xe", nextType).andReturn().getResponse()));
            waitUntilBlocked(1);
            lockVehicleNow(fixture.vehicleId());
            return null;
        });

        assertThat(answer(editing).getStatus()).isEqualTo(HttpStatus.OK.value());
        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    /** Chuyến khác vừa nhận xe này trong lúc lệnh sửa chờ khoá xe: từ chối để người dùng thử lại, không lưu nửa vời. */
    @Test
    void aTripTakingTheVehicleMeanwhileRejectsTheVehicleChange() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Fixture late = tripOfAnotherVehicle(fixture);
        Long before = typeOf(fixture);
        Long nextType = vehicleType(fixture, 7000);
        vehicleRowsAreReallyLocked();
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        inTransaction(() -> {
            lockVehicleNow(fixture.vehicleId());
            editing.set(elsewhere(() -> editVehicle(fixture, "Xe", nextType).andReturn().getResponse()));
            waitUntilBlocked(1);
            return jdbc.update("update trips set vehicle_id = ? where id = ?", fixture.vehicleId(), late.tripId());
        });

        assertThat(answer(editing).getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(answer(editing).getContentAsString()).contains("REQUEST_IN_PROGRESS");
        assertThat(typeOf(fixture)).isEqualTo(before);
    }

    @Test
    void aTripTakingTheVehicleMeanwhileRejectsTheTypeChange() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Fixture late = tripOfAnotherVehicle(fixture);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        inTransaction(() -> {
            lockVehicleNow(fixture.vehicleId());
            editing.set(elsewhere(() -> editVehicleType(fixture, "Xe", 5000).andReturn().getResponse()));
            waitUntilBlocked(1);
            return jdbc.update("update trips set vehicle_id = ? where id = ?", fixture.vehicleId(), late.tripId());
        });

        assertThat(answer(editing).getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(answer(editing).getContentAsString()).contains("REQUEST_IN_PROGRESS");
        assertThat(count("select inner_length from vehicle_types where id = ?", typeOf(fixture))).isEqualTo(6000);
    }

    /** Đổi xe và nhận lần chạy cùng lúc, nhiều vòng: không khoá chéo, không lần chạy nào của xe cũ còn sống, credit khớp. */
    @Test
    void changingTheVehicleAndStartingARunTogetherNeverDeadlock() throws Exception {
        Fixture fixture = tripAtAWarehouse();
        Long[] vehicles = {fixture.vehicleId(), vehicle(fixture, vehicleType(fixture, 7000))};
        vehicleRowsAreReallyLocked();

        for (int round = 1; round <= 8; round++) {
            Long next = vehicles[round % 2];
            CompletableFuture<MockHttpServletResponse> starting =
                    elsewhere(() -> optimizeLoading(fixture, UUID.randomUUID().toString()).andReturn().getResponse());
            CompletableFuture<MockHttpServletResponse> editing =
                    elsewhere(() -> editTrip(fixture, "{\"vehicleId\":" + next + "}").andReturn().getResponse());

            assertThat(starting.get(30, TimeUnit.SECONDS).getStatus()).isEqualTo(HttpStatus.ACCEPTED.value());
            assertThat(editing.get(30, TimeUnit.SECONDS).getStatus()).isEqualTo(HttpStatus.OK.value());
            assertThat(count("select count(*) from optimization_jobs where trip_id = ? and status in ('PENDING', 'RUNNING') "
                    + "and vehicle_id <> ?", fixture.tripId(), next)).isZero();
        }

        int refunded = count("select count(*) from credit_transactions t join credit_accounts a on a.id = t.credit_account_id "
                + "where a.company_id = ? and t.type = 'USAGE' and t.refunded", fixture.companyId());
        assertThat(balance(fixture)).isEqualTo(100 - 2 * (8 - refunded));
    }

    // ---------- hoàn bù ----------

    /** Lần chạy đã dừng mà credit chưa về (máy chủ tắt giữa chừng): bộ quét định kỳ trả lại, quét lại không trả thêm. */
    @Test
    void theLifecycleSweepRefundsAnEndedRunExactlyOnce() throws Exception {
        Fixture fixture = tripAtAWarehouse();
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        int balance = balance(fixture);
        jdbc.update("update optimization_jobs set status = 'FAILED', failure_code = ?, execution_generation = 2 "
                + "where job_uuid = ?", CODE, run);
        OptimizationLifecycleScheduler sweep = new OptimizationLifecycleScheduler(jdbc, lifecycleReconciler);

        sweep.reconcile();
        assertThat(refundedUsages(run)).isEqualTo(1);
        assertThat(balance(fixture)).isEqualTo(balance + 2);

        sweep.reconcile();
        assertThat(balance(fixture)).isEqualTo(balance + 2);
    }

    // ---------- dữ liệu và lời gọi ----------

    private void assertRunKept(String run, Unfinished kind) {
        assertThat(runStatus(run)).isEqualTo(kind.status);
        assertThat(refundedUsages(run)).isZero();
        assertThat(finishAsOptimizeService(run, kind)).isEqualTo(1);
    }

    private static MockHttpServletResponse answer(AtomicReference<CompletableFuture<MockHttpServletResponse>> call)
            throws Exception {
        return call.get().get(30, TimeUnit.SECONDS);
    }

    /** Chuyến Đã lập kế hoạch có hàng, xuất phát từ một kho; mọi xe của công ty đang đứng ở kho đó. */
    private Fixture tripAtAWarehouse() {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long depot = inTransaction(() -> {
            CompanyWarehouse warehouse = CompanyWarehouse.builder()
                    .company(entityManager.getReference(Company.class, fixture.companyId())).warehouseName("Kho Thủ Đức")
                    .address("Thủ Đức").region(Region.I).isDefault(false).isActive(true).build();
            entityManager.persist(warehouse);
            entityManager.find(Trip.class, fixture.tripId()).setOriginWarehouse(warehouse);
            return warehouse.getId();
        });
        vehicleStandsAt(fixture, depot);
        return fixture;
    }

    /** Chuyến thứ hai của cùng công ty, dùng cùng xe. */
    private Fixture tripOfTheSameVehicle(Fixture fixture) {
        return secondTrip(fixture, fixture.vehicleId());
    }

    private Fixture tripOfAnotherVehicle(Fixture fixture) {
        return secondTrip(fixture, vehicle(fixture, vehicleType(fixture, 6000)));
    }

    /** Chuyến dựng sẵn được chuyển sang công ty và xe của {@code fixture}. */
    private Fixture secondTrip(Fixture fixture, Long vehicleId) {
        Fixture other = trip(TripStatus.PLANNED, 2);
        addPackages(other);
        jdbc.update("update trips set company_id = ?, vehicle_id = ? where id = ?", fixture.companyId(), vehicleId,
                other.tripId());
        jdbc.update("update packages set company_id = ? where company_id = ?", fixture.companyId(), other.companyId());
        jdbc.update("update orders set company_id = ? where company_id = ?", fixture.companyId(), other.companyId());
        return new Fixture(fixture.companyId(), fixture.dispatcherId(), fixture.dispatcher(), vehicleId, other.tripId(),
                other.stops());
    }

    private Long vehicleType(Fixture fixture, int innerLength) {
        return inTransaction(() -> {
            VehicleType type = VehicleType.builder().company(entityManager.getReference(Company.class, fixture.companyId()))
                    .name("Loại " + innerLength).innerLength(innerLength).innerWidth(2400).innerHeight(2400)
                    .maxPayloadKg(new BigDecimal("10000")).build();
            entityManager.persist(type);
            return type.getId();
        });
    }

    private Long vehicle(Fixture fixture, Long typeId) {
        return inTransaction(() -> {
            Vehicle vehicle = Vehicle.builder().company(entityManager.getReference(Company.class, fixture.companyId()))
                    .vehicleType(entityManager.getReference(VehicleType.class, typeId)).name("Xe khác")
                    .licensePlate("51D-" + UUID.randomUUID().toString().substring(0, 8)).region(Region.I).build();
            entityManager.persist(vehicle);
            return vehicle.getId();
        });
    }

    private Long typeOf(Fixture fixture) {
        return jdbc.queryForObject("select vehicle_type_id from vehicles where id = ?", Long.class, fixture.vehicleId());
    }

    private void holdTrip(Fixture fixture) {
        jdbc.queryForObject("select id from trips where id = ? for no key update", Long.class, fixture.tripId());
    }

    private void lockVehicleNow(Long vehicleId) {
        jdbc.queryForObject("select id from vehicles where id = ? for update nowait", Long.class, vehicleId);
    }

    /** Kho hiện diện xe là bản giả: cho nó khoá dòng xe như bản thật. */
    private void vehicleRowsAreReallyLocked() {
        doAnswer(call -> {
            jdbc.queryForObject("select id from vehicles where id = ? for update", Long.class,
                    (Long) call.getArgument(0));
            return Map.of("region", "I", "status", "AVAILABLE");
        }).when(presenceStore).lockVehicle(anyLong(), anyLong());
    }

    private ResultActions editTrip(Fixture fixture, String body) throws Exception {
        return mockMvc.perform(patch("/api/trips/{id}", fixture.tripId()).with(as(fixture.dispatcher(), "DISPATCHER"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions editVehicle(Fixture fixture, String name, Long typeId) throws Exception {
        String plate = jdbc.queryForObject("select license_plate from vehicles where id = ?", String.class,
                fixture.vehicleId());
        return mockMvc.perform(put("/api/vehicles/{id}", fixture.vehicleId())
                .with(jwt().jwt(token -> token.subject(fixture.dispatcher())).authorities(() -> "VEHICLES_UPDATE"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\",\"licensePlate\":\"" + plate
                        + "\",\"vehicleTypeId\":" + typeId + "}"));
    }

    private ResultActions editVehicleType(Fixture fixture, String name, int innerLength) throws Exception {
        return mockMvc.perform(put("/api/vehicle-types/{id}", typeOf(fixture))
                .with(jwt().jwt(token -> token.subject(fixture.dispatcher())).authorities(() -> "VEHICLE_TYPES_UPDATE"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\",\"innerLength\":" + innerLength
                        + ",\"innerWidth\":2400,\"innerHeight\":2400,\"maxPayloadKg\":10000,\"bodyStyle\":\"TRUCK_BOX\"}"));
    }
}
