package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class OptimizationOrientationPreflightTest {

    private final CargoPackageRepository packages = mock(CargoPackageRepository.class);
    private final CargoPackagePackingProfileRepository profiles = mock(CargoPackagePackingProfileRepository.class);
    private final OptimizationOrientationPreflight preflight = new OptimizationOrientationPreflight(packages, profiles);

    private static CargoPackage pkg(long id, String code) {
        return CargoPackage.builder().id(id).packageCode(code).build();
    }

    private static CargoPackagePackingProfile profile(CargoPackage cargoPackage, String orientation) {
        return CargoPackagePackingProfile.builder().cargoPackage(cargoPackage).orientation(orientation).build();
    }

    @Test
    void validOrMissingProfilesPass() {
        var a = pkg(1, "A");
        var b = pkg(2, "B");
        var c = pkg(3, "C"); // không có profile: không giới hạn
        when(packages.findByRequirementTripId(7L)).thenReturn(List.of(a, b, c));
        when(profiles.findByCargoPackageIdIn(anyCollection()))
                .thenReturn(List.of(profile(a, "0,2"), profile(b, null)));
        assertDoesNotThrow(() -> preflight.check(7L));
    }

    @Test
    void emptyTripNeedsNoProfileLookup() {
        when(packages.findByRequirementTripId(7L)).thenReturn(List.of());
        assertDoesNotThrow(() -> preflight.check(7L));
        verifyNoInteractions(profiles);
    }

    @Test
    void invalidPackagesAreListedSortedWithCodes() {
        var a = pkg(30, "PKG-30");
        var b = pkg(4, null); // kiện không mã: dùng mã số
        var c = pkg(12, "PKG-12");
        when(packages.findByRequirementTripId(7L)).thenReturn(List.of(a, b, c, a));
        when(profiles.findByCargoPackageIdIn(anyCollection()))
                .thenReturn(List.of(profile(a, "LWH|WLH"), profile(b, "0;1"), profile(c, "0,2")));

        AppException error = assertThrows(AppException.class, () -> preflight.check(7L));
        assertEquals(ErrorCode.PACKAGE_ORIENTATION_INVALID, error.getErrorCode());
        assertEquals(Map.of(
                "tripId", 7L,
                "packageIds", List.of(4L, 30L),
                "packageCodes", List.of("4", "PKG-30"),
                "invalidCount", 2), error.getDetails());
    }

    @Test
    void listsAtMostFiftyButCountsAll() {
        List<CargoPackage> all = new ArrayList<>();
        List<CargoPackagePackingProfile> bad = new ArrayList<>();
        LongStream.rangeClosed(1, 60).map(i -> 61 - i).forEach(id -> {
            var p = pkg(id, "P" + id);
            all.add(p);
            bad.add(profile(p, "LWH|WLH"));
        });
        when(packages.findByRequirementTripId(9L)).thenReturn(all);
        when(profiles.findByCargoPackageIdIn(anyCollection())).thenReturn(bad);

        AppException error = assertThrows(AppException.class, () -> preflight.check(9L));
        @SuppressWarnings("unchecked")
        var details = (Map<String, Object>) error.getDetails();
        assertEquals(60, details.get("invalidCount"));
        assertEquals(LongStream.rangeClosed(1, 50).boxed().toList(), details.get("packageIds"));
        assertEquals(LongStream.rangeClosed(1, 50).mapToObj(i -> "P" + i).toList(), details.get("packageCodes"));
    }
}
