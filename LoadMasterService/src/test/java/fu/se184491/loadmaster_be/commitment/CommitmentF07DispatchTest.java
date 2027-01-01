package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.request.trip.TripCreateRequest;
import fu.se184491.loadmaster_be.dto.response.trip.TripStopResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.exception.RequirementPackagesIncompleteException;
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
import fu.se184491.loadmaster_be.service.trip.VehicleCargoFit;
import fu.se184491.loadmaster_be.service.trip.impl.TripServiceImpl;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F-07 Capacity-Aware Vehicle &amp; Driver Dispatch: create a DRAFT trip with an eligible vehicle and a driver, assign
 * delivery requirements to it ({@link TripServiceImpl}), vehicle eligibility ({@link VehicleDepartureEligibility}) and the
 * capacity check of the cargo against the vehicle type ({@link VehicleCargoFit}).
 */
@ExtendWith(MockitoExtension.class)
class CommitmentF07DispatchTest {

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

    private CargoPackage receivedPackage(long id) {
        return CargoPackage.builder().id(id).company(company).status(PackageStatus.PENDING).build();
    }

    private DeliveryRequirement pendingRequirement(int expected, List<CargoPackage> packages) {
        return DeliveryRequirement.builder().id(20L).company(company).destination("Quận 7")
                .destinationLat(new BigDecimal("10.73")).destinationLng(new BigDecimal("106.72"))
                .priority(DeliveryRequirementPriority.NORMAL).status(DeliveryRequirementStatus.PENDING)
                .expectedPackageCount(expected).packages(new LinkedHashSet<>(packages)).build();
    }

    private void stubAssignment(Trip trip, DeliveryRequirement requirement, List<CargoPackage> packages) {
        when(currentUserService.getCurrentCompanyId()).thenReturn(1L);
        when(tripRepository.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(trip));
        when(deliveryRequirementRepository.findByIdAndCompanyIdForUpdate(20L, 1L)).thenReturn(Optional.of(requirement));
        List<Long> ids = packages.stream().map(CargoPackage::getId).toList();
        when(cargoPackageRepository.findIdsByRequirementId(20L)).thenReturn(ids);
        when(cargoPackageRepository.findAllByIdForUpdate(ids)).thenReturn(packages);
        when(deliveryRequirementRepository.countOtherAssignedPackageLinks(ids, 20L)).thenReturn(0L);
    }

    @Test
    @DisplayName("TC-F07-01 – a PENDING requirement with all boxes received is assigned to a DRAFT trip as the next stop")
    void tcF07_01_requirementIsAssignedToDraftTripAsNextStop() {
        Trip trip = Trip.builder().id(10L).company(company).status(TripStatus.DRAFT).build();
        List<CargoPackage> packages = List.of(receivedPackage(31L), receivedPackage(32L));
        DeliveryRequirement requirement = pendingRequirement(2, packages);
        stubAssignment(trip, requirement, packages);
        when(deliveryStopRepository.existsByDeliveryRequirementIdAndTrip_StatusNot(20L, TripStatus.CANCELLED))
                .thenReturn(false);
        when(deliveryStopRepository.findMaxStopSequenceByTripId(10L)).thenReturn(2);
        when(deliveryStopRepository.save(any(DeliveryStop.class))).thenAnswer(call -> call.getArgument(0));

        TripStopResponse stop = service.assignRequirementToTrip(10L, 20L);

        assertEquals(3, stop.stopSequence());
        assertEquals(DeliveryStopStatus.PENDING, stop.status());
        assertEquals("Quận 7", stop.stopName());
        assertEquals(DeliveryRequirementStatus.ASSIGNED, requirement.getStatus());
        assertSame(trip, requirement.getTrip());
        packages.forEach(p -> assertEquals(PackageStatus.PLANNED, p.getStatus()));
        verify(loadPlanRepository).markStaleByTripId(10L);
        verify(tripStatusService, never()).invalidateRoute(any(), any());
    }

    @Test
    @DisplayName("TC-F07-02 – a trip that is already LOADING cannot take new requirements (TRIP_NOT_EDITABLE)")
    void tcF07_02_loadingTripIsNotEditable() {
        Trip trip = Trip.builder().id(10L).company(company).status(TripStatus.LOADING).build();
        when(currentUserService.getCurrentCompanyId()).thenReturn(1L);
        when(tripRepository.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(trip));

        AppException error = assertThrows(AppException.class, () -> service.assignRequirementToTrip(10L, 20L));

        assertEquals(ErrorCode.TRIP_NOT_EDITABLE, error.getErrorCode());
        verify(deliveryRequirementRepository, never()).findByIdAndCompanyIdForUpdate(anyLong(), anyLong());
        verify(deliveryStopRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F07-03 – boundary: 1 of 2 expected boxes received blocks the assignment (REQUIREMENT_PACKAGES_INCOMPLETE)")
    void tcF07_03_missingBoxesBlockTheAssignment() {
        Trip trip = Trip.builder().id(10L).company(company).status(TripStatus.DRAFT).build();
        List<CargoPackage> packages = List.of(receivedPackage(31L));
        DeliveryRequirement requirement = pendingRequirement(2, packages);
        stubAssignment(trip, requirement, packages);

        RequirementPackagesIncompleteException error = assertThrows(RequirementPackagesIncompleteException.class,
                () -> service.assignRequirementToTrip(10L, 20L));

        assertEquals(ErrorCode.REQUIREMENT_PACKAGES_INCOMPLETE, error.getErrorCode());
        assertEquals(1, error.getCounts().get("missingCount"));
        assertEquals(DeliveryRequirementStatus.PENDING, requirement.getStatus());
        verify(deliveryStopRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F07-04 – capacity: cargo equal to the payload fits, 0.01 kg over is CARGO_WEIGHT_EXCEEDED")
    void tcF07_04_payloadBoundaryOfTheVehicleType() {
        VehicleType truck = VehicleType.builder().innerLength(620).innerWidth(235).innerHeight(240)
                .maxPayloadKg(new BigDecimal("5000")).build();
        CargoPackage a = CargoPackage.builder().id(1L).actualWeightKg(new BigDecimal("2500")).build();
        CargoPackage exact = CargoPackage.builder().id(2L).actualWeightKg(new BigDecimal("2500")).build();
        CargoPackage over = CargoPackage.builder().id(3L).actualWeightKg(new BigDecimal("2500.01")).build();

        assertTrue(VehicleCargoFit.issues(truck, List.of(a, exact)).isEmpty());
        List<VehicleCargoFit.Issue> issues = VehicleCargoFit.issues(truck, List.of(a, over));
        assertEquals(List.of("CARGO_WEIGHT_EXCEEDED"), issues.stream().map(VehicleCargoFit.Issue::code).toList());
        assertEquals(0.01, (double) issues.get(0).params().get("overKg"), 1e-9);
    }

    @Test
    @DisplayName("TC-F07-05 – a vehicle still busy on another trip is not eligible (VEHICLE_DEPARTURE_INELIGIBLE)")
    void tcF07_05_busyVehicleIsNotEligible() {
        VehiclePresenceStore store = mock(VehiclePresenceStore.class);
        VehicleDepartureEligibility eligibility = new VehicleDepartureEligibility(store, vehicleRepository, tripRepository,
                currentUserService);
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().region(Region.I).build());
        when(store.warehouseInRegion(4L, 1L, Region.I)).thenReturn(true);
        when(store.lockVehicle(3L, 1L)).thenReturn(Map.of("status", "AVAILABLE", "region", "I"));
        when(store.lockWarehouse(4L, 1L)).thenReturn(true);
        when(store.presence(3L, 1L)).thenReturn(new VehiclePresenceStore.Presence(3L, 1L, 4L, "AT_WAREHOUSE",
                Instant.now(), 9L, "Kho", 1L));
        when(store.busy(3L, null)).thenReturn(true);

        AppException error = assertThrows(AppException.class, () -> eligibility.requireLocked(1L, 4L, 3L, null));

        assertEquals(ErrorCode.VEHICLE_DEPARTURE_INELIGIBLE, error.getErrorCode());
        verify(vehicleRepository, never()).findByIdAndCompanyId(anyLong(), anyLong());
    }

    @Test
    @DisplayName("TC-F07-06 – the selected driver must have the DRIVER role (USER_IS_NOT_DRIVER) and no trip is created")
    void tcF07_06_nonDriverCannotBeAssigned() {
        User dispatcher = User.builder().id(9L).company(company).region(Region.I).build();
        when(currentUserService.getCurrentUser()).thenReturn(dispatcher);
        when(companyWarehouseRepository.findByIdAndCompanyId(4L, 1L)).thenReturn(Optional.of(CompanyWarehouse.builder()
                .id(4L).company(company).region(Region.I).warehouseName("Kho Thủ Đức").latitude(new BigDecimal("10.85"))
                .longitude(new BigDecimal("106.77")).build()));
        when(vehicleEligibility.requireLocked(1L, 4L, 3L, null)).thenReturn(Vehicle.builder().region(Region.I).id(3L).build());
        when(userRepository.lockForAssignment(8L, 1L)).thenReturn(Optional.of(User.builder().id(8L).company(company)
                .userRoleType(UserRole.WAREHOUSE_WORKER).status(UserStatus.ACTIVE).build()));

        AppException error = assertThrows(AppException.class, () -> service.createTrip(
                new TripCreateRequest("Chuyến Q7", LocalDateTime.now().plusHours(2), 3L, 8L, 4L, 4L)));

        assertEquals(ErrorCode.USER_IS_NOT_DRIVER, error.getErrorCode());
        verify(tripRepository, never()).save(any());
    }

    @Test
    void dispatcherOnlySeesDriversInOwnWorkRegion() {
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().company(company)
                .userRoleType(UserRole.DISPATCHER).region(Region.II).build());
        when(userRepository.findByCompanyIdAndUserRoleTypeAndStatus(1L, UserRole.DRIVER, UserStatus.ACTIVE))
                .thenReturn(List.of(User.builder().id(1L).region(Region.I).build(),
                        User.builder().id(2L).region(Region.II).build(), User.builder().id(3L).build()));
        assertEquals(List.of(2L), service.getDrivers().stream().map(d -> d.id()).toList());
    }

    @Test
    void cannotDirectlyAssignDriverFromAnotherRegion() {
        var driver = User.builder().id(8L).company(company).userRoleType(UserRole.DRIVER)
                .status(UserStatus.ACTIVE).region(Region.I).build();
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().id(9L).company(company).region(Region.II).build());
        when(companyWarehouseRepository.findByIdAndCompanyId(4L, 1L)).thenReturn(Optional.of(CompanyWarehouse.builder()
                .id(4L).company(company).region(Region.II).latitude(BigDecimal.ONE).longitude(BigDecimal.TEN).build()));
        when(vehicleEligibility.requireLocked(1L, 4L, 3L, null)).thenReturn(Vehicle.builder().region(Region.II).id(3L).build());
        when(userRepository.lockForAssignment(8L, 1L)).thenReturn(Optional.of(driver));
        var failure = assertThrows(AppException.class, () -> service.createTrip(
                new TripCreateRequest("Chuyến mới", LocalDateTime.now().plusHours(2), 3L, 8L, 4L, 4L)));
        assertEquals("DRIVER_REGION_MISMATCH", failure.getErrorCode().name());
        verify(tripRepository, never()).save(any());
    }

    @Test
    void cannotAssignDriverAlreadyOnDraftEvenWithDifferentDepartureDates() {
        User driver = User.builder().id(8L).company(company).userRoleType(UserRole.DRIVER).status(UserStatus.ACTIVE).build();
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().id(9L).company(company).region(Region.I).build());
        when(companyWarehouseRepository.findByIdAndCompanyId(4L, 1L)).thenReturn(Optional.of(CompanyWarehouse.builder()
                .id(4L).company(company).region(Region.I).latitude(BigDecimal.ONE).longitude(BigDecimal.TEN).build()));
        when(vehicleEligibility.requireLocked(1L, 4L, 3L, null)).thenReturn(Vehicle.builder().region(Region.I).id(3L).build());
        when(userRepository.lockForAssignment(8L, 1L)).thenReturn(Optional.of(driver));
        when(tripRepository.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(8L, 1L))
                .thenReturn(List.of(Trip.builder().driver(driver).status(TripStatus.DRAFT)
                        .departureTime(LocalDateTime.now().plusDays(1)).build()));
        var failure = assertThrows(AppException.class, () -> service.createTrip(
                new TripCreateRequest("Chuyến sau", LocalDateTime.now().plusDays(2), 3L, 8L, 4L, 4L)));
        assertEquals("DRIVER_TRIP_UNFINISHED", failure.getErrorCode().name());
        verify(tripRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F07-07 – an eligible vehicle and an active driver give a new DRAFT trip starting at the warehouse")
    void tcF07_07_eligibleVehicleAndDriverCreateDraftTrip() {
        User dispatcher = User.builder().id(9L).company(company).region(Region.I).build();
        User driver = User.builder().id(8L).company(company).region(Region.I).fullName("Tài xế A")
                .userRoleType(UserRole.DRIVER).status(UserStatus.ACTIVE).build();
        when(currentUserService.getCurrentUser()).thenReturn(dispatcher);
        when(companyWarehouseRepository.findByIdAndCompanyId(4L, 1L)).thenReturn(Optional.of(CompanyWarehouse.builder()
                .id(4L).company(company).region(Region.I).warehouseName("Kho Thủ Đức").latitude(new BigDecimal("10.85"))
                .longitude(new BigDecimal("106.77")).build()));
        when(vehicleEligibility.requireLocked(1L, 4L, 3L, null)).thenReturn(Vehicle.builder().region(Region.I).id(3L).name("Xe 5 tấn").build());
        when(companyWarehouseRepository.findByIdAndCompanyId(8L, 1L)).thenReturn(Optional.of(CompanyWarehouse.builder()
                .id(8L).company(company).region(Region.III).warehouseName("Kho đích")
                .latitude(BigDecimal.ONE).longitude(BigDecimal.TEN).build()));
        when(userRepository.lockForAssignment(8L, 1L)).thenReturn(Optional.of(driver));
        when(tripRepository.save(any(Trip.class))).thenAnswer(call -> call.getArgument(0));

        service.createTrip(new TripCreateRequest(" Chuyến Q7 ", LocalDateTime.now().plusHours(2), 3L, 8L, 4L, 8L));

        ArgumentCaptor<Trip> saved = ArgumentCaptor.forClass(Trip.class);
        verify(tripRepository).save(saved.capture());
        assertEquals(TripStatus.DRAFT, saved.getValue().getStatus());
        assertEquals("Chuyến Q7", saved.getValue().getTripName());
        assertEquals(Region.I, saved.getValue().getRegion());
        assertEquals(Region.III, saved.getValue().getDestinationWarehouse().getRegion());
        assertSame(driver, saved.getValue().getDriver());
        assertEquals(0, new BigDecimal("10.85").compareTo(saved.getValue().getOriginLatitude()));
        assertTrue(saved.getValue().getTripCode().startsWith("TRIP-"));
    }
}
