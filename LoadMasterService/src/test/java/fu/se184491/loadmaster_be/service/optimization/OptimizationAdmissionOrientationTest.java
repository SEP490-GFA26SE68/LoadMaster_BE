package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationObjective;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.optimization.OptimizationJobRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Kiện có hướng đặt sai: từ chối trước khi tạo job, trừ credit hay giữ khoá Idempotency. */
class OptimizationAdmissionOrientationTest {

    private final CurrentUserService user = mock(CurrentUserService.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final TripRepository trips = mock(TripRepository.class);
    private final LoadPlanRepository plans = mock(LoadPlanRepository.class);
    private final OptimizationJobRepository jobs = mock(OptimizationJobRepository.class);
    private final OptimizationEntitlementService entitlements = mock(OptimizationEntitlementService.class);
    private final CreditService credits = mock(CreditService.class);
    private final OptimizationOrientationPreflight preflight = mock(OptimizationOrientationPreflight.class);
    private final fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheckService capacity =
            mock(fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheckService.class);
    private final OptimizationAdmissionService admission = new OptimizationAdmissionService(
            user, companies, trips, plans, jobs, entitlements, credits, preflight, capacity);

    private final Company company = Company.builder().id(1L).status(CompanyStatus.ACTIVE).build();
    private final Trip trip = Trip.builder().id(7L).company(company)
            .status(fu.se184491.loadmaster_be.constant.trip.TripStatus.PLANNED).build();
    private final AppException invalid = new AppException(ErrorCode.PACKAGE_ORIENTATION_INVALID, Map.of(
            "tripId", 7L, "packageIds", List.of(4L), "packageCodes", List.of("PKG-4"), "invalidCount", 1));

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(admission, "entityManager", mock(EntityManager.class));
        when(user.getCurrentCompanyId()).thenReturn(1L);
        when(companies.findByIdForUpdate(1L)).thenReturn(Optional.of(company));
        when(trips.findById(7L)).thenReturn(Optional.of(trip));
        when(jobs.findByJobUuid(anyString())).thenReturn(Optional.empty());
        doThrow(invalid).when(preflight).check(7L);
    }

    private void assertNothingReserved() {
        verify(jobs, never()).saveAndFlush(any());
        verify(jobs, never()).save(any());
        verifyNoInteractions(credits, entitlements);
    }

    @Test
    void initialRunIsRejectedBeforeJobOrCredit() {
        AppException error = assertThrows(AppException.class,
                () -> admission.reserve(7L, null, OptimizationObjective.MAX_VOLUME, 60, null, "new-key"));
        assertSame(invalid, error);
        verify(preflight).check(7L);
        verifyNoInteractions(capacity);
        assertNothingReserved();
    }

    @Test
    void rerunIsRejectedBeforeJobOrCredit() {
        trip.setStatus(fu.se184491.loadmaster_be.constant.trip.TripStatus.PLANNED);
        when(plans.countFreshPlansOfTrip(eq(7L), anyCollection())).thenReturn(1L);
        AppException error = assertThrows(AppException.class,
                () -> admission.reserveRerun(7L, OptimizationObjective.MAX_VOLUME, 60, "rerun-key"));
        assertEquals(ErrorCode.PACKAGE_ORIENTATION_INVALID, error.getErrorCode());
        assertNothingReserved();
    }

    @Test
    void replayOfAnAlreadyReservedActionIsNotRechecked() {
        String uuid = UUID.nameUUIDFromBytes(("loadmaster-optimization-v1:1:same-key")
                .getBytes(StandardCharsets.UTF_8)).toString();
        var existing = OptimizationJob.builder().jobUuid(uuid).trip(trip).companyId("1")
                .objective(OptimizationObjective.MAX_VOLUME).timeLimitSec(60)
                .status(OptimizationJobStatus.RUNNING).build();
        when(jobs.findByJobUuid(uuid)).thenReturn(Optional.of(existing));

        assertSame(existing, admission.reserve(7L, null, OptimizationObjective.MAX_VOLUME, 60, null, "same-key"));
        verifyNoInteractions(preflight, capacity);
    }
}
