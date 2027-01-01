package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.dto.request.packagetype.PackageTypeRequest;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.service.cargo.Impl.PackageTypeServiceImpl;
import fu.se184491.loadmaster_be.service.cargo.PackedCargoTrips;
import fu.se184491.loadmaster_be.service.optimization.manual.ManualLayoutValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F-05 Physical Box Spec: package type dimensions (cm), weight (kg), top-face load capacity (kg/m2), minimum base support
 * ratio and the allowed rotation axes.
 */
@ExtendWith(MockitoExtension.class)
class CommitmentF05PackageSpecTest {

    @Mock private PackageTypeRepository packageTypeRepository;
    @Mock private CurrentUserService currentUserService;
    @Mock private PackedCargoTrips packedCargoTrips;
    @InjectMocks private PackageTypeServiceImpl service;

    private static PackageTypeRequest box(String weightKg, String topLoadKgM2, String minSupport) {
        return PackageTypeRequest.builder()
                .name("Thùng carton 60x40x40")
                .typeCode("ctn-60")
                .length(60).width(40).height(40)
                .weightKg(new BigDecimal(weightKg))
                .maxStackingWeightKg(new BigDecimal("80"))
                .topLoadCapacityKgM2(topLoadKgM2 == null ? null : new BigDecimal(topLoadKgM2))
                .minSupportRatio(minSupport == null ? null : new BigDecimal(minSupport))
                .rotationAllowed(true).allowRotateX(false).allowRotateY(false).allowRotateZ(true)
                .build();
    }

    @Test
    @DisplayName("TC-F05-01 – a package type stores L x W x H, weight, top-load kg/m2, support ratio and rotation axes")
    void tcF05_01_packageTypePhysicalSpecIsPersisted() {
        when(currentUserService.getCurrentUser())
                .thenReturn(User.builder().id(5L).company(Company.builder().id(1L).build()).build());
        when(packageTypeRepository.existsByCompanyIdAndTypeCodeIgnoreCase(1L, "CTN-60")).thenReturn(false);
        when(packageTypeRepository.save(any(PackageType.class))).thenAnswer(call -> call.getArgument(0));

        service.createPackageType(1L, box("12.5", "1200", "0.7"));

        ArgumentCaptor<PackageType> saved = ArgumentCaptor.forClass(PackageType.class);
        verify(packageTypeRepository).save(saved.capture());
        PackageType type = saved.getValue();
        assertEquals("CTN-60", type.getTypeCode());
        assertEquals(60, type.getLength());
        assertEquals(40, type.getWidth());
        assertEquals(40, type.getHeight());
        assertEquals(0, new BigDecimal("12.5").compareTo(type.getWeightKg()));
        assertEquals(0, new BigDecimal("1200").compareTo(type.getTopLoadCapacityKgM2()));
        assertEquals(0, new BigDecimal("0.7").compareTo(type.getMinSupportRatio()));
        assertTrue(type.getRotationAllowed());
        assertFalse(type.getAllowRotateX());
        assertTrue(type.getAllowRotateZ());
    }

    @Test
    @DisplayName("TC-F05-02 – zero weight and a negative top-face load capacity are rejected by the request")
    void tcF05_02_zeroWeightAndNegativeTopLoadAreRejected() {
        assertEquals(Set.of("weightKg", "topLoadCapacityKgM2"),
                CommitmentValidation.invalidFields(box("0", "-0.01", null)));
    }

    @Test
    @DisplayName("TC-F05-03 – boundary: support ratio 0.5..1.0, top-load 0 kg/m2 accepted, more than 2 decimals rejected")
    void tcF05_03_supportRatioAndTopLoadBoundaries() {
        assertTrue(CommitmentValidation.invalidFields(box("0.01", "0", "0.5")).isEmpty());
        assertTrue(CommitmentValidation.invalidFields(box("0.01", "0", "1.0")).isEmpty());
        assertEquals(Set.of("minSupportRatio"), CommitmentValidation.invalidFields(box("1", "100", "0.49")));
        assertEquals(Set.of("minSupportRatio"), CommitmentValidation.invalidFields(box("1", "100", "1.01")));
        assertEquals(Set.of("topLoadCapacityKgM2"), CommitmentValidation.invalidFields(box("1", "100.001", null)));
    }

    @Test
    @DisplayName("TC-F05-04 – allowed orientations: all axes = 6 orientations, Z only = 2, rotation off = original only")
    void tcF05_04_allowedOrientationsFollowTheRotationAxes() {
        assertEquals(6, ManualLayoutValidator.allowedRotations(true, true, true, true).size());
        assertEquals(2, ManualLayoutValidator.allowedRotations(true, false, false, true).size());
        assertEquals(Set.of(0), ManualLayoutValidator.allowedRotations(false, true, true, true));
        // Upright-only keeps the original height axis vertical: 2 of the 6 orientations remain.
        assertEquals(2, ManualLayoutValidator.allowedRotations(true, true, true, true, true).size());
    }
}
