package fu.se184491.loadmaster_be.service.optimization.capacity;

import fu.se184491.loadmaster_be.dto.response.optimization.TripCapacityCheckResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

/** Đọc đúng tập kiện bộ giải nhận, ghép hồ sơ theo mã kiện, và chỉ thấy chuyến của công ty mình. */
class TripCapacityCheckServiceTest {

    private final TripRepository trips = mock(TripRepository.class);
    private final CargoPackageRepository packages = mock(CargoPackageRepository.class);
    private final CargoPackagePackingProfileRepository profiles = mock(CargoPackagePackingProfileRepository.class);
    private final CurrentUserService user = mock(CurrentUserService.class);
    private final TripCapacityCheckService service = new TripCapacityCheckService(trips, packages, profiles, user);
    private final Trip22Fixture trip22 = new Trip22Fixture();

    @BeforeEach
    void setUp() {
        when(user.getCurrentCompanyId()).thenReturn(5L);
        when(trips.findByIdAndCompanyId(22L, 5L)).thenReturn(Optional.of(trip22.trip));
        // Repository có thể trả trùng một kiện: chỉ tính một lần.
        List<fu.se184491.loadmaster_be.entity.cargo.CargoPackage> withDuplicate = new ArrayList<>(trip22.packages);
        withDuplicate.add(trip22.packages.get(0));
        when(packages.findByRequirementTripId(22L)).thenReturn(withDuplicate);
        when(profiles.findByCargoPackageIdIn(anyCollection())).thenReturn(trip22.profiles);
    }

    @Test
    void readsTrip22AsTheSolverWould() {
        TripCapacityCheckResponse result = service.forCurrentCompany(22L);
        assertEquals(TripCapacityCheck.evaluate(22L, trip22.vehicle, trip22.items()), result);
        assertEquals(872, result.cargoCount());
        assertEquals(460, result.mustLoadCount());
        assertEquals(816, result.nonStackableCount());
    }

    @Test
    void tripOfAnotherCompanyIsNotFound() {
        when(trips.findByIdAndCompanyId(22L, 6L)).thenReturn(Optional.empty());
        when(user.getCurrentCompanyId()).thenReturn(6L);
        AppException error = assertThrows(AppException.class, () -> service.forCurrentCompany(22L));
        assertEquals(ErrorCode.TRIP_NOT_FOUND, error.getErrorCode());
        verifyNoInteractions(packages, profiles);
    }

    @Test
    void blockingIssueRaisesMustLoadExceedsVehicleWithTheWholeCheck() {
        AppException error = assertThrows(AppException.class, () -> service.requireNoBlocking(trip22.trip));
        assertEquals(ErrorCode.MUST_LOAD_EXCEEDS_VEHICLE, error.getErrorCode());
        assertEquals(service.check(trip22.trip), error.getDetails());
    }

    @Test
    void warningsAloneDoNotRaise() {
        // Bỏ cờ bắt buộc xếp: vẫn còn ba cảnh báo, không còn gì chặn.
        trip22.profiles.forEach(profile -> profile.setMustLoad(false));
        TripCapacityCheckResponse result = service.check(trip22.trip);
        assertEquals(3, result.issues().size());
        assertFalse(result.hasBlockingIssue());
        assertDoesNotThrow(() -> service.requireNoBlocking(trip22.trip));
    }

    @Test
    void tripWithoutPackagesDoesNotQueryProfiles() {
        when(packages.findByRequirementTripId(22L)).thenReturn(List.of());
        assertEquals(0, service.check(trip22.trip).cargoCount());
        verifyNoInteractions(profiles);
    }

    @Test
void mustLoadFloorWarningsDoNotRaise() {
    // Chỉ giữ hai kiện bắt buộc xếp của fixture.
    var selectedPackages = trip22.packages.subList(0, 2);
    var selectedProfiles = trip22.profiles.subList(0, 2);

    // Làm tổng footprint vượt sàn nhưng thể tích
    // và tải trọng vẫn nằm trong giới hạn.
    trip22.vehicle.getVehicleType().setInnerLength(50);
    trip22.vehicle.getVehicleType().setInnerWidth(40);
    trip22.vehicle.getVehicleType().setInnerHeight(100);

    when(packages.findByRequirementTripId(22L))
            .thenReturn(selectedPackages);

    when(profiles.findByCargoPackageIdIn(anyCollection()))
            .thenReturn(selectedProfiles);

    TripCapacityCheckResponse result =
            service.check(trip22.trip);

    assertEquals(2, result.mustLoadCount());

    assertEquals(
            List.of(
                    "MUST_LOAD_FLOOR_EXCEEDS",
                    "NON_STACKABLE_FLOOR_EXCEEDS"
            ),
            result.issues().stream()
                    .map(issue -> (String) issue.get("code"))
                    .toList()
    );

    assertFalse(result.hasBlockingIssue());

    assertDoesNotThrow(
            () -> service.requireNoBlocking(trip22.trip));
}
}
