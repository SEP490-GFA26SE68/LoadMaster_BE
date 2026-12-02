package fu.se184491.loadmaster_be.service.assistant.tool.data;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolResults;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolScope;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phương án tuyến A · B · C của lần chạy mới nhất, đọc qua đúng hàm của API danh sách tuyến trên H2 với hai công ty thật:
 * chỉ chuyến của công ty người hỏi, đổi mét ra km và giây ra phút, không lộ mã số nội bộ (mã lần chạy, mã tuyến, mã chuyến).
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:assistant-tools;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
class RouteOptionsToolTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private EntityManager entityManager;
    @Autowired private RouteOptionsTool tool;

    @MockitoBean private JwtDecoder jwtDecoder;

    private Company longBinh;
    private Company phuongNam;
    private User dispatcher;
    private Trip twoRuns;
    private Trip manualOnly;
    private Trip noPlans;
    private Trip otherCompanyTrip;
    private int version;

    @BeforeEach
    void seed() {
        ToolFixtures data = new ToolFixtures(entityManager);
        longBinh = data.company("ROT-LB", "Vận tải Long Bình");
        phuongNam = data.company("ROT-PN", "Vận tải Phương Nam");
        dispatcher = data.user(longBinh, "rot-dispatcher", UserRole.DISPATCHER, "Lê Thu Trang");
        User otherDispatcher = data.user(phuongNam, "rot-dispatcher-pn", UserRole.DISPATCHER, "Võ Hải Đăng");
        Vehicle truck = data.vehicle(longBinh, "51C-777.77");
        Vehicle otherTruck = data.vehicle(phuongNam, "65C-888.88");
        LocalDateTime morning = LocalDateTime.of(2026, 11, 30, 7, 0);
        twoRuns = data.trip(longBinh, truck, dispatcher, null, "TRIP-ROT-1", "Biên Hoà — Thủ Đức", TripStatus.PLANNED,
                morning);
        manualOnly = data.trip(longBinh, truck, dispatcher, null, "TRIP-ROT-2", "Tuyến tay", TripStatus.DRAFT, morning);
        noPlans = data.trip(longBinh, truck, dispatcher, null, "TRIP-ROT-3", "Chưa tối ưu", TripStatus.DRAFT, morning);
        otherCompanyTrip = data.trip(phuongNam, otherTruck, otherDispatcher, null, "TRIP-ROT-PN", "Cần Thơ — Sóc Trăng",
                TripStatus.DRAFT, morning);

        // Lần chạy cũ: bản B đã duyệt
        plan(twoRuns, "run-old", "A", "SHORTEST", 9_000, 3_000, List.of(), false);
        plan(twoRuns, "run-old", "B", "AVOID_CONGESTION", 9_500, 3_300, List.of(), true);
        plan(twoRuns, "run-old", "C", "DEADLINE_FIRST", 9_900, 3_600, List.of(), false);
        // Lần chạy mới nhất, lưu lệch thứ tự để kiểm sắp theo nhãn
        plan(twoRuns, "run-new", "C", "DEADLINE_FIRST", 14_000, 6_000, null, false);
        plan(twoRuns, "run-new", "A", "SHORTEST", 12_345, 5_430, List.of(11, 12), false);
        plan(twoRuns, "run-new", "B", "AVOID_CONGESTION", 13_001, 5_820, List.of(), false);
        // Bản chỉnh tay sau cùng (không thuộc lần chạy nào) không được tính là lần chạy
        plan(twoRuns, null, null, null, 15_000, 7_000, null, false);

        plan(manualOnly, null, null, null, 8_000, 2_000, null, false);
        plan(otherCompanyTrip, "run-pn", "A", "SHORTEST", 77_000, 9_000, List.of(), false);
        entityManager.flush();
        ToolFixtures.signIn(dispatcher.getKeycloakId());
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private void plan(Trip trip, String runId, String label, String objective, int meters, int seconds,
                      List<Integer> late, boolean approved) {
        RoutePlan plan = RoutePlan.builder().trip(trip).planVersion(++version).totalDistanceMeters(meters)
                .totalDurationSeconds(seconds).isActive(runId == null).runId(runId).candidateLabel(label)
                .objective(objective).approved(approved)
                .proposalJson(late == null ? null : Map.of("orderedStops", List.of(1, 2), "deadlineMissedStops", late))
                .build();
        entityManager.persist(plan);
    }

    /** Như {@link #plan} nhưng đặt thẳng số phiên bản: dữ liệu cũ hay nhập tay có thể không theo thứ tự lưu. */
    private void planWithVersion(Trip trip, int planVersion, String runId, String label, String objective, int meters,
                                 int seconds, boolean approved) {
        entityManager.persist(RoutePlan.builder().trip(trip).planVersion(planVersion).totalDistanceMeters(meters)
                .totalDurationSeconds(seconds).isActive(false).runId(runId).candidateLabel(label).objective(objective)
                .approved(approved).proposalJson(Map.of("orderedStops", List.of(1, 2), "deadlineMissedStops", List.of()))
                .build());
    }

    private static ToolContext context(String currentTripCode) {
        return new ToolContext(Map.of(AssistantTurn.CONTEXT_KEY,
                new AssistantTurn(ToolScope.of(UserRole.DISPATCHER).withCards(), "vi", null, false, null, List.of(), null,
                        currentTripCode, null)));
    }

    private JsonNode read(String tripCode, String currentTripCode) {
        return JSON.readTree(ToolResults.json(tool.getRouteOptions(tripCode, context(currentTripCode))));
    }

    @Test
    void onlyDispatchersAndManagersGetIt() {
        assertThat(tool.roles()).containsExactlyInAnyOrder(UserRole.DISPATCHER, UserRole.MANAGER);
        assertThat(tool.needsCards()).isFalse();
    }

    @Test
    void latestRunGivesAThenBThenCWithKmMinutesAndLateStops() {
        JsonNode result = read("TRIP-ROT-1", null);

        JsonNode options = result.get("options");
        assertThat(options).extracting(option -> option.get("option").asString()).containsExactly("A", "B", "C");
        assertThat(options).extracting(option -> option.get("objective").asString())
                .containsExactly("SHORTEST", "AVOID_CONGESTION", "DEADLINE_FIRST");
        // 12.345 m → 12,3 km; 5.430 s → 90,5 phút làm tròn 91 (Math.round); 13.001 m → 13,0; 5.820 s → 97; 14.000 m → 14,0; 6.000 s → 100
        assertThat(options).extracting(option -> option.get("distanceKm").asDouble()).containsExactly(12.3, 13.0, 14.0);
        assertThat(options).extracting(option -> option.get("durationMinutes").asInt()).containsExactly(91, 97, 100);
        assertThat(options.get(0).get("lateStops").asInt()).isEqualTo(2);
        assertThat(options.get(1).get("lateStops").asInt()).isZero();
        assertThat(options.get(2).has("lateStops")).as("không biết số điểm trễ thì vắng, không phải 0").isFalse();
        assertThat(options).allSatisfy(option -> assertThat(option.get("approved").asBoolean()).isFalse());
        assertThat(result.has("status")).isFalse();
    }

    @Test
    void anApprovedPlanOfAnEarlierRunIsFlaggedSoNobodySaysNothingIsApproved() {
        JsonNode result = read("TRIP-ROT-1", null);

        assertThat(result.get("earlierRunApproved").asBoolean()).isTrue();
        assertThat(result.get("options")).allSatisfy(option -> assertThat(option.get("approved").asBoolean()).isFalse());
    }

    @Test
    void anApprovedPlanInTheLatestRunIsShownOnItsOptionAndRaisesNoFlag() {
        plan(noPlans, "run-1", "A", "SHORTEST", 5_000, 1_200, List.of(), false);
        plan(noPlans, "run-1", "B", "AVOID_CONGESTION", 5_100, 1_260, List.of(), true);
        entityManager.flush();

        JsonNode result = read("TRIP-ROT-3", null);

        assertThat(result.get("options")).extracting(option -> option.get("approved").asBoolean())
                .containsExactly(false, true);
        assertThat(result.has("earlierRunApproved")).isFalse();
    }

    /** Lần chạy mới nhất là lần lưu sau cùng (mã bản ghi lớn nhất), không phải lần có số phiên bản lớn nhất. */
    @Test
    void latestRunIsTheOneSavedLastEvenWhenAnOlderRunHasLargerPlanVersions() {
        planWithVersion(noPlans, 101, "run-older", "A", "SHORTEST", 9_000, 3_000, false);
        planWithVersion(noPlans, 102, "run-older", "B", "AVOID_CONGESTION", 9_500, 3_300, true);
        planWithVersion(noPlans, 103, "run-older", "C", "DEADLINE_FIRST", 9_900, 3_600, false);
        planWithVersion(noPlans, 1, "run-saved-last", "A", "SHORTEST", 5_000, 1_200, false);
        planWithVersion(noPlans, 2, "run-saved-last", "B", "AVOID_CONGESTION", 5_100, 1_260, false);
        planWithVersion(noPlans, 3, "run-saved-last", "C", "DEADLINE_FIRST", 5_200, 1_320, false);
        entityManager.flush();

        JsonNode result = read("TRIP-ROT-3", null);

        assertThat(result.get("options")).extracting(option -> option.get("distanceKm").asDouble())
                .containsExactly(5.0, 5.1, 5.2);
        assertThat(result.get("earlierRunApproved").asBoolean()).as("bản đã duyệt nằm ở lần chạy cũ hơn").isTrue();
    }

    /** Hàng chục bản chỉnh tay lưu sau lần chạy không đẩy lần chạy ra khỏi tầm nhìn. */
    @Test
    void manyManualPlansSavedAfterTheLatestRunDoNotHideIt() {
        plan(noPlans, "run-1", "A", "SHORTEST", 5_000, 1_200, List.of(), false);
        plan(noPlans, "run-1", "B", "AVOID_CONGESTION", 5_100, 1_260, List.of(), false);
        plan(noPlans, "run-1", "C", "DEADLINE_FIRST", 5_200, 1_320, List.of(), false);
        for (int i = 0; i < 60; i++) {
            plan(noPlans, null, null, null, 6_000 + i, 1_500, null, false);
        }
        entityManager.flush();

        JsonNode result = read("TRIP-ROT-3", null);

        assertThat(result.has("status")).isFalse();
        assertThat(result.get("options")).extracting(option -> option.get("option").asString())
                .containsExactly("A", "B", "C");
    }

    /** Bản đã duyệt của lần chạy trước vẫn được báo dù hàng chục bản chỉnh tay nằm giữa nó và lần chạy mới nhất. */
    @Test
    void anEarlierApprovedPlanIsStillFlaggedBehindManyManualPlans() {
        plan(noPlans, "run-old", "A", "SHORTEST", 4_000, 1_000, List.of(), false);
        plan(noPlans, "run-old", "B", "AVOID_CONGESTION", 4_100, 1_060, List.of(), true);
        for (int i = 0; i < 60; i++) {
            plan(noPlans, null, null, null, 6_000 + i, 1_500, null, false);
        }
        plan(noPlans, "run-new", "A", "SHORTEST", 5_000, 1_200, List.of(), false);
        plan(noPlans, "run-new", "B", "AVOID_CONGESTION", 5_100, 1_260, List.of(), false);
        entityManager.flush();

        JsonNode result = read("TRIP-ROT-3", null);

        assertThat(result.get("options")).extracting(option -> option.get("distanceKm").asDouble())
                .containsExactly(5.0, 5.1);
        assertThat(result.get("earlierRunApproved").asBoolean()).isTrue();
    }

    @Test
    void aTripWithNoOptimizationRunIsNoneNotAnError() {
        assertThat(ToolResults.json(tool.getRouteOptions("TRIP-ROT-3", context(null)))).isEqualTo("{\"status\":\"NONE\"}");
        // Chỉ có tuyến tạo tay (không có lần chạy): vẫn là NONE
        assertThat(ToolResults.json(tool.getRouteOptions("TRIP-ROT-2", context(null)))).isEqualTo("{\"status\":\"NONE\"}");
    }

    @Test
    void blankTripCodeMeansTheTripBeingViewed() {
        for (String blank : new String[]{null, "", "  "}) {
            JsonNode result = read(blank, "TRIP-ROT-1");

            assertThat(result.get("options")).as("'%s'", blank).hasSize(3);
        }
        // Mã nói ra thắng chuyến đang xem
        assertThat(ToolResults.json(tool.getRouteOptions("TRIP-ROT-3", context("TRIP-ROT-1"))))
                .isEqualTo("{\"status\":\"NONE\"}");
    }

    @Test
    void noTripAtAllIsTripNotFound() {
        assertThatThrownBy(() -> tool.getRouteOptions(null, context(null)))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TRIP_NOT_FOUND));
        assertThatThrownBy(() -> tool.getRouteOptions("TRIP-KHONG-CO", context(null)))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TRIP_NOT_FOUND));
    }

    @Test
    void aTripOfAnotherCompanyIsNotFoundWhetherNamedOrCurrent() {
        assertThatThrownBy(() -> tool.getRouteOptions("TRIP-ROT-PN", context(null)))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TRIP_NOT_FOUND));
        assertThatThrownBy(() -> tool.getRouteOptions(null, context("TRIP-ROT-PN")))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TRIP_NOT_FOUND));
        // Người của công ty kia thấy chuyến của họ, và chỉ số của họ
        ToolFixtures.signIn("rot-dispatcher-pn");
        JsonNode result = read("TRIP-ROT-PN", null);
        assertThat(result.get("options")).hasSize(1);
        assertThat(result.get("options").get(0).get("distanceKm").asDouble()).isEqualTo(77.0);
    }

    @Test
    void theResultCarriesNoInternalIdsOrRunCodes() {
        String json = ToolResults.json(tool.getRouteOptions("TRIP-ROT-1", context(null)));

        assertThat(json).doesNotContain("run-new").doesNotContain("run-old").doesNotContain("runId")
                .doesNotContain("\"id\"").doesNotContain("tripId").doesNotContain("planVersion")
                .doesNotContain("orderedStops").doesNotContain("createdAt").doesNotContain("isActive");
    }
}
