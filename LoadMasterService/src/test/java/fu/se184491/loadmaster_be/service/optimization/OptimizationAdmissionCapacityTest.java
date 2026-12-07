package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationObjective;
import fu.se184491.loadmaster_be.dto.response.optimization.TripCapacityCheckResponse;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.optimization.OptimizationJobRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import fu.se184491.loadmaster_be.service.optimization.capacity.Trip22Fixture;
import fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheckService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Hàng bắt buộc xếp vượt xe: từ chối trước khi tạo job, trừ credit hay giữ khoá Idempotency. Dữ liệu chuyến 22 giả. */
class OptimizationAdmissionCapacityTest {

    private final CurrentUserService user = mock(CurrentUserService.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final TripRepository trips = mock(TripRepository.class);
    private final LoadPlanRepository plans = mock(LoadPlanRepository.class);
    private final OptimizationJobRepository jobs = mock(OptimizationJobRepository.class);
    private final OptimizationEntitlementService entitlements = mock(OptimizationEntitlementService.class);
    private final CreditService credits = mock(CreditService.class);
    private final OptimizationOrientationPreflight orientation = mock(OptimizationOrientationPreflight.class);
    private final CargoPackageRepository packages = mock(CargoPackageRepository.class);
    private final CargoPackagePackingProfileRepository profiles = mock(CargoPackagePackingProfileRepository.class);
    private final TripCapacityCheckService capacity = spy(new TripCapacityCheckService(trips, packages, profiles, user));
    private final OptimizationAdmissionService admission = new OptimizationAdmissionService(
            user, companies, trips, plans, jobs, entitlements, credits, orientation, capacity);
    private final Trip22Fixture trip22 = new Trip22Fixture();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(admission, "entityManager", mock(EntityManager.class));
        when(user.getCurrentCompanyId()).thenReturn(5L);
        when(companies.findByIdForUpdate(5L)).thenReturn(Optional.of(trip22.company));
        when(trips.findById(22L)).thenReturn(Optional.of(trip22.trip));
        when(jobs.findByJobUuid(anyString())).thenReturn(Optional.empty());
        when(packages.findByRequirementTripId(22L)).thenReturn(trip22.packages);
        when(profiles.findByCargoPackageIdIn(anyCollection())).thenReturn(trip22.profiles);
    }

    private void assertNothingReserved() {
        verify(jobs, never()).saveAndFlush(any());
        verify(jobs, never()).save(any());
        verifyNoInteractions(credits, entitlements);
    }

    @Test
    void initialRunIsRejectedAfterOrientationCheckWithTheWholeCapacityCheck() {
        AppException error = assertThrows(AppException.class,
                () -> admission.reserve(22L, null, OptimizationObjective.MAX_VOLUME, 60, null, "new-key"));
        assertEquals(ErrorCode.MUST_LOAD_EXCEEDS_VEHICLE, error.getErrorCode());
        TripCapacityCheckResponse details = assertInstanceOf(TripCapacityCheckResponse.class, error.getDetails());
        assertEquals(22L, details.tripId());
        assertTrue(details.hasBlockingIssue());
        var order = inOrder(orientation, capacity);
        order.verify(orientation).check(22L);
        order.verify(capacity).requireNoBlocking(trip22.trip);
        assertNothingReserved();
    }

    @Test
    void rerunIsRejectedBeforeJobOrCredit() {
        trip22.trip.setStatus(fu.se184491.loadmaster_be.constant.trip.TripStatus.PLANNED);
        when(plans.countFreshPlansOfTrip(eq(22L), anyCollection())).thenReturn(1L);
        AppException error = assertThrows(AppException.class,
                () -> admission.reserveRerun(22L, OptimizationObjective.MAX_VOLUME, 60, "rerun-key"));
        assertEquals(ErrorCode.MUST_LOAD_EXCEEDS_VEHICLE, error.getErrorCode());
        assertNothingReserved();
    }

    @Test
    void warningsOnlyGoOnToEntitlementCheck() {
        trip22.profiles.forEach(profile -> profile.setMustLoad(false));
        RuntimeException stop = new RuntimeException("đã qua kiểm sức chứa");
        when(entitlements.requireActive(5L)).thenThrow(stop);
        assertSame(stop, assertThrows(RuntimeException.class,
                () -> admission.reserve(22L, null, OptimizationObjective.MAX_VOLUME, 60, null, "warn-key")));
        verify(entitlements).requireActive(5L);
    }

    @Test
    void replayOfAnAlreadyReservedActionIsNotRechecked() {
        String uuid = UUID.nameUUIDFromBytes(("loadmaster-optimization-v1:5:same-key")
                .getBytes(StandardCharsets.UTF_8)).toString();
        var existing = OptimizationJob.builder().jobUuid(uuid).trip(trip22.trip).companyId("5")
                .objective(OptimizationObjective.MAX_VOLUME).timeLimitSec(60)
                .status(OptimizationJobStatus.RUNNING).build();
        when(jobs.findByJobUuid(uuid)).thenReturn(Optional.of(existing));
        assertSame(existing, admission.reserve(22L, null, OptimizationObjective.MAX_VOLUME, 60, null, "same-key"));
        verify(capacity, never()).requireNoBlocking(any());
        verifyNoInteractions(packages, profiles);
    }

    @Test
void mustLoadFloorWarningReachesEntitlementCheck() {
    var selectedPackages = trip22.packages.subList(0, 2);
    var selectedProfiles = trip22.profiles.subList(0, 2);

    trip22.vehicle.getVehicleType().setInnerLength(50);
    trip22.vehicle.getVehicleType().setInnerWidth(40);
    trip22.vehicle.getVehicleType().setInnerHeight(100);

    when(packages.findByRequirementTripId(22L))
            .thenReturn(selectedPackages);

    when(profiles.findByCargoPackageIdIn(anyCollection()))
            .thenReturn(selectedProfiles);

    TripCapacityCheckResponse result =
            capacity.check(trip22.trip);

    assertEquals(2, result.mustLoadCount());
    assertFalse(result.hasBlockingIssue());

    assertTrue(result.issues().stream().anyMatch(
            issue -> "MUST_LOAD_FLOOR_EXCEEDS".equals(
                    issue.get("code"))
                    && "WARNING".equals(issue.get("severity"))
    ));

    RuntimeException stop =
            new RuntimeException("passed capacity preflight");

    when(entitlements.requireActive(5L))
            .thenThrow(stop);

    assertSame(stop, assertThrows(
            RuntimeException.class,
            () -> admission.reserve(
                    22L, null,
                    OptimizationObjective.MAX_VOLUME,
                    60, null, "floor-warn-key")
    ));

    verify(entitlements).requireActive(5L);
    verifyNoInteractions(credits);
    verify(jobs, never()).saveAndFlush(any());
    verify(jobs, never()).save(any());
}

    @Test
    void replayWithARecomputedTimeLimitReturnsTheSameJob() {
        // Số kiện của chuyến đổi giữa hai lần gửi cùng khoá: giới hạn tính lại khác, vẫn là hành động cũ.
        String uuid = UUID.nameUUIDFromBytes(("loadmaster-optimization-v1:5:resized-key")
                .getBytes(StandardCharsets.UTF_8)).toString();
        var existing = OptimizationJob.builder().jobUuid(uuid).trip(trip22.trip).companyId("5")
                .objective(OptimizationObjective.MAX_VOLUME).timeLimitSec(60)
                .status(OptimizationJobStatus.PENDING).build();
        when(jobs.findByJobUuid(uuid)).thenReturn(Optional.of(existing));
        assertSame(existing, admission.reserve(22L, null, OptimizationObjective.MAX_VOLUME, 120, null, "resized-key"));
        assertEquals(60, existing.getTimeLimitSec());
        verify(credits).deductCredit(5L, uuid);
        verify(jobs, never()).saveAndFlush(any());
    }
}
