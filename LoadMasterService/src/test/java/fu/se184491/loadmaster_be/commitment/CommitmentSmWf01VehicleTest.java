package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.dto.response.vehicle.VehicleResponse;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleListRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleTypeRepository;
import fu.se184491.loadmaster_be.service.vehicle.Impl.VehicleServiceImpl;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * State transitions of WF-01 (TC-SM01..SM04): vehicle availability. The stored status is AVAILABLE / MAINTENANCE / RETIRED;
 * IN_TRIP is derived by {@link VehicleServiceImpl} while the vehicle has a LOADING or IN_TRANSIT trip.
 */
@ExtendWith(MockitoExtension.class)
class CommitmentSmWf01VehicleTest {

    @Mock private VehicleRepository vehicleRepository;
    @Mock private VehiclePresenceStore presenceStore;
    @Mock private VehicleListRepository vehicleListRepository;
    @Mock private VehicleTypeRepository vehicleTypeRepository;
    @Mock private TripRepository tripRepository;
    @Mock private CurrentUserService currentUserService;
    @Mock private LoadPlanRepository loadPlanRepository;
    @Mock private fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs supersededLoadJobs;
    @InjectMocks private VehicleServiceImpl service;

    private Vehicle vehicle;

    @BeforeEach
    void setUp() {
        vehicle = Vehicle.builder().region(Region.I).id(3L).name("Xe 5 tấn").licensePlate("51C-123.45")
                .company(Company.builder().id(1L).companyName("LM Logistics").build())
                .vehicleType(VehicleType.builder().id(2L).name("Thùng 6 m").build())
                .status(VehicleStatus.AVAILABLE).build();
        when(currentUserService.getCurrentCompanyId()).thenReturn(1L);
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().company(vehicle.getCompany()).region(Region.I).build());
        when(vehicleRepository.findByIdAndCompanyId(3L, 1L)).thenReturn(Optional.of(vehicle));
    }

    @Test
    @DisplayName("TC-SM01 – Vehicle: AVAILABLE while it has no LOADING / IN_TRANSIT trip")
    void tcSm01_vehicleWithoutRunningTripIsAvailable() {
        when(tripRepository.findByVehicleIdAndStatusIn(eq(3L), any())).thenReturn(List.of());

        VehicleResponse response = service.getVehicleById(3L);

        assertEquals(VehicleStatus.AVAILABLE, response.status());
        assertNull(response.currentTripId());
    }

    @Test
    @DisplayName("TC-SM02 – Vehicle: AVAILABLE -> IN_TRIP once its trip is LOADING")
    void tcSm02_vehicleOnALoadingTripIsInTrip() {
        Trip loading = Trip.builder().id(10L).tripCode("TRIP-10").status(TripStatus.LOADING).build();
        when(tripRepository.findByVehicleIdAndStatusIn(eq(3L), any())).thenReturn(List.of(loading));

        VehicleResponse response = service.getVehicleById(3L);

        assertEquals(VehicleStatus.IN_TRIP, response.status());
        assertEquals("TRIP-10", response.currentTripCode());
        assertEquals(TripStatus.LOADING, response.currentTripStatus());
    }

    @Test
    @DisplayName("TC-SM03 – Vehicle: IN_TRIP -> MAINTENANCE is rejected (VEHICLE_BUSY), status unchanged")
    void tcSm03_vehicleInTripCannotEnterMaintenance() {
        when(tripRepository.existsByVehicleIdAndStatusIn(eq(3L), any())).thenReturn(true);

        AppException error = assertThrows(AppException.class, () -> service.startMaintenance(3L, "Thay lốp"));

        assertEquals(ErrorCode.VEHICLE_BUSY, error.getErrorCode());
        assertEquals(VehicleStatus.AVAILABLE, vehicle.getStatus());
        verify(vehicleRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-SM04 – Vehicle: MAINTENANCE -> AVAILABLE when maintenance ends")
    void tcSm04_maintenanceEndsBackToAvailable() {
        vehicle.setStatus(VehicleStatus.MAINTENANCE);
        vehicle.setMaintenanceNote("Thay lốp");
        vehicle.setMaintenanceSince(LocalDateTime.of(2026, 11, 30, 8, 0));
        when(tripRepository.findByVehicleIdAndStatusIn(eq(3L), any())).thenReturn(List.of());

        VehicleResponse response = service.endMaintenance(3L);

        assertEquals(VehicleStatus.AVAILABLE, vehicle.getStatus());
        assertEquals(VehicleStatus.AVAILABLE, response.status());
        assertNull(vehicle.getMaintenanceNote());
        verify(vehicleRepository).save(vehicle);
    }
}
