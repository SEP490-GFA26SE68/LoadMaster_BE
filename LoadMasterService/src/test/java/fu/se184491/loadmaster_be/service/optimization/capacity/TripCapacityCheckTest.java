package fu.se184491.loadmaster_be.service.optimization.capacity;

import fu.se184491.loadmaster_be.dto.response.optimization.TripCapacityCheckResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Kiểm sức chứa trên tổng số: thuần, dữ liệu giả. */
class TripCapacityCheckTest {

    private static BigDecimal dec(String value) {
        return new BigDecimal(value);
    }

    private static CargoPackage pkg(String l, String w, String h, String kg, PackageType type) {
        return CargoPackage.builder().id(1L).packageType(type)
                .actualLength(l == null ? null : dec(l)).actualWidth(w == null ? null : dec(w))
                .actualHeight(h == null ? null : dec(h)).actualWeightKg(kg == null ? null : dec(kg)).build();
    }

    private static Vehicle truck(int l, int w, int h, String payload) {
        return Vehicle.builder().id(9L).name("Xe thử").vehicleType(VehicleType.builder().innerLength(l).innerWidth(w)
                .innerHeight(h).maxPayloadKg(payload == null ? null : dec(payload)).build()).build();
    }

    private static List<String> codes(TripCapacityCheckResponse result) {
        return result.issues().stream().map(issue -> (String) issue.get("code")).toList();
    }

    @Test
    void trip22MustLoadVolumeBlocksWithFourWarnings() {
        Trip22Fixture trip22 = new Trip22Fixture();

        TripCapacityCheckResponse result = TripCapacityCheck.evaluate(
                22L, trip22.vehicle, trip22.items());

        assertEquals(new TripCapacityCheckResponse(
                22L, 4L, "Isuzu NQR 550",
                25.74, 5500.0, 11.97,
                872, 75.7, 6432.0,
                460, 32.2, 3220.0,
                816, 181.0, 92.0,
                List.of(
                        Map.of("code", "MUST_LOAD_VOLUME_EXCEEDS",
                                "severity", "BLOCKING",
                                "mustLoadVolumeM3", 32.2,
                                "vehicleVolumeM3", 25.74,
                                "overM3", 6.46),

                        Map.of("code", "MUST_LOAD_FLOOR_EXCEEDS",
                                "severity", "WARNING",
                                "mustLoadNonStackableFootprintM2", 92.0,
                                "floorAreaM2", 11.97,
                                "overM2", 80.03),

                        Map.of("code", "CARGO_VOLUME_EXCEEDS",
                                "severity", "WARNING",
                                "cargoVolumeM3", 75.7,
                                "vehicleVolumeM3", 25.74,
                                "overM3", 49.96),

                        Map.of("code", "CARGO_WEIGHT_EXCEEDS",
                                "severity", "WARNING",
                                "cargoWeightKg", 6432.0,
                                "vehiclePayloadKg", 5500.0,
                                "overKg", 932.0),

                        Map.of("code", "NON_STACKABLE_FLOOR_EXCEEDS",
                                "severity", "WARNING",
                                "nonStackableFootprintM2", 181.0,
                                "floorAreaM2", 11.97,
                                "overM2", 169.03))),
                result);

        assertTrue(result.hasBlockingIssue());

        assertEquals(
                List.of("code", "severity", "mustLoadVolumeM3",
                        "vehicleVolumeM3", "overM3"),
                new ArrayList<>(result.issues().get(0).keySet()));
    }

    @Test
    void onlyWarningsDoNotBlock() {
        CargoPackage big = pkg("100", "100", "100", "600", null);
        TripCapacityCheckResponse result = TripCapacityCheck.evaluate(1L, truck(100, 100, 50, "500"),
                List.of(TripCapacityCheck.itemOf(big, null)));
        assertEquals(List.of("CARGO_VOLUME_EXCEEDS", "CARGO_WEIGHT_EXCEEDS"), codes(result));
        assertFalse(result.hasBlockingIssue());
    }

    @Test
    void mustLoadWeightAlonePastPayloadBlocks() {
        CargoPackage heavy = pkg("10", "10", "10", "501", null);
        CargoPackagePackingProfile must = CargoPackagePackingProfile.builder().mustLoad(true).build();
        TripCapacityCheckResponse result = TripCapacityCheck.evaluate(1L, truck(100, 100, 100, "500"),
                List.of(TripCapacityCheck.itemOf(heavy, must)));
        assertEquals(List.of("MUST_LOAD_WEIGHT_EXCEEDS", "CARGO_WEIGHT_EXCEEDS"), codes(result));
        assertEquals(Map.of("code", "MUST_LOAD_WEIGHT_EXCEEDS", "severity", "BLOCKING",
                "mustLoadWeightKg", 501.0, "vehiclePayloadKg", 500.0, "overKg", 1.0), result.issues().get(0));
    }

    @Test
    void exactlyFullIsNotAnIssue() {
        CargoPackage fill = pkg("100", "100", "100", "500", null);
        CargoPackagePackingProfile must = CargoPackagePackingProfile.builder().mustLoad(true).stackable(false).build();
        TripCapacityCheckResponse result = TripCapacityCheck.evaluate(1L, truck(100, 100, 100, "500"),
                List.of(TripCapacityCheck.itemOf(fill, must)));
        assertEquals(List.of(), result.issues());
        assertEquals(1.0, result.mustLoadNonStackableFootprintM2());
    }

    @Test
    void floorUsesSmallestBaseAmongAllowedOrientations() {
        CargoPackage plank = pkg("50", "40", "10", "1", null);
        // Không loại kiện, không hướng trong hồ sơ: chỉ hướng gốc, đáy 50 × 40.
        assertEquals(2000.0, TripCapacityCheck.itemOf(plank, null).minFootprintCm2());
        // Hồ sơ cho LWH và LHW: dựng đứng được, đáy 50 × 10.
        CargoPackagePackingProfile edge = CargoPackagePackingProfile.builder().orientation("LWH,LHW").build();
        assertEquals(500.0, TripCapacityCheck.itemOf(plank, edge).minFootprintCm2());
        // Mã hồ sơ 1 là LHW (thứ tự của form), không phải WLH.
        CargoPackagePackingProfile id1 = CargoPackagePackingProfile.builder().orientation("1").build();
        assertEquals(500.0, TripCapacityCheck.itemOf(plank, id1).minFootprintCm2());
        // Loại kiện cho xoay mọi trục: đáy nhỏ nhất 40 × 10.
        PackageType free = PackageType.builder().rotationAllowed(true).allowRotateX(true).allowRotateY(true)
                .allowRotateZ(true).build();
        CargoPackage freePlank = pkg("50", "40", "10", "1", free);
        assertEquals(400.0, TripCapacityCheck.itemOf(freePlank, null).minFootprintCm2());
        // upright_only giữ chiều cao: chỉ còn LWH, WLH.
        CargoPackagePackingProfile upright = CargoPackagePackingProfile.builder().uprightOnly(true).build();
        assertEquals(2000.0, TripCapacityCheck.itemOf(freePlank, upright).minFootprintCm2());
    }

    @Test
    void dimensionsFallBackToPackageTypeAndMissingWeightIsZero() {
        PackageType type = PackageType.builder().length(40).width(30).height(20).build();
        TripCapacityCheck.Item item = TripCapacityCheck.itemOf(pkg(null, null, null, null, type), null);
        assertEquals(24000.0, item.volumeCm3());
        assertEquals(0.0, item.weightKg());
    }

    @Test
    void whatCountsAsNonStackable() {
        CargoPackage box = pkg("50", "40", "30", "10", null);
        PackageType sigmaZero = PackageType.builder().topLoadCapacityKgM2(BigDecimal.ZERO).build();
        PackageType fragile = PackageType.builder().isFragile(true).build();
        PackageType fragileWithSigma = PackageType.builder().isFragile(true).topLoadCapacityKgM2(dec("500")).build();
        PackageType declared = PackageType.builder().maxStackingWeightKg(dec("30")).topLoadCapacityKgM2(dec("400"))
                .build();

        assertTrue(nonStackable(box, null, CargoPackagePackingProfile.builder().stackable(false).build()));
        assertTrue(nonStackable(box, null,
                CargoPackagePackingProfile.builder().topLoadCapacityKgM2(BigDecimal.ZERO).build()));
        assertTrue(nonStackable(box, null, CargoPackagePackingProfile.builder().maxTopLoadKg(BigDecimal.ZERO).build()));
        assertTrue(nonStackable(box, declared, CargoPackagePackingProfile.builder().maxLayers(1).build()));
        assertFalse(nonStackable(box, declared,
                CargoPackagePackingProfile.builder()
                        .fragilityLevel(3).build()));

        assertFalse(nonStackable(box, declared,
                CargoPackagePackingProfile.builder()
                        .fragilityLevel(5).build()));
        assertTrue(nonStackable(box, sigmaZero, null));
        assertTrue(nonStackable(box, fragile, null));

        // stackable = false luôn tính, kể cả khi hồ sơ có σ dương (luật cũ HC-07 khi đó
        // đọc tải chồng 0).
        assertTrue(nonStackable(box, null, CargoPackagePackingProfile.builder().stackable(false)
                .topLoadCapacityKgM2(dec("800")).build()));
        assertFalse(nonStackable(box, fragileWithSigma, null));
        assertFalse(nonStackable(box, declared, null));
        assertFalse(nonStackable(box, declared,
                CargoPackagePackingProfile.builder().fragilityLevel(2).maxLayers(3).build()));
        // Chưa khai gì: bộ giải cũng không cho đè, nhưng không tính để không chặn nhầm
        // dữ liệu cũ.
        assertFalse(nonStackable(box, null, null));
        assertFalse(nonStackable(box, null, CargoPackagePackingProfile.builder().build()));
    }

    private static boolean nonStackable(CargoPackage box, PackageType type, CargoPackagePackingProfile profile) {
        box.setPackageType(type);
        return TripCapacityCheck.itemOf(box, profile).nonStackable();
    }

    @Test
    void withoutVehicleThereAreCargoTotalsButNoIssues() {
        CargoPackagePackingProfile must = CargoPackagePackingProfile.builder().mustLoad(true).build();
        TripCapacityCheckResponse result = TripCapacityCheck.evaluate(3L, null,
                List.of(TripCapacityCheck.itemOf(pkg("100", "100", "100", "10", null), must)));
        assertNull(result.vehicleId());
        assertNull(result.vehicleVolumeM3());
        assertNull(result.vehiclePayloadKg());
        assertNull(result.floorAreaM2());
        assertEquals(1, result.mustLoadCount());
        assertEquals(1.0, result.mustLoadVolumeM3());
        assertEquals(List.of(), result.issues());
    }

    @Test
    void payloadNotDeclaredSkipsOnlyWeightChecks() {
        CargoPackagePackingProfile must = CargoPackagePackingProfile.builder().mustLoad(true).build();
        TripCapacityCheckResponse result = TripCapacityCheck.evaluate(3L, truck(100, 100, 100, null),
                List.of(TripCapacityCheck.itemOf(pkg("200", "100", "100", "9999", null), must)));
        assertNull(result.vehiclePayloadKg());
        assertEquals(List.of("MUST_LOAD_VOLUME_EXCEEDS", "CARGO_VOLUME_EXCEEDS"), codes(result));
    }

    @Test
    void emptyTripHasZerosAndNoIssues() {
        TripCapacityCheckResponse result = TripCapacityCheck.evaluate(3L, truck(100, 100, 100, "500"), List.of());
        assertEquals(0, result.cargoCount());
        assertEquals(0.0, result.cargoVolumeM3());
        assertEquals(List.of(), result.issues());
    }

    @Test
void mustLoadFloorExceedsAloneDoesNotBlock() {
    CargoPackagePackingProfile must =
            CargoPackagePackingProfile.builder()
                    .mustLoad(true)
                    .stackable(false)
                    .build();

    CargoPackage first = pkg(
            "100", "100", "10", "10", null);

    CargoPackage second = pkg(
            "100", "100", "10", "10", null);

    second.setId(2L);

    TripCapacityCheckResponse result =
            TripCapacityCheck.evaluate(
                    1L,
                    truck(100, 100, 100, "500"),
                    List.of(
                            TripCapacityCheck.itemOf(first, must),
                            TripCapacityCheck.itemOf(second, must)
                    )
            );

    assertEquals(2, result.mustLoadCount());
    assertEquals(0.2, result.mustLoadVolumeM3());
    assertEquals(20.0, result.mustLoadWeightKg());
    assertEquals(2.0, result.mustLoadNonStackableFootprintM2());

    assertEquals(
            List.of(
                    "MUST_LOAD_FLOOR_EXCEEDS",
                    "NON_STACKABLE_FLOOR_EXCEEDS"
            ),
            codes(result)
    );

    assertTrue(result.issues().stream().allMatch(
            issue -> TripCapacityCheckResponse.WARNING.equals(
                    issue.get("severity"))
    ));

    assertFalse(result.hasBlockingIssue());
}
}
