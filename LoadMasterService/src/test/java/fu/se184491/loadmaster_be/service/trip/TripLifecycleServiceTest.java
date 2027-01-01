package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.repository.monitoring.TripExceptionRepository;
import org.mockito.ArgumentCaptor;
import fu.se184491.loadmaster_be.dto.request.trip.TripUpdateRequest;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import java.math.BigDecimal;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TripLifecycleServiceTest {

    @Mock private TripRepository tripRepository;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private DeliveryRequirementRepository deliveryRequirementRepository;
    @Mock private VehicleRepository vehicleRepository;
    @Mock private UserRepository userRepository;
    @Mock private CompanyWarehouseRepository companyWarehouseRepository;
    @Mock private LoadingExecutionRepository loadingExecutionRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private CurrentUserService currentUserService;
    @Mock private TripStatusService tripStatusService;
    @Mock private LoadPlanRepository loadPlanRepository;
    @Mock private TripPackageResolver tripPackageResolver;
    @Mock private TripExceptionRepository tripExceptionRepository;

    @Mock private fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility vehicleEligibility;

    @Mock private fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs supersededLoadJobs;
    @InjectMocks
    private TripLifecycleService service;

    private Trip trip;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(vehicleEligibility.requireLocked(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.<Long>any(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.<Long>any())).thenAnswer(i -> {
            Long id=i.getArgument(2);
            return vehicleRepository.findById(id).orElseGet(() -> trip.getVehicle());
        });
        Company company = Company.builder().id(1L).build();
        User dispatcher = User.builder().id(7L).company(company).region(Region.I).build();
        trip = Trip.builder().region(Region.I)
                .id(10L)
                .company(company)
                .vehicle(Vehicle.builder().region(Region.I).id(3L).build())
                .tripName("Chuyến sáng")
                .departureTime(LocalDateTime.of(2026, 11, 6, 8, 0))
                .status(TripStatus.PLANNED)
                .build();
        when(currentUserService.getCurrentUser()).thenReturn(dispatcher);
        when(tripRepository.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(trip));
    }

    @Test
    void cannotSwitchToDriverOutsideTripRegion() {
        var driver = User.builder().id(45L).company(trip.getCompany()).userRoleType(UserRole.DRIVER)
                .region(Region.II).status(UserStatus.ACTIVE).build();
        when(userRepository.lockForAssignment(45L, 1L)).thenReturn(Optional.of(driver));
        var failure = assertThrows(AppException.class, () -> service.updateTrip(10L,
                new TripUpdateRequest(null, null, null, 45L, null, null)));
        assertEquals("DRIVER_REGION_MISMATCH", failure.getErrorCode().name());
        assertNull(trip.getDriver());
    }

    @Test
    void cannotSwitchToDriverWithAnotherUnfinishedTrip() {
        var busy = User.builder().id(45L).company(trip.getCompany()).userRoleType(UserRole.DRIVER)
                .status(UserStatus.ACTIVE).build();
        when(userRepository.lockForAssignment(45L, 1L)).thenReturn(Optional.of(busy));
        when(tripRepository.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(45L, 1L))
                .thenReturn(List.of(Trip.builder().id(98L).driver(busy).status(TripStatus.LOADING).build()));
        var failure = assertThrows(AppException.class, () -> service.updateTrip(10L,
                new TripUpdateRequest(null, null, null, 45L, null, null)));
        assertEquals("DRIVER_TRIP_UNFINISHED", failure.getErrorCode().name());
        assertNull(trip.getDriver());
        verify(tripRepository, never()).save(any());
    }

    @Test
    void dispatcherCannotEditVehicleOfTripInAnotherRegion() {
        trip.setRegion(Region.III);
        currentUserService.getCurrentUser().setRegion(Region.I);
        assertThrows(AppException.class, () -> service.updateTrip(10L,
                new TripUpdateRequest(null, null, 3L, null, null, null)));
    }

    @Test
    void cancelReleasesRequirementsPackagesAndAbortsLoading() {
        trip.setStatus(TripStatus.LOADING);
        CargoPackage loaded = CargoPackage.builder().id(1L).status(PackageStatus.LOADED).build();
        CargoPackage planned = CargoPackage.builder().id(2L).status(PackageStatus.PLANNED).build();
        DeliveryRequirement requirement = requirement(DeliveryRequirementStatus.ASSIGNED, loaded, planned);
        LoadingExecution execution = LoadingExecution.builder()
                .id(5L).status(LoadingExecutionStatus.IN_PROGRESS).build();
        DeliveryStop historyStop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .deliveryRequirement(requirement).build();
        when(deliveryRequirementRepository.findByTripId(10L)).thenReturn(List.of(requirement));
        when(loadingExecutionRepository.findAllByLoadPlanJobTripId(10L)).thenReturn(List.of(execution));
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of(historyStop));

        service.cancelTrip(10L, "Khách huỷ đơn");

        assertEquals(PackageStatus.PENDING, loaded.getStatus());
        assertEquals(PackageStatus.PENDING, planned.getStatus());
        assertEquals(DeliveryRequirementStatus.PENDING, requirement.getStatus());
        assertNull(requirement.getTrip());
        assertNull(historyStop.getDeliveryRequirement());
        verify(deliveryStopRepository).detachOrdersFromStop(30L);
        verify(deliveryStopRepository).detachPlacementsFromStop(30L);
        verify(deliveryStopRepository).detachTripCargoPackagesFromStop(30L);
        assertEquals(LoadingExecutionStatus.ABORTED, execution.getStatus());
        assertEquals("Khách huỷ đơn", trip.getCancelReason());
        assertEquals(TripStatus.LOADING, trip.getCancelledFromStatus());
        verify(tripStatusService).transitionTo(10L, TripStatus.CANCELLED, 7L);
    }

    @Test
    void tripInTransitWithoutUnresolvedExceptionCannotBeCancelled() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        when(tripExceptionRepository.existsByTripIdAndStatusIn(eq(10L), any())).thenReturn(false);

        AppException error = assertThrows(AppException.class, () -> service.cancelTrip(10L, "Hỏng xe"));

        assertEquals(ErrorCode.TRIP_CANCEL_NEEDS_OPEN_EXCEPTION, error.getErrorCode());
        verify(tripStatusService, never()).transitionTo(any(), any(), any());
        verify(deliveryStopRepository, never()).findByTripIdOrderByStopSequenceAsc(any());
    }

    @Test
    void deliveredTripCannotBeCancelled() {
        trip.setStatus(TripStatus.DELIVERED);

        AppException error = assertThrows(AppException.class, () -> service.cancelTrip(10L, "Nhầm"));

        assertEquals(ErrorCode.TRIP_NOT_CANCELLABLE, error.getErrorCode());
        verify(tripStatusService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void cancellingInTransitTripWithOpenExceptionReturnsUndeliveredPackagesAndKeepsRequirements() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        trip.setDriver(User.builder().id(13L).build());
        when(tripExceptionRepository.existsByTripIdAndStatusIn(eq(10L), any())).thenReturn(true);
        DeliveryStop done = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.COMPLETED).build();
        DeliveryStop current = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2)
                .status(DeliveryStopStatus.ARRIVED).build();
        DeliveryStop next = DeliveryStop.builder().id(32L).trip(trip).stopSequence(3).build();
        CargoPackage delivered = CargoPackage.builder().id(1L).status(PackageStatus.DELIVERED).build();
        CargoPackage unloadedAtCurrent = CargoPackage.builder().id(2L).status(PackageStatus.DELIVERED).build();
        CargoPackage onBoardAtCurrent = CargoPackage.builder().id(3L).status(PackageStatus.LOADED).build();
        CargoPackage onBoardLater = CargoPackage.builder().id(4L).status(PackageStatus.LOADED).build();
        DeliveryRequirement requirement = requirement(DeliveryRequirementStatus.IN_TRIP, onBoardLater);
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of(done, current, next));
        when(tripPackageResolver.packagesOfStop(31L)).thenReturn(List.of(unloadedAtCurrent, onBoardAtCurrent));
        when(tripPackageResolver.packagesOfStop(32L)).thenReturn(List.of(onBoardLater));

        service.cancelTrip(10L, "Xe hỏng giữa đường");

        assertEquals(PackageStatus.DELIVERED, delivered.getStatus());
        assertEquals(PackageStatus.RETURNED, unloadedAtCurrent.getStatus());
        assertEquals(PackageStatus.RETURNED, onBoardAtCurrent.getStatus());
        assertEquals(PackageStatus.RETURNED, onBoardLater.getStatus());
        assertEquals(trip, requirement.getTrip());
        assertEquals(DeliveryRequirementStatus.IN_TRIP, requirement.getStatus());
        assertEquals(3, trip.getCancelReturnedCount());
        assertEquals(TripStatus.IN_TRANSIT, trip.getCancelledFromStatus());
        assertEquals("Xe hỏng giữa đường", trip.getCancelReason());
        verify(tripPackageResolver, never()).packagesOfStop(30L);
        verify(deliveryRequirementRepository, never()).findByTripId(any());
        verify(tripStatusService).transitionTo(10L, TripStatus.CANCELLED, 7L);

        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(audit.capture());
        assertEquals("TRIP_CANCELLED", audit.getValue().getActionType());
        assertEquals(3, audit.getValue().getNewValues().get("returned"));
        assertEquals(13L, audit.getValue().getNewValues().get("driverId"));
        assertEquals("IN_TRANSIT", audit.getValue().getOldValues().get("status"));
    }

    @Test
    void cancellingInTransitWithALegacyPickupStopReturnsOnlyRegularPackages() {
        // Nhận hàng dọc đường đã bỏ: điểm PICKUP còn trong dữ liệu cũ là điểm không có kiện, huỷ chuyến không vấp vào nó
        trip.setStatus(TripStatus.IN_TRANSIT);
        when(tripExceptionRepository.existsByTripIdAndStatusIn(eq(10L), any())).thenReturn(true);
        DeliveryStop legacyPickupStop = DeliveryStop.builder().id(40L).trip(trip).stopSequence(2)
                .stopType(fu.se184491.loadmaster_be.constant.trip.DeliveryStopType.PICKUP)
                .status(DeliveryStopStatus.ARRIVED).build();
        DeliveryStop dropStop = DeliveryStop.builder().id(41L).trip(trip).stopSequence(3).build();
        CargoPackage regular = CargoPackage.builder().id(52L).status(PackageStatus.LOADED).build();
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of(legacyPickupStop, dropStop));
        when(tripPackageResolver.packagesOfStop(40L)).thenReturn(List.of());
        when(tripPackageResolver.packagesOfStop(41L)).thenReturn(List.of(regular));

        service.cancelTrip(10L, "Xe hỏng giữa đường");

        assertEquals(PackageStatus.RETURNED, regular.getStatus());
        assertEquals(1, trip.getCancelReturnedCount());
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(audit.capture());
        assertEquals("TRIP_CANCELLED", audit.getValue().getActionType());
    }

    @Test
    void removingRequirementDeletesItsStopAndSendsTripBackToDraft() {
        CargoPackage planned = CargoPackage.builder().id(1L).status(PackageStatus.PLANNED).build();
        DeliveryRequirement requirement = requirement(DeliveryRequirementStatus.ASSIGNED, planned);
        DeliveryStop removed = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).build();
        DeliveryStop kept = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2).build();
        when(deliveryRequirementRepository.findByIdAndCompanyIdForUpdate(20L, 1L))
                .thenReturn(Optional.of(requirement));
        when(deliveryStopRepository.findByTripIdAndDeliveryRequirementId(10L, 20L)).thenReturn(List.of(removed));
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of(kept));

        service.removeRequirementFromTrip(10L, 20L);

        verify(deliveryStopRepository).deleteRouteLegsTouchingStop(30L);
        verify(deliveryStopRepository).detachPlacementsFromStop(30L);
        verify(deliveryStopRepository).delete(removed);
        assertEquals(1, kept.getStopSequence());
        assertEquals(PackageStatus.PENDING, planned.getStatus());
        assertEquals(DeliveryRequirementStatus.PENDING, requirement.getStatus());
        assertNull(requirement.getTrip());
        verify(tripStatusService).invalidateRoute(trip, 7L);
        verify(loadPlanRepository).markStaleByTripId(10L);
    }

    @Test
    void requirementOfAnotherTripCannotBeRemoved() {
        DeliveryRequirement requirement = requirement(DeliveryRequirementStatus.ASSIGNED);
        requirement.setTrip(Trip.builder().id(99L).build());
        when(deliveryRequirementRepository.findByIdAndCompanyIdForUpdate(20L, 1L))
                .thenReturn(Optional.of(requirement));

        AppException error = assertThrows(AppException.class,
                () -> service.removeRequirementFromTrip(10L, 20L));

        assertEquals(ErrorCode.DELIVERY_REQUIREMENT_NOT_IN_TRIP, error.getErrorCode());
        verify(deliveryStopRepository, never()).delete(any());
    }

    @Test
    void removingAllRequirementsReleasesEveryAssignedRequirement() {
        CargoPackage planned = CargoPackage.builder().id(1L).status(PackageStatus.PLANNED).build();
        DeliveryRequirement first = requirement(DeliveryRequirementStatus.ASSIGNED, planned);
        DeliveryRequirement second = requirement(DeliveryRequirementStatus.ASSIGNED);
        second.setId(21L);
        DeliveryStop firstStop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).build();
        DeliveryStop secondStop = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2).build();
        when(deliveryRequirementRepository.findByTripId(10L)).thenReturn(List.of(first, second));
        when(deliveryStopRepository.findByTripIdAndDeliveryRequirementId(10L, 20L)).thenReturn(List.of(firstStop));
        when(deliveryStopRepository.findByTripIdAndDeliveryRequirementId(10L, 21L)).thenReturn(List.of(secondStop));
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of());

        service.removeAllRequirementsFromTrip(10L);

        assertEquals(DeliveryRequirementStatus.PENDING, first.getStatus());
        assertEquals(DeliveryRequirementStatus.PENDING, second.getStatus());
        assertNull(first.getTrip());
        assertNull(second.getTrip());
        verify(deliveryStopRepository).delete(firstStop);
        verify(deliveryStopRepository).delete(secondStop);
        verify(tripStatusService, org.mockito.Mockito.atLeastOnce()).invalidateRoute(trip, 7L);
    }

    @Test
    void changingDepartureTimeInvalidatesRoute() {
        LocalDateTime later = LocalDateTime.of(2026, 11, 6, 13, 0);

        service.updateTrip(10L, new TripUpdateRequest(null, later, null, null, null, null));

        assertEquals(later, trip.getDepartureTime());
        verify(tripStatusService).invalidateRoute(trip, 7L);
    }

    @Test
    void renamingKeepsRoute() {
        service.updateTrip(10L, new TripUpdateRequest("Chuyến chiều", null, null, null, null, null));

        assertEquals("Chuyến chiều", trip.getTripName());
        verify(tripStatusService, never()).invalidateRoute(any(), any());
    }

    @Test
    void changingVehicleMarksPlansStaleButKeepsRoute() {
        Vehicle bigger = vehicle(4L, 1000, 600, 240, 240);
        when(vehicleRepository.findById(4L)).thenReturn(Optional.of(bigger));
        when(tripPackageResolver.packagesOfTrip(10L)).thenReturn(List.of(box("PK-1", 120, 80, 60, 300)));

        service.updateTrip(10L, new TripUpdateRequest(null, null, 4L, null, null, null));

        assertEquals(bigger, trip.getVehicle());
        verify(loadPlanRepository).markStaleByTripId(10L);
        verify(tripStatusService, never()).invalidateRoute(any(), any());
    }

    @Test
    void vehicleTooWeakForCargoIsRejected() {
        when(vehicleRepository.findById(4L)).thenReturn(Optional.of(vehicle(4L, 500, 600, 240, 240)));
        when(tripPackageResolver.packagesOfTrip(10L)).thenReturn(List.of(box("PK-1", 120, 80, 60, 300), box("PK-2", 120, 80, 60, 300)));

        AppException error = assertThrows(AppException.class,
                () -> service.updateTrip(10L, new TripUpdateRequest(null, null, 4L, null, null, null)));

        assertEquals(ErrorCode.VEHICLE_CANNOT_CARRY_CARGO, error.getErrorCode());
        verify(loadPlanRepository, never()).markStaleByTripId(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void vehicleChangeRejectionCarriesTheIssuesInErrors() {
        // Review 3 giai đoạn 5 (mục 4.3): cùng mã lỗi, thêm errors.issues để màn nói đúng lý do.
        ReflectionTestUtils.setField(service, "packingReview3", true);
        when(vehicleRepository.findById(4L)).thenReturn(Optional.of(vehicle(4L, 500, 600, 240, 240)));
        when(tripPackageResolver.packagesOfTrip(10L)).thenReturn(List.of(box("PK-1", 120, 80, 60, 300), box("PK-2", 120, 80, 60, 300)));

        AppException error = assertThrows(AppException.class,
                () -> service.updateTrip(10L, new TripUpdateRequest(null, null, 4L, null, null, null)));

        assertEquals(ErrorCode.VEHICLE_CANNOT_CARRY_CARGO, error.getErrorCode());
        List<Map<String, Object>> issues = (List<Map<String, Object>>) ((Map<String, Object>) error.getDetails()).get("issues");
        assertEquals("CARGO_WEIGHT_EXCEEDED", issues.get(0).get("code"));
        verify(loadPlanRepository, never()).markStaleByTripId(any());
    }

    @Test
    void packageThatFitsNoOrientationIsRejected() {
        when(vehicleRepository.findById(4L)).thenReturn(Optional.of(vehicle(4L, 5000, 400, 200, 200)));
        when(tripPackageResolver.packagesOfTrip(10L)).thenReturn(List.of(box("PK-LONG", 450, 50, 50, 20)));

        AppException error = assertThrows(AppException.class,
                () -> service.updateTrip(10L, new TripUpdateRequest(null, null, 4L, null, null, null)));

        assertEquals(ErrorCode.VEHICLE_CANNOT_CARRY_CARGO, error.getErrorCode());
    }

    /** Xe chở 1.000 kg nhưng hai nhóm trục chỉ còn nhận 500 kg; hàng của chuyến nặng 600 kg. */
    private void tightAxleVehicleAndCargo() {
        Vehicle tight = vehicle(4L, 1000, 600, 240, 240);
        VehicleType type = tight.getVehicleType();
        type.setFrontAxleX(BigDecimal.valueOf(-100));
        type.setRearAxleX(BigDecimal.valueOf(400));
        type.setFrontAxleLimitKg(BigDecimal.valueOf(1500));
        type.setRearAxleLimitKg(BigDecimal.valueOf(1000));
        type.setEmptyFrontAxleLoadKg(BigDecimal.valueOf(1200));
        type.setEmptyRearAxleLoadKg(BigDecimal.valueOf(800));
        when(vehicleRepository.findById(4L)).thenReturn(Optional.of(tight));
        when(tripPackageResolver.packagesOfTrip(10L)).thenReturn(List.of(box("PK-1", 120, 80, 60, 300), box("PK-2", 120, 80, 60, 300)));
    }

    @Test
    void axleCapacityRejectsVehicleChangeWhenReview3FlagIsOff() {
        tightAxleVehicleAndCargo();

        AppException error = assertThrows(AppException.class,
                () -> service.updateTrip(10L, new TripUpdateRequest(null, null, 4L, null, null, null)));

        assertEquals(ErrorCode.VEHICLE_CANNOT_CARRY_CARGO, error.getErrorCode());
        verify(loadPlanRepository, never()).markStaleByTripId(any());
    }

    @Test
    void axleCapacityNoLongerRejectsVehicleChangeWhenReview3FlagIsOn() {
        ReflectionTestUtils.setField(service, "packingReview3", true);
        tightAxleVehicleAndCargo();

        service.updateTrip(10L, new TripUpdateRequest(null, null, 4L, null, null, null));

        assertEquals(4L, trip.getVehicle().getId());
        verify(loadPlanRepository).markStaleByTripId(10L);
    }

    private Vehicle vehicle(Long id, int payloadKg, int length, int width, int height) {
        VehicleType type = VehicleType.builder()
                .maxPayloadKg(BigDecimal.valueOf(payloadKg))
                .innerLength(length).innerWidth(width).innerHeight(height)
                .build();
        return Vehicle.builder().region(Region.I).id(id).company(trip.getCompany()).status(VehicleStatus.AVAILABLE).vehicleType(type).build();
    }

    private static CargoPackage box(String barcode, double length, double width, double height, double kg) {
        return CargoPackage.builder().trackingBarcode(barcode)
                .actualLength(BigDecimal.valueOf(length)).actualWidth(BigDecimal.valueOf(width))
                .actualHeight(BigDecimal.valueOf(height)).actualWeightKg(BigDecimal.valueOf(kg))
                .build();
    }

    @Test
    void loadingTripCannotBeEdited() {
        trip.setStatus(TripStatus.LOADING);

        AppException error = assertThrows(AppException.class,
                () -> service.updateTrip(10L, new TripUpdateRequest("X", null, null, null, null, null)));

        assertEquals(ErrorCode.TRIP_NOT_EDITABLE, error.getErrorCode());
    }

    private DeliveryRequirement requirement(DeliveryRequirementStatus status, CargoPackage... packages) {
        return DeliveryRequirement.builder()
                .id(20L)
                .status(status)
                .trip(trip)
                .packages(new LinkedHashSet<>(List.of(packages)))
                .build();
    }
}
