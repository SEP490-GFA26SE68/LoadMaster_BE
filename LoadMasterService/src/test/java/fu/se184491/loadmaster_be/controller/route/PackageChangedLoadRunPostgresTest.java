package fu.se184491.loadmaster_be.controller.route;

import fu.se184491.loadmaster_be.constant.monitoring.TripExceptionType;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.monitoring.TripException;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kiện hoặc loại kiện của chuyến đổi, hay chuyến bị huỷ, trong lúc đang tối ưu xếp hàng: lần chạy đó dừng, trả lại credit, kết quả về
 * muộn không ghi được. Điều bộ tối ưu không đọc (tên, ghi chú, mức ưu tiên…) thì lần chạy và phương án giữ nguyên.
 */
class PackageChangedLoadRunPostgresTest extends StopOrderPostgresTestBase {

    private static final String CODE = "TRIP_INPUT_CHANGED";

    // ---------- sửa một kiện ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void resizingAPackageOfARequirementEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.DRAFT);
        Long packageId = packageOfAnAssignedRequirement(fixture);
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, kind);
        int balance = balance(fixture);

        editPackage(fixture, packageId, cargo("900", "100", "")).andExpect(status().isOk());

        assertRunEnded(fixture, run, kind, CODE);
        assertThat(balance(fixture)).isEqualTo(balance + 2);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
        assertThat(loadPlanStale(plan)).isTrue();
        optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isAccepted());
    }

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void resizingAPackageOfAnOrderEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, kind);
        int balance = balance(fixture);

        editPackage(fixture, packageId, cargo("900", "100", inOrder(packageId))).andExpect(status().isOk());

        assertRunEnded(fixture, run, kind, CODE);
        assertThat(balance(fixture)).isEqualTo(balance + 2);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
        assertThat(loadPlanStale(plan)).isTrue();
        optimizeLoading(fixture, UUID.randomUUID().toString()).andExpect(status().isAccepted());
    }

    @Test
    void reweighingAPackageEndsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackage(fixture, packageId, cargo("1000", "100.5", inOrder(packageId))).andExpect(status().isOk());

        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"orientation\":\"LWH\"", "\"uprightOnly\":true", "\"fragilityLevel\":4", "\"stackable\":false", "\"maxTopLoadKg\":50"})
    void changingAPackingRuleEndsTheRun(String rule) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackage(fixture, packageId, cargo("1000", "100", inOrder(packageId) + "," + rule)).andExpect(status().isOk());

        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
        assertThat(loadPlanStale(plan)).isTrue();
    }

    /** Gửi lại đúng số đang có (viết kiểu khác), đổi tên, ghi chú, điểm đến, mức ưu tiên: cách xếp không đổi. */
    @Test
    void editingWhatTheOptimizerDoesNotReadKeepsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        String rules = inOrder(packageId) + ",\"stackable\":true,\"maxTopLoadKg\":50";
        editPackage(fixture, packageId, cargo("1000", "100", rules)).andExpect(status().isOk());
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackage(fixture, packageId, cargo("1000.0", "100.00", rules)).andExpect(status().isOk());
        editPackage(fixture, packageId, cargo("1000", "100", inOrder(packageId) + ",\"maxTopLoadKg\":50.0,"
                + "\"packageName\":\"Tủ lạnh\",\"note\":\"Giao buổi sáng\",\"priority\":3,\"mustLoad\":true,"
                + "\"maxLayers\":2,\"minSupportRatio\":0.8,\"topLoadCapacityKgM2\":200,\"packingGroup\":\"A\""))
                .andExpect(status().isOk());

        assertRunKept(run, Unfinished.V2_RUNNING);
        assertThat(loadPlanStale(plan)).isFalse();
    }

    /** Kiện chưa có hồ sơ xếp: form gửi các công tắc ở đúng nghĩa mặc định thì cách xếp không đổi. */
    @Test
    void sendingTheDefaultRulesOfAPackageWithoutAProfileKeepsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        editPackage(fixture, packageId, cargo("1000", "100", inOrder(packageId))).andExpect(status().isOk());
        jdbc.update("delete from cargo_package_packing_profiles where package_id = ?", packageId);
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackage(fixture, packageId, cargo("1000", "100", inOrder(packageId) + ",\"packageName\":\"Tủ lạnh\","
                + "\"stackable\":true,\"uprightOnly\":false,\"fragilityLevel\":0")).andExpect(status().isOk());

        assertRunKept(run, Unfinished.V2_RUNNING);
        assertThat(loadPlanStale(plan)).isFalse();
    }

    @Test
    void editingAPackageOutsideTheTripKeepsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long loose = packageOf(pendingRequirement(fixture));
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackage(fixture, loose, cargo("900", "80", "")).andExpect(status().isOk());

        assertRunKept(run, Unfinished.V2_RUNNING);
        assertThat(loadPlanStale(plan)).isFalse();
    }

    // ---------- kiện vào, rời đơn hàng của chuyến ----------

    @Test
    void movingAPackageToAnotherTripEndsBothRuns() throws Exception {
        Fixture first = tripWithCargo(TripStatus.PLANNED);
        Fixture second = secondTrip(first);
        Long packageId = packageAt(first, 0);
        String target = inOrder(packageAt(second, 0));
        String firstRun = unfinishedRun(first, Unfinished.V2_RUNNING);
        String secondRun = unfinishedRun(second, Unfinished.V2_RUNNING);

        editPackage(first, packageId, cargo("1000", "100", target)).andExpect(status().isOk());

        assertRunEnded(first, firstRun, Unfinished.V2_RUNNING, CODE);
        assertRunEnded(second, secondRun, Unfinished.V2_RUNNING, CODE);
    }

    @Test
    void takingAPackageOutOfItsOrderEndsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackage(fixture, packageAt(fixture, 0), cargo("1000", "100", "")).andExpect(status().isOk());

        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    @Test
    void deletingAPackageEndsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        mockMvc.perform(delete("/api/packages/{id}", packageId).with(as(fixture.dispatcher(), "DISPATCHER")))
                .andExpect(status().is2xxSuccessful());

        assertThat(count("select count(*) from packages where id = ?", packageId)).isZero();
        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
        assertThat(finishAsOptimizeService(run, Unfinished.V2_RUNNING)).isZero();
    }

    // ---------- sửa cả nhóm cùng mã nguồn ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void editingASourceGroupEndsTheRunsOfEveryTripHoldingIt(Unfinished kind) throws Exception {
        Fixture first = tripWithCargo(TripStatus.PLANNED);
        Fixture second = secondTrip(first);
        String source = sourceGroup(packageAt(first, 0), packageAt(second, 0));
        Long firstPlan = freshLoadPlan(first, false);
        Long secondPlan = freshLoadPlan(second, false);
        String firstRun = unfinishedRun(first, kind);
        String secondRun = unfinishedRun(second, kind);
        int balance = balance(first);

        editSourceGroup(first, source.toLowerCase(Locale.ROOT), cargo("900", "100", "")).andExpect(status().isOk());

        assertRunEnded(first, firstRun, kind, CODE);
        assertRunEnded(second, secondRun, kind, CODE);
        assertThat(balance(first)).isEqualTo(balance + 4);
        assertThat(finishAsOptimizeService(firstRun, kind)).isZero();
        assertThat(finishAsOptimizeService(secondRun, kind)).isZero();
        assertThat(loadPlanStale(firstPlan)).isTrue();
        assertThat(loadPlanStale(secondPlan)).isTrue();
    }

    /** Kiện của chuyến thứ hai đã có sẵn số mới: chỉ chuyến có kiện thật sự đổi bị dừng. */
    @Test
    void editingASourceGroupKeepsTheRunOfATripWhosePackageDidNotChange() throws Exception {
        Fixture first = tripWithCargo(TripStatus.PLANNED);
        Fixture second = secondTrip(first);
        String source = sourceGroup(packageAt(first, 0), packageAt(second, 0));
        jdbc.update("update packages set actual_length = 900 where id = ?", packageAt(second, 0));
        Long secondPlan = freshLoadPlan(second, false);
        String firstRun = unfinishedRun(first, Unfinished.V2_RUNNING);
        String secondRun = unfinishedRun(second, Unfinished.V2_RUNNING);

        editSourceGroup(first, source, cargo("900", "100", "")).andExpect(status().isOk());

        assertRunEnded(first, firstRun, Unfinished.V2_RUNNING, CODE);
        assertRunKept(secondRun, Unfinished.V2_RUNNING);
        assertThat(loadPlanStale(secondPlan)).isFalse();
    }

    // ---------- loại kiện ----------

    @Test
    void givingAPackageAnotherTypeEndsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        Long type = typeOfPackage(fixture, packageAt(fixture, 1));
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackage(fixture, packageId, cargo("1000", "100", inOrder(packageId) + ",\"packageTypeId\":" + type))
                .andExpect(status().isOk());

        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void resizingAPackageTypeEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long type = typeOfPackage(fixture, packageAt(fixture, 0));
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, kind);

        editPackageType(fixture, type, "Thùng lớn", 900, "").andExpect(status().isOk());

        assertRunEnded(fixture, run, kind, CODE);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
        assertThat(loadPlanStale(plan)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"rotationAllowed\":false", "\"allowRotateX\":false", "\"allowRotateY\":false", "\"allowRotateZ\":false",
            "\"isFragile\":true", "\"maxStackingWeightKg\":40"})
    void changingARuleOfAPackageTypeEndsTheRun(String rule) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long type = typeOfPackage(fixture, packageAt(fixture, 0));
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackageType(fixture, type, "Thùng lớn", 1000, "," + rule).andExpect(status().isOk());

        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    @Test
    void renamingAPackageTypeKeepsTheRun() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long type = typeOfPackage(fixture, packageAt(fixture, 0));
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);

        editPackageType(fixture, type, "Tên khác", 1000, ",\"topLoadCapacityKgM2\":300,\"minSupportRatio\":0.8")
                .andExpect(status().isOk());

        assertRunKept(run, Unfinished.V2_RUNNING);
        assertThat(loadPlanStale(plan)).isFalse();
    }

    // ---------- huỷ chuyến ----------

    @ParameterizedTest
    @EnumSource(Unfinished.class)
    void cancellingATripEndsTheRun(Unfinished kind) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long plan = freshLoadPlan(fixture, false);
        String run = unfinishedRun(fixture, kind);
        int balance = balance(fixture);

        cancel(fixture).andExpect(status().isOk());

        assertThat(savedStatus(fixture)).isEqualTo("CANCELLED");
        assertRunEnded(fixture, run, kind, CODE);
        assertThat(balance(fixture)).isEqualTo(balance + 2);
        assertThat(finishAsOptimizeService(run, kind)).isZero();
        // Phương án đã có là lịch sử của chuyến: huỷ không cho thành lỗi thời.
        assertThat(loadPlanStale(plan)).isFalse();
    }

    /** Lần chạy nhận lúc chuyến còn chờ xếp vẫn dừng khi chuyến bị huỷ ở trạng thái khác. */
    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"DRAFT", "LOADING", "IN_TRANSIT"})
    void cancellingATripInAnotherStatusEndsTheRun(TripStatus status) throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        jdbc.update("update trips set status = ? where id = ?", status.name(), fixture.tripId());
        if (status == TripStatus.IN_TRANSIT) {
            reportException(fixture);
        }

        cancel(fixture).andExpect(status().isOk());

        assertThat(savedStatus(fixture)).isEqualTo("CANCELLED");
        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
        assertThat(finishAsOptimizeService(run, Unfinished.V2_RUNNING)).isZero();
    }

    // ---------- đồng thời ----------

    @Test
    void editingAPackageWaitsForTheTrip() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        String body = cargo("900", "100", inOrder(packageId));
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        inTransaction(() -> {
            jdbc.queryForObject("select id from trips where id = ? for no key update", Long.class, fixture.tripId());
            editing.set(elsewhere(() -> editPackage(fixture, packageId, body).andReturn().getResponse()));
            waitUntilBlocked(1);
            // Chuyến khoá trước kiện: lệnh đang chờ chuyến thì chưa giữ kiện nào.
            return jdbc.queryForObject("select id from packages where id = ? for update nowait", Long.class, packageId);
        });

        assertThat(answer(editing).getStatus()).isEqualTo(HttpStatus.OK.value());
        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    /** Hai người cùng sửa một loại kiện: người sau so với số người trước vừa ghi, không so với số đã đọc từ trước đó. */
    @Test
    void editingAPackageTypeComparesWithTheLatestSize() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long type = typeOfPackage(fixture, packageAt(fixture, 0));
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        inTransaction(() -> {
            jdbc.update("update package_types set length = 900 where id = ?", type);
            editing.set(elsewhere(() -> editPackageType(fixture, type, "Thùng lớn", 1000, "").andReturn().getResponse()));
            waitUntilBlocked(1);
            return null;
        });

        assertThat(answer(editing).getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(jdbc.queryForObject("select length from package_types where id = ?", Integer.class, type)).isEqualTo(1000);
        assertRunEnded(fixture, run, Unfinished.V2_RUNNING, CODE);
    }

    /** Kết quả đang được ghi đúng lúc sửa kiện: lệnh sửa chờ ghi xong rồi cho phương án vừa ghi thành lỗi thời. */
    @Test
    void aResultSavedWhileAPackageIsEditedIsStale() throws Exception {
        Fixture fixture = tripWithCargo(TripStatus.PLANNED);
        Long packageId = packageAt(fixture, 0);
        String body = cargo("900", "100", inOrder(packageId));
        String run = unfinishedRun(fixture, Unfinished.V2_RUNNING);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        Long planId = inTransaction(() -> {
            jdbc.queryForObject("select id from optimization_jobs where job_uuid = ? for update", Long.class, run);
            editing.set(elsewhere(() -> editPackage(fixture, packageId, body).andReturn().getResponse()));
            waitUntilBlocked(1);
            Long saved = savePlan(fixture, run);
            assertThat(finishAsOptimizeService(run, Unfinished.V2_RUNNING)).isEqualTo(1);
            return saved;
        });

        assertThat(answer(editing).getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(runStatus(run)).isEqualTo("COMPLETED");
        assertThat(refundedUsages(run)).isZero();
        assertThat(loadPlanStale(planId)).isTrue();
    }

    /** Trong lúc lệnh sửa chờ, kiện sang chuyến khác — chuyến chưa bị khoá: từ chối, không ghi gì, người dùng thử lại. */
    @Test
    void editingAPackageThatJustMovedToAnotherTripIsRefused() throws Exception {
        Fixture first = tripWithCargo(TripStatus.PLANNED);
        Fixture second = secondTrip(first);
        Long packageId = packageAt(first, 0);
        Long target = orderOf(packageAt(second, 0));
        String body = cargo("900", "100", inOrder(packageId));
        String firstRun = unfinishedRun(first, Unfinished.V2_RUNNING);
        String secondRun = unfinishedRun(second, Unfinished.V2_RUNNING);
        AtomicReference<CompletableFuture<MockHttpServletResponse>> editing = new AtomicReference<>();

        inTransaction(() -> {
            jdbc.queryForObject("select id from packages where id = ? for update", Long.class, packageId);
            editing.set(elsewhere(() -> editPackage(first, packageId, body).andReturn().getResponse()));
            waitUntilBlocked(1);
            jdbc.update("update packages set order_id = ? where id = ?", target, packageId);
            return null;
        });

        MockHttpServletResponse refused = answer(editing);
        assertThat(refused.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(refused.getContentAsString()).contains("REQUEST_IN_PROGRESS");
        assertThat(jdbc.queryForObject("select actual_length from packages where id = ?", BigDecimal.class, packageId))
                .isEqualByComparingTo("1000");
        assertThat(orderOf(packageId)).isEqualTo(target);
        assertRunKept(firstRun, Unfinished.V2_RUNNING);
        assertRunKept(secondRun, Unfinished.V2_RUNNING);
    }

    // ---------- dữ liệu ----------

    /** Đưa một yêu cầu giao một kiện vào chuyến Nháp rồi chốt lại thứ tự điểm để chuyến tối ưu được; trả mã kiện. */
    private Long packageOfAnAssignedRequirement(Fixture fixture) throws Exception {
        Long requirement = pendingRequirement(fixture);
        assignRequirement(fixture, requirement).andExpect(status().is2xxSuccessful());
        confirm(fixture, savedOrder(fixture)).andExpect(status().isOk());
        return packageOf(requirement);
    }

    private Long packageOf(Long requirement) {
        return jdbc.queryForObject("select package_id from delivery_requirement_packages where delivery_requirement_id = ?",
                Long.class, requirement);
    }

    /** Kiện (theo đường đơn hàng) của điểm giao thứ {@code index}. */
    private Long packageAt(Fixture fixture, int index) {
        return jdbc.queryForObject("select p.id from packages p join orders o on o.id = p.order_id where o.delivery_stop_id = ?",
                Long.class, fixture.stops().get(index));
    }

    private Long orderOf(Long packageId) {
        return jdbc.queryForObject("select order_id from packages where id = ?", Long.class, packageId);
    }

    /** Lệnh sửa không gửi đơn hàng là gỡ kiện khỏi đơn, nên phải gửi lại đúng đơn đang có. */
    private String inOrder(Long packageId) {
        return ",\"orderId\":" + orderOf(packageId);
    }

    /** Chuyến thứ hai cùng công ty, cùng xe, hai điểm giao mỗi điểm một kiện. */
    private Fixture secondTrip(Fixture fixture) {
        Fixture other = trip(TripStatus.PLANNED, 2);
        addPackages(other);
        jdbc.update("update trips set company_id = ?, vehicle_id = ? where id = ?", fixture.companyId(), fixture.vehicleId(),
                other.tripId());
        jdbc.update("update packages set company_id = ? where company_id = ?", fixture.companyId(), other.companyId());
        jdbc.update("update orders set company_id = ? where company_id = ?", fixture.companyId(), other.companyId());
        return new Fixture(fixture.companyId(), fixture.dispatcherId(), fixture.dispatcher(), fixture.vehicleId(),
                other.tripId(), other.stops());
    }

    private String sourceGroup(Long... packageIds) {
        String source = "BOX-" + UUID.randomUUID();
        for (Long packageId : packageIds) {
            jdbc.update("update packages set source_package_code = ? where id = ?", source, packageId);
        }
        return source;
    }

    /** Gắn cho kiện một loại kiện mới 1000 × 1000 × 1000, xoay được mọi chiều; trả mã loại kiện. */
    private Long typeOfPackage(Fixture fixture, Long packageId) {
        Long typeId = inTransaction(() -> {
            PackageType type = PackageType.builder().company(entityManager.find(Company.class, fixture.companyId()))
                    .name("Thùng lớn").length(1000).width(1000).height(1000).weightKg(new BigDecimal("100")).build();
            entityManager.persist(type);
            return type.getId();
        });
        jdbc.update("update packages set package_type_id = ? where id = ?", typeId, packageId);
        return typeId;
    }

    /** Sự cố chưa xử lý: điều kiện để huỷ chuyến đang vận chuyển. */
    private void reportException(Fixture fixture) {
        inTransaction(() -> {
            entityManager.persist(TripException.builder().trip(entityManager.find(Trip.class, fixture.tripId()))
                    .type(TripExceptionType.VEHICLE_BREAKDOWN).description("Xe hỏng").build());
            return null;
        });
    }

    // ---------- lệnh gọi ----------

    /** Thân yêu cầu sửa kiện: rộng, cao giữ 1000; {@code more} là các trường thêm, bắt đầu bằng dấu phẩy. */
    private static String cargo(String length, String weight, String more) {
        return "{\"actualLength\":" + length + ",\"actualWidth\":1000,\"actualHeight\":1000,\"actualWeightKg\":" + weight
                + ",\"quantity\":1,\"handlingClass\":\"STANDARD\",\"destination\":\"Kho Biên Hoà\"" + more + "}";
    }

    private ResultActions editPackage(Fixture fixture, Long packageId, String body) throws Exception {
        return mockMvc.perform(put("/api/packages/{id}", packageId).with(as(fixture.dispatcher(), "DISPATCHER"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions editSourceGroup(Fixture fixture, String source, String body) throws Exception {
        return mockMvc.perform(put("/api/packages/source-group").queryParam("sourcePackageCode", source)
                .with(as(fixture.dispatcher(), "DISPATCHER")).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions editPackageType(Fixture fixture, Long typeId, String name, int length, String more) throws Exception {
        return mockMvc.perform(put("/api/package-types/{id}", typeId)
                .with(jwt().jwt(token -> token.subject(fixture.dispatcher())).authorities(() -> "PACKAGE_TYPE_MANAGE"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"length\":" + length
                        + ",\"width\":1000,\"height\":1000,\"weightKg\":100" + more + "}"));
    }

    private ResultActions cancel(Fixture fixture) throws Exception {
        return mockMvc.perform(post("/api/trips/{trip}/cancel", fixture.tripId()).with(as(fixture.dispatcher(), "DISPATCHER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Khách dời ngày\"}"));
    }

    private void assertRunKept(String run, Unfinished kind) {
        assertThat(runStatus(run)).isEqualTo(kind.status);
        assertThat(refundedUsages(run)).isZero();
        assertThat(finishAsOptimizeService(run, kind)).isEqualTo(1);
    }

    private static MockHttpServletResponse answer(AtomicReference<CompletableFuture<MockHttpServletResponse>> call)
            throws Exception {
        return call.get().get(30, TimeUnit.SECONDS);
    }
}
