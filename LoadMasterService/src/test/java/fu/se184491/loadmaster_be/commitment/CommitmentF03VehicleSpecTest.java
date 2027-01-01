package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.dto.request.vehicle.CreateVehicleTypeRequest;
import fu.se184491.loadmaster_be.dto.response.vehicle.VehicleTypeResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleTypeRepository;
import fu.se184491.loadmaster_be.service.vehicle.Impl.VehicleTypeServiceImpl;
import jakarta.persistence.EntityManager;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F-03 Vehicle Physical &amp; Axle Specification: {@link VehicleTypeServiceImpl#createVehicleType} and its request record. */
@ExtendWith(MockitoExtension.class)
class CommitmentF03VehicleSpecTest {

    @Mock private VehicleTypeRepository vehicleTypeRepository;
    @Mock private EntityManager entityManager;
    @Mock private CurrentUserService currentUserService;
    @Mock private VehicleRepository vehicleRepository;
    @Mock private TripRepository tripRepository;
    @Mock private LoadPlanRepository loadPlanRepository;
    @Mock private fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs supersededLoadJobs;
    @InjectMocks private VehicleTypeServiceImpl service;

    private static BigDecimal dec(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    /** 5-ton box truck: 620 x 235 x 240 cm, door 230 x 230 cm, axles at -100 cm / 450 cm. */
    private static CreateVehicleTypeRequest truck(int doorWidth, String payload, String cogY, String floorKgM2) {
        return new CreateVehicleTypeRequest("Xe 5 tấn", 620, 235, 240, doorWidth, 230, dec(payload),
                dec("3000"), dec("6000"), dec("-100"), dec("450"), dec("2200"), dec("1800"),
                null, dec(cogY), dec(floorKgM2), null, null, null, null);
    }

    @Test
    @DisplayName("TC-F03-01 – a vehicle type with box cm, payload kg, floor kg/m2 and both axle limits is saved as sent")
    void tcF03_01_fullPhysicalSpecIsPersisted() {
        when(currentUserService.getCurrentUser())
                .thenReturn(User.builder().id(5L).company(Company.builder().id(1L).build()).build());
        when(vehicleTypeRepository.save(any(VehicleType.class))).thenAnswer(call -> call.getArgument(0));

        VehicleTypeResponse response = service.createVehicleType(truck(230, "5000", "0.2", "1500"));

        ArgumentCaptor<VehicleType> saved = ArgumentCaptor.forClass(VehicleType.class);
        verify(vehicleTypeRepository).save(saved.capture());
        VehicleType type = saved.getValue();
        assertEquals(620, type.getInnerLength());
        assertEquals(235, type.getInnerWidth());
        assertEquals(240, type.getInnerHeight());
        assertEquals(0, dec("5000").compareTo(type.getMaxPayloadKg()));
        assertEquals(0, dec("3000").compareTo(type.getFrontAxleLimitKg()));
        assertEquals(0, dec("6000").compareTo(type.getRearAxleLimitKg()));
        assertEquals(0, dec("1500").compareTo(type.getFloorLoadCapacityKgM2()));
        assertEquals(1L, type.getCompany().getId());
        assertEquals(0, dec("1500").compareTo(response.floorLoadCapacityKgM2()));
        // No maxCogOffsetRatio sent -> service default 0.15
        assertEquals(0, dec("0.15").compareTo(type.getMaxCogOffsetRatio()));
    }

    @Test
    @DisplayName("TC-F03-02 – a door wider than the cargo box is rejected and nothing is saved")
    void tcF03_02_doorWiderThanBoxIsRejected() {
        when(currentUserService.getCurrentUser())
                .thenReturn(User.builder().id(5L).company(Company.builder().id(1L).build()).build());

        AppException error = assertThrows(AppException.class,
                () -> service.createVehicleType(truck(236, "5000", null, null)));

        assertEquals(ErrorCode.WIDTH_RATIO, error.getErrorCode());
        verify(vehicleTypeRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F03-03 – boundary: payload and floor load must be > 0, lateral CoG offset 0.5 accepted and 0.51 rejected")
    void tcF03_03_boundaryOfPayloadFloorLoadAndCogOffset() {
        assertTrue(CommitmentValidation.invalidFields(truck(230, "0.01", "0.5", "0.01")).isEmpty());
        assertEquals(Set.of("maxPayloadKg", "floorLoadCapacityKgM2", "maxCogOffsetRatioY"),
                CommitmentValidation.invalidFields(truck(230, "0", "0.51", "0")));
    }
}
