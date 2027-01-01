package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cùng các ca của tests/test_packing_profile_rules.py bên OptimizeService: hai
 * bên phải đọc kiện như nhau.
 */
class PackingProfileRulesTest {

    private static final PackageType ALL_TYPE = PackageType.builder().rotationAllowed(true).allowRotateX(true)
            .allowRotateY(true).allowRotateZ(true).build();

    private static CargoPackagePackingProfile.CargoPackagePackingProfileBuilder profile() {
        return CargoPackagePackingProfile.builder();
    }

    /** Cùng các ca với profile_gives_rotations; hướng sai định dạng: bên đó từ chối cả lần chạy. */
    @Test
    void onlyAProfileWithReadableOrientationsGivesRotations() {
        assertFalse(PackingProfileRules.givesRotations(null));
        for (String none : new String[]{null, "", "  ", "XYZ", "9"}) {
            assertFalse(PackingProfileRules.givesRotations(profile().orientation(none).build()), "\"" + none + "\"");
        }
        assertTrue(PackingProfileRules.givesRotations(profile().orientation("0").build()));
        assertTrue(PackingProfileRules.givesRotations(profile().orientation("lwh, HWL").build()));
    }

    @ParameterizedTest(name = "\"{0}\" upright={1} → {2}")
    @CsvSource(delimiter = '|', value = {
            "0,2|false|0;1",
            "LWH,HWL|false|0;5",
            "0,1,2,3,4,5|false|0;1;2;3;4;5",
            "0,1,2,3,4,5|true|0;1",
            "1|false|2",
    })
    void noTypeUsesProfileOrientation(String orientation, boolean upright, String expected) {
        Set<Integer> codes = PackingProfileRules.rotations(null,
                profile().orientation(orientation).uprightOnly(upright).build());
        assertEquals(expected, String.join(";", codes.stream().map(String::valueOf).toList()));
    }

    @Test
    void noTypeWithoutProfileOrientationKeepsOriginalOnly() {
        assertEquals(Set.of(0), PackingProfileRules.rotations(null, null));
        assertEquals(Set.of(0), PackingProfileRules.rotations(null, profile().build()));
        assertEquals(Set.of(0), PackingProfileRules.rotations(null, profile().orientation("  ").build()));
    }

    @Test
    void typedPackageProfileOnlyNarrows() {
        PackageType upright = PackageType.builder().rotationAllowed(true).allowRotateX(false).allowRotateY(false)
                .allowRotateZ(true).build();
        assertEquals(Set.of(0, 1),
                PackingProfileRules.rotations(upright, profile().orientation("0,1,2,3,4,5").build()));
        assertEquals(Set.of(0, 5), PackingProfileRules.rotations(ALL_TYPE, profile().orientation("LWH,HWL").build()));
        PackageType locked = PackageType.builder().rotationAllowed(false).allowRotateX(true).build();
        assertEquals(Set.of(0), PackingProfileRules.rotations(locked, null));
    }

    @ParameterizedTest(name = "level={0}, type fragile={1} → {2}")
    @CsvSource(nullValues = "null", value = {
            "null, true, true",
            "null, false, false",
            "2, true, true",
            "2, false, false",
            "3, false, true",
            "5, false, true",
            "0, true, true"
    })
    void fragileIsYesOrNoAndOldLevelsFromThreeCount(Integer level, boolean typeFragile, boolean expected) {
        PackageType type = PackageType.builder().isFragile(typeFragile).build();
        assertEquals(expected, PackingProfileRules.fragile(type, profile().fragilityLevel(level).build()));
    }

    @Test
    void maxStackPrecedenceIgnoresLayers() {
        PackageType forty = PackageType.builder()
                .maxStackingWeightKg(new BigDecimal("40"))
                .build();

        assertEquals(40.0, PackingProfileRules.maxStackKg(
                forty, null));

        assertNull(PackingProfileRules.maxStackKg(
                null, profile().build()));

        assertEquals(0.0, PackingProfileRules.maxStackKg(
                forty,
                profile().stackable(false)
                        .maxTopLoadKg(new BigDecimal("99")).build()));

        assertEquals(15.0, PackingProfileRules.maxStackKg(
                forty,
                profile().stackable(true)
                        .maxTopLoadKg(new BigDecimal("15")).build()));

        assertEquals(40.0, PackingProfileRules.maxStackKg(
                forty, profile().maxLayers(3).build()));

        assertEquals(40.0, PackingProfileRules.maxStackKg(
                forty, profile().maxLayers(1).build()));

        assertNull(PackingProfileRules.maxStackKg(
                null, profile().maxLayers(3).build()));
    }

    /** Luật chốt 22/12: null là không giới hạn, 0 là không đặt gì lên trên; σ và số tầng không còn đọc. */
    @Test
    void nonStackableMeansNothingMayBePutOnTop() {
        PackageType type = PackageType.builder()
                .isFragile(false)
                .maxStackingWeightKg(new BigDecimal("40"))
                .topLoadCapacityKgM2(BigDecimal.ZERO)
                .build();

        assertTrue(PackingProfileRules.nonStackable(type, profile().stackable(false).build()));
        assertTrue(PackingProfileRules.nonStackable(type, profile().maxTopLoadKg(BigDecimal.ZERO).build()));
        assertTrue(PackingProfileRules.nonStackable(type, profile().fragilityLevel(3).build()));
        assertTrue(PackingProfileRules.nonStackable(
                PackageType.builder().maxStackingWeightKg(BigDecimal.ZERO).build(), null));
        // Dễ vỡ thắng tải trên đã khai.
        assertTrue(PackingProfileRules.nonStackable(PackageType.builder().isFragile(true)
                .maxStackingWeightKg(new BigDecimal("40")).build(), null));

        assertFalse(PackingProfileRules.nonStackable(null, null));
        assertFalse(PackingProfileRules.nonStackable(type, null));
        assertFalse(PackingProfileRules.nonStackable(type, profile().fragilityLevel(2).build()));
        assertFalse(PackingProfileRules.nonStackable(type, profile().maxLayers(1).build()));
        assertFalse(PackingProfileRules.nonStackable(type,
                profile().topLoadCapacityKgM2(BigDecimal.ZERO).build()));
    }
}
