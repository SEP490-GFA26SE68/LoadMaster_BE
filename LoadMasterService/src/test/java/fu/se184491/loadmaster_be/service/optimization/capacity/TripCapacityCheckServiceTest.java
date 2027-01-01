package fu.se184491.loadmaster_be.service.optimization.capacity;

import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.dto.response.optimization.DataWarningResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.TripCapacityCheckResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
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
        assertEquals(TripCapacityCheck.evaluate(22L, trip22.vehicle, trip22.items()).withDataWarnings(List.of()), result);
        assertEquals(872, result.cargoCount());
        assertEquals(0, result.mustLoadCount());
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
        TripCapacityCheckResponse result = service.check(trip22.trip);
        assertFalse(result.hasBlockingIssue());
        assertDoesNotThrow(() -> service.requireNoBlocking(trip22.trip));
    }

    @Test
    void warningsAloneDoNotRaise() {
        trip22.profiles.forEach(profile -> profile.setMustLoad(false));
        TripCapacityCheckResponse result = service.check(trip22.trip);
        assertEquals(3, result.issues().size());
        assertFalse(result.hasBlockingIssue());
        assertDoesNotThrow(() -> service.requireNoBlocking(trip22.trip));
    }

    /** Kết quả kiểm có lỗi chặn: một kiện bắt buộc xếp 40 m³ trên xe của chuyến 22 (lòng thùng 25,74 m³). */
    private TripCapacityCheckResponse blockingCheck() {
        TripCapacityCheckResponse blocking = TripCapacityCheck.evaluate(22L, trip22.vehicle,
                List.of(new TripCapacityCheck.Item(40e6, 100, true, false, 0)));
        assertTrue(blocking.hasBlockingIssue());
        return blocking;
    }

    @Test
    void blockingIssueRaisesMustLoadExceedsVehicleWhenReview3FlagIsOff() {
        TripCapacityCheckResponse blocking = blockingCheck();
        TripCapacityCheckService spied = spy(service);
        doReturn(blocking).when(spied).check(trip22.trip);

        AppException error = assertThrows(AppException.class, () -> spied.requireNoBlocking(trip22.trip));
        assertEquals(ErrorCode.MUST_LOAD_EXCEEDS_VEHICLE, error.getErrorCode());
        assertEquals(blocking, error.getDetails());
    }

    @Test
    void blockingIssueNoLongerRaisesWhenReview3FlagIsOnButNumbersRemain() {
        TripCapacityCheckResponse blocking = blockingCheck();
        TripCapacityCheckService spied = spy(service);
        ReflectionTestUtils.setField(spied, "packingReview3", true);
        doReturn(blocking).when(spied).check(trip22.trip);

        assertDoesNotThrow(() -> spied.requireNoBlocking(trip22.trip));
        // Số của kiểm sức chở vẫn đọc được qua check / GET capacity-check.
        TripCapacityCheckResponse result = spied.check(trip22.trip);
        assertEquals(40.0, result.mustLoadVolumeM3());
        assertEquals("MUST_LOAD_VOLUME_EXCEEDS", result.issues().get(0).get("code"));
    }

    @Test
    void tripWithoutPackagesDoesNotQueryProfiles() {
        when(packages.findByRequirementTripId(22L)).thenReturn(List.of());
        assertEquals(0, service.check(trip22.trip).cargoCount());
        verifyNoInteractions(profiles);
    }

    /** Chuyến 22 chỉ còn các kiện này; bộ giải đọc chúng theo thứ tự {@code sentToOptimizer}. */
    private void tripHas(List<CargoPackage> cargo, List<CargoPackagePackingProfile> cargoProfiles, Long... sentToOptimizer) {
        when(packages.findByRequirementTripId(22L)).thenReturn(cargo);
        when(profiles.findByCargoPackageIdIn(anyCollection())).thenReturn(cargoProfiles);
        when(packages.findIdsSentToOptimizer(22L)).thenReturn(List.of(sentToOptimizer));
    }

    private CargoPackagePackingProfile oriented(CargoPackage cargoPackage, String orientation) {
        return CargoPackagePackingProfile.builder().cargoPackage(cargoPackage).orientation(orientation).build();
    }

    private static List<DataWarningResponse> typeMissing(String... ids) {
        return List.of(new DataWarningResponse("PACKAGE_TYPE_MISSING", List.of(ids)));
    }

    @Test
    void packageWithATypeHasNoDataWarning() {
        CargoPackage typed = trip22.packages.get(0);
        typed.setPackageType(PackageType.builder().id(3L).build());
        tripHas(List.of(typed), List.of(), 1L);
        assertEquals(List.of(), service.forCurrentCompany(22L).dataWarnings());
    }

    @Test
    void packageWithoutTypeAndProfileIsReportedLikeTheJobDoes() {
        tripHas(List.of(trip22.packages.get(0)), List.of(), 1L);
        TripCapacityCheckResponse result = service.forCurrentCompany(22L);
        assertEquals(typeMissing("1"), result.dataWarnings());
        // Chỉ báo: không thành issue, không chặn.
        assertFalse(result.hasBlockingIssue());
        assertEquals(List.of(), result.issues());
    }

    @Test
    void profileOrientationReplacesTheMissingType() {
        CargoPackage cargoPackage = trip22.packages.get(0);
        tripHas(List.of(cargoPackage), List.of(oriented(cargoPackage, "LWH,WLH")), 1L);
        assertEquals(List.of(), service.forCurrentCompany(22L).dataWarnings());
    }

    @ParameterizedTest(name = "\"{0}\"")
    @NullSource
    @ValueSource(strings = {"", "  ", "XYZ", "9"})
    void blankOrInvalidOrientationStillWarns(String orientation) {
        CargoPackage cargoPackage = trip22.packages.get(0);
        tripHas(List.of(cargoPackage), List.of(oriented(cargoPackage, orientation)), 1L);
        assertEquals(typeMissing("1"), service.forCurrentCompany(22L).dataWarnings());
    }

    @Test
    void warnedPackagesFollowTheOrderAndSetTheOptimizerReads() {
        CargoPackage typed = trip22.packages.get(1);
        typed.setPackageType(PackageType.builder().id(3L).build());
        // Kiện 4 thuộc yêu cầu chưa có điểm giao: bộ giải không đọc. Kiện 3 ở điểm giao trước, nối trùng hai dòng.
        tripHas(trip22.packages.subList(0, 4), List.of(), 3L, 3L, 1L, 2L);
        assertEquals(typeMissing("3", "1"), service.forCurrentCompany(22L).dataWarnings());
    }

    @Test
    void tripWithoutPackagesHasAnEmptyWarningArray() {
        tripHas(List.of(), List.of());
        assertEquals(List.of(), service.forCurrentCompany(22L).dataWarnings());
        verify(packages, never()).findIdsSentToOptimizer(anyLong());
    }

    /** {@code errors} của MUST_LOAD_EXCEEDS_VEHICLE là kết quả của {@code check}: giữ đúng dạng cũ. */
    @Test
    void checkUsedForTheBlockingErrorCarriesNoDataWarnings() {
        TripCapacityCheckResponse result = service.check(trip22.trip);
        assertNull(result.dataWarnings());
        ObjectMapper json = new ObjectMapper();
        assertFalse(json.valueToTree(result).has("dataWarnings"));
        assertTrue(json.valueToTree(result.withDataWarnings(List.of())).get("dataWarnings").isArray());
        verify(packages, never()).findIdsSentToOptimizer(anyLong());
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

    assertEquals(0, result.mustLoadCount());

    assertEquals(
            List.of("NON_STACKABLE_FLOOR_EXCEEDS"),
            result.issues().stream()
                    .map(issue -> (String) issue.get("code"))
                    .toList()
    );

    assertFalse(result.hasBlockingIssue());

    assertDoesNotThrow(
            () -> service.requireNoBlocking(trip22.trip));
}
}
