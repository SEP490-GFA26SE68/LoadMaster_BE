package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.request.trip.TripCreateRequest;
import fu.se184491.loadmaster_be.dto.response.trip.TripResponse;
import fu.se184491.loadmaster_be.dto.response.trip.TripStopResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.planning.RequirementCargoPriority;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import fu.se184491.loadmaster_be.service.trip.impl.TripServiceImpl;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * State transitions of WF-03 (TC-SM09..SM11): Trip [new] -> DRAFT, vehicle allocation (only an AVAILABLE vehicle at the
 * warehouse can be taken), and a new DeliveryStop on a PLANNED trip sending the trip back to DRAFT.
 */
@ExtendWith(MockitoExtension.class)
class CommitmentSmWf03TripDraftTest {

    @Mock private CargoPackageRepository cargoPackageRepository;
    @Mock private CompanyWarehouseRepository companyWarehouseRepository;
    @Mock private TripRepository tripRepository;
    @Mock private VehicleDepartureEligibility vehicleEligibility;
    @Mock private VehicleRepository vehicleRepository;
    @Mock private UserRepository userRepository;
    @Mock private CurrentUserService currentUserService;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private DeliveryRequirementRepository deliveryRequirementRepository;
    @Mock private RoutePlanRepository routePlanRepository;
    @Mock private TripStatusService tripStatusService;
    @Mock private LoadPlanRepository loadPlanRepository;
    @Mock private RequirementCargoPriority requirementCargoPriority;
    @Mock private fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs supersededLoadJobs;
    @InjectMocks private TripServiceImpl service;

    private final Company company = Company.builder().id(1L).build();

    @Test
    @DisplayName("TC-SM09 – Trip: [new] -> DRAFT when the dispatcher creates it (driver optional)")
    void tcSm09_newTripStartsAsDraft() {
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().id(9L).company(company).region(Region.I).build());
        when(companyWarehouseRepository.findByIdAndCompanyId(4L, 1L)).thenReturn(Optional.of(CompanyWarehouse.builder()
                .id(4L).company(company).region(Region.I).warehouseName("Kho Thủ Đức").latitude(new BigDecimal("10.85"))
                .longitude(new BigDecimal("106.77")).build()));
        when(vehicleEligibility.requireLocked(1L, 4L, 3L, null)).thenReturn(Vehicle.builder().region(Region.I).id(3L).build());
        when(tripRepository.save(any(Trip.class))).thenAnswer(call -> call.getArgument(0));

        TripResponse response = service.createTrip(
                new TripCreateRequest("Chuyến Q7", LocalDateTime.now().plusHours(2), 3L, null, 4L, 4L));

        assertEquals(TripStatus.DRAFT, response.status());
    }

    @Test
    @DisplayName("TC-SM10 – Vehicle: an AVAILABLE vehicle at the warehouse is allocated; one in MAINTENANCE is refused")
    void tcSm10_onlyAnAvailableVehicleAtTheWarehouseIsAllocated() {
        VehiclePresenceStore store = mock(VehiclePresenceStore.class);
        VehicleDepartureEligibility eligibility = new VehicleDepartureEligibility(store, vehicleRepository, tripRepository,
                currentUserService);
        Vehicle truck = Vehicle.builder().region(Region.I).id(3L).build();
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().region(Region.I).build());
        when(store.warehouseInRegion(4L, 1L, Region.I)).thenReturn(true);
        when(store.lockWarehouse(4L, 1L)).thenReturn(true);
        when(store.presence(3L, 1L)).thenReturn(new VehiclePresenceStore.Presence(3L, 1L, 4L, "AT_WAREHOUSE",
                Instant.now(), 9L, "Kho", 1L));
        when(store.busy(3L, null)).thenReturn(false);
        when(vehicleRepository.findByIdAndCompanyId(3L, 1L)).thenReturn(Optional.of(truck));
        when(store.lockVehicle(3L, 1L)).thenReturn(Map.of("status", "AVAILABLE", "region", "I"), Map.of("status", "MAINTENANCE", "region", "I"));

        assertSame(truck, eligibility.requireLocked(1L, 4L, 3L, null));
        AppException error = assertThrows(AppException.class, () -> eligibility.requireLocked(1L, 4L, 3L, null));
        assertEquals(ErrorCode.VEHICLE_DEPARTURE_INELIGIBLE, error.getErrorCode());
    }

    @Test
    @DisplayName("TC-SM11 – DeliveryStop: a new stop (PENDING, last in order) on a PLANNED trip sends the trip back to DRAFT")
    void tcSm11_newStopOnPlannedTripInvalidatesTheRoute() {
        CargoPackage pkg = CargoPackage.builder().id(31L).company(company).status(PackageStatus.PENDING).build();
        DeliveryRequirement requirement = DeliveryRequirement.builder().id(20L).company(company).destination("Quận 7")
                .priority(DeliveryRequirementPriority.NORMAL).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(1).packages(new LinkedHashSet<>(List.of(pkg))).build();
        Trip planned = Trip.builder().id(10L).company(company).status(TripStatus.PLANNED)
                .routePlan(Map.of("orderedStops", List.of(1, 2))).build();
        when(currentUserService.getCurrentCompanyId()).thenReturn(1L);
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().id(9L).company(company).region(Region.I).build());
        when(tripRepository.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(planned));
        when(deliveryRequirementRepository.findByIdAndCompanyIdForUpdate(20L, 1L)).thenReturn(Optional.of(requirement));
        when(cargoPackageRepository.findIdsByRequirementId(20L)).thenReturn(List.of(31L));
        when(cargoPackageRepository.findAllByIdForUpdate(List.of(31L))).thenReturn(List.of(pkg));
        when(deliveryRequirementRepository.countOtherAssignedPackageLinks(List.of(31L), 20L)).thenReturn(0L);
        when(deliveryStopRepository.existsByDeliveryRequirementIdAndTrip_StatusNot(20L, TripStatus.CANCELLED))
                .thenReturn(false);
        when(deliveryStopRepository.findMaxStopSequenceByTripId(10L)).thenReturn(2);
        when(deliveryStopRepository.save(any(DeliveryStop.class))).thenAnswer(call -> call.getArgument(0));

        TripStopResponse stop = service.assignRequirementToTrip(10L, 20L);

        assertEquals(DeliveryStopStatus.PENDING, stop.status());
        assertEquals(3, stop.stopSequence());
        verify(tripStatusService).invalidateRoute(planned, 9L);
    }
}
