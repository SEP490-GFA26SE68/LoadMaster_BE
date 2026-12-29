package fu.se184491.loadmaster_be.service.warehouse;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.warehouse.DamageOutcome;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.warehouse.StagingMethod;
import fu.se184491.loadmaster_be.dto.response.warehouse.StartLoadingResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.WarehouseTaskResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.entity.warehouse.Deviation;
import fu.se184491.loadmaster_be.entity.warehouse.LoadingDamage;
import fu.se184491.loadmaster_be.entity.warehouse.PlacementConfirmation;
import fu.se184491.loadmaster_be.entity.warehouse.StagingConfirmation;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tiến độ ở danh sách việc của kho đếm bằng câu truy vấn thật (H2) và phải khớp phiên xếp mà màn chi tiết đọc.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:warehouse-task-progress;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
class WarehouseTaskProgressTest {

    @Autowired private EntityManager entityManager;
    @Autowired private WarehouseService warehouse;

    @MockitoBean private JwtDecoder jwtDecoder;
    /** Vị trí xe đọc một view chỉ có ở PostgreSQL. */
    @MockitoBean private VehiclePresenceStore presenceStore;

    private Company company;
    private User worker;
    private Vehicle vehicle;

    @BeforeEach
    void signInAsWorker() {
        company = save(Company.builder().companyCode("WTP").companyName("Vận tải Long Bình").taxCode("WTP-TAX")
                .billingEmail("wtp@loadmaster.test").status(CompanyStatus.ACTIVE).createdAt(Instant.now()).build());
        worker = save(User.builder().keycloakId("wtp-worker").company(company).email("wtp-worker@loadmaster.test")
                .fullName("Đỗ Thị Mai").userRoleType(UserRole.WAREHOUSE_WORKER).status(UserStatus.ACTIVE).build());
        VehicleType type = save(VehicleType.builder().company(company).name("Xe tải 3,5 tấn").innerLength(5200)
                .innerWidth(2000).innerHeight(2000).maxPayloadKg(new BigDecimal("3500")).build());
        vehicle = save(Vehicle.builder().company(company).vehicleType(type).name("Isuzu NQR75")
                .licensePlate("51C-123.45").build());
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                Jwt.withTokenValue("token").header("alg", "none").subject("wtp-worker").build()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listCountsTheSameStagedAndLoadedPackagesAsTheSession() {
        // Đang soạn: 2 / 4 kiện đã vào khu chờ, chưa kiện nào lên xe
        Session staging = session("STAGING", true, 4);
        staged(staging, 0, 1);
        // Đang xếp: 5 kiện đã soạn; 0 xác nhận, 1 sai lệch, 2 vừa xác nhận vừa sai lệch, 3 hỏng bỏ lại kho, 4 chưa xếp
        Session loading = session("LOADING", true, 5);
        staged(loading, 0, 1, 2, 3, 4);
        confirmed(loading, 0, 2, 3);
        deviated(loading, 1, 2);
        damaged(loading, 3);
        // Kiện của chuyến khác không được tính lẫn
        Session untouched = session("UNTOUCHED", true, 3);
        entityManager.flush();
        entityManager.clear();

        Map<String, WarehouseTaskResponse> tasks = tasks();

        assertProgress(tasks.get("STAGING"), 2, 0);
        assertProgress(tasks.get("LOADING"), 5, 3);
        assertProgress(tasks.get("UNTOUCHED"), 0, 0);
        for (Session each : List.of(staging, loading, untouched)) {
            StartLoadingResponse detail = warehouse.getSession(each.trip().getId());
            WarehouseTaskResponse task = tasks.get(each.trip().getTripCode());
            assertThat(task.getStagedPackages()).isEqualTo(detail.getStagedCount());
            assertThat(task.getLoadedPackages()).isEqualTo(detail.getConfirmedCount() + detail.getDeviationCount());
            assertThat(task.getTotalPackages()).isEqualTo(detail.getTotalPackages());
        }
    }

    @Test
    void sessionWithoutStagingStepReadsAsFullyStaged() {
        Session session = session("NO-STAGING", false, 3);
        confirmed(session, 0);
        entityManager.flush();
        entityManager.clear();

        assertProgress(tasks().get("NO-STAGING"), 3, 1);
        assertThat(warehouse.getSession(session.trip().getId()).getStagingComplete()).isTrue();
    }

    @Test
    void tripWithoutASessionHasItsNameButNoProgress() {
        Trip trip = trip("PLANNED", TripStatus.PLANNED);
        plan(trip, 2);
        entityManager.flush();
        entityManager.clear();

        WarehouseTaskResponse task = tasks().get("PLANNED");

        assertThat(task.getTripName()).isEqualTo("Chuyến PLANNED");
        assertThat(task.getTotalPackages()).isEqualTo(2);
        assertThat(task.getStagedPackages()).isNull();
        assertThat(task.getLoadedPackages()).isNull();
    }

    private static void assertProgress(WarehouseTaskResponse task, int staged, int loaded) {
        assertThat(task.getStagedPackages()).as("đã soạn của %s", task.getTripCode()).isEqualTo(staged);
        assertThat(task.getLoadedPackages()).as("đã xếp của %s", task.getTripCode()).isEqualTo(loaded);
    }

    private Map<String, WarehouseTaskResponse> tasks() {
        return warehouse.getTasks(null, null, true).stream()
                .collect(Collectors.toMap(WarehouseTaskResponse::getTripCode, Function.identity()));
    }

    private record Session(Trip trip, List<PackagePlacement> placements) {
    }

    private Session session(String code, boolean stagingRequired, int packages) {
        Trip trip = trip(code, TripStatus.LOADING);
        List<PackagePlacement> placements = plan(trip, packages);
        save(LoadingExecution.builder().loadPlan(placements.getFirst().getLoadPlan()).worker(worker)
                .status(LoadingExecutionStatus.IN_PROGRESS).startedAt(LocalDateTime.now()).totalDeviations(0)
                .stagingRequired(stagingRequired).build());
        return new Session(trip, placements);
    }

    private Trip trip(String code, TripStatus status) {
        return save(Trip.builder().company(company).vehicle(vehicle).createdByDispatcher(worker).tripCode(code)
                .tripName("Chuyến " + code).status(status).departureTime(LocalDateTime.of(2026, 12, 29, 8, 0)).build());
    }

    private List<PackagePlacement> plan(Trip trip, int packages) {
        OptimizationJob job = save(OptimizationJob.builder().trip(trip).jobUuid("job-" + trip.getTripCode()).build());
        LoadPlan plan = save(LoadPlan.builder().job(job).planName("Phương án C").candidateLabel("C").approved(true)
                .stale(false).manuallyEdited(false).packedItemsCount(packages).build());
        List<PackagePlacement> placements = new ArrayList<>();
        for (int i = 0; i < packages; i++) {
            CargoPackage cargo = save(CargoPackage.builder().company(company)
                    .packageCode(trip.getTripCode() + "-" + i).qrToken("qr-" + trip.getTripCode() + "-" + i).build());
            placements.add(save(PackagePlacement.builder().loadPlan(plan).cargoPackage(cargo).stepSequence(i + 1)
                    .build()));
        }
        return placements;
    }

    private void staged(Session session, int... indexes) {
        for (int i : indexes) {
            save(StagingConfirmation.builder().trip(session.trip())
                    .cargoPackage(session.placements().get(i).getCargoPackage()).method(StagingMethod.QR)
                    .stagedBy(worker).stagedAt(LocalDateTime.now()).build());
        }
    }

    private void confirmed(Session session, int... indexes) {
        for (int i : indexes) {
            save(PlacementConfirmation.builder().placement(session.placements().get(i)).confirmedBy(worker)
                    .confirmedAt(LocalDateTime.now()).build());
        }
    }

    private void deviated(Session session, int... indexes) {
        for (int i : indexes) {
            save(Deviation.builder().placement(session.placements().get(i)).reportedBy(worker)
                    .reportedAt(LocalDateTime.now()).build());
        }
    }

    private void damaged(Session session, int index) {
        PackagePlacement placement = session.placements().get(index);
        save(LoadingDamage.builder().trip(session.trip()).placement(placement)
                .cargoPackage(placement.getCargoPackage()).outcome(DamageOutcome.LEFT_OUT).reportedBy(worker)
                .reportedAt(LocalDateTime.now()).build());
    }

    private <T> T save(T entity) {
        entityManager.persist(entity);
        return entity;
    }
}
