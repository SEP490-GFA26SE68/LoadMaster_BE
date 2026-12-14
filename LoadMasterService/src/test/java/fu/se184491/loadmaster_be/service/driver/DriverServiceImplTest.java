package fu.se184491.loadmaster_be.service.driver;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.constant.cargo.LabelMethod;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.driver.ArriveStopResponse;
import fu.se184491.loadmaster_be.dto.response.driver.CompleteStopResponse;
import fu.se184491.loadmaster_be.dto.response.driver.ConfirmUnloadResponse;
import fu.se184491.loadmaster_be.dto.response.driver.DriverTripResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.constant.driver.DeliveryIssueKind;
import fu.se184491.loadmaster_be.constant.driver.ManualConfirmStatus;
import fu.se184491.loadmaster_be.entity.driver.DeliveryIssue;
import fu.se184491.loadmaster_be.entity.driver.ManualUnloadConfirmation;
import fu.se184491.loadmaster_be.entity.driver.UnloadConfirmation;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.driver.DeliveryIssueRepository;
import fu.se184491.loadmaster_be.repository.driver.ManualUnloadConfirmationRepository;
import fu.se184491.loadmaster_be.repository.driver.UnloadConfirmationRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.optimization.PackagePlacementRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import fu.se184491.loadmaster_be.service.driver.Impl.DriverServiceImpl;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DriverServiceImplTest {

    @Mock private fu.se184491.loadmaster_be.service.trip.TripDepartureReadiness departureReadiness;
    @Mock private TripRepository tripRepository;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private LoadPlanRepository loadPlanRepository;
    @Mock private PackagePlacementRepository packagePlacementRepository;
    @Mock private CargoPackageRepository cargoPackageRepository;
    @Mock private UnloadConfirmationRepository unloadConfirmationRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private DeliveryRequirementRepository deliveryRequirementRepository;
    @Mock private LoadingExecutionRepository loadingExecutionRepository;
    @Mock private CurrentUserService currentUserService;
    @Mock private TripStatusService tripStatusService;
    @Mock private TripPackageResolver tripPackageResolver;
    @Mock private TripLookupHelper tripLookupHelper;
    @Mock private DeliveryIssueRepository deliveryIssueRepository;
    @Mock private ManualUnloadConfirmationRepository manualConfirmationRepository;
    @Mock private RoutePlanRepository routePlanRepository;

    @InjectMocks
    private DriverServiceImpl service;

    private User driver;
    private Trip trip;

    @BeforeEach
    void setUp() {
        Company company = Company.builder().id(1L).build();
        driver = User.builder().id(8L).company(company).build();
        trip = Trip.builder().id(10L).company(company).driver(driver).status(TripStatus.LOADING).build();
        when(currentUserService.getCurrentUser()).thenReturn(driver);
        lenient().when(departureReadiness.lockAssignedTrip(10L, driver)).thenReturn(trip);
        lenient().when(tripLookupHelper.requireTrip("10", 1L)).thenReturn(trip);
    }


    @Test
    void startTwiceDoesNotTransitionTwice() {
        when(departureReadiness.canStartLocked(trip, driver)).thenReturn(true);
        when(tripStatusService.transitionTo(10L, TripStatus.IN_TRANSIT, 8L)).thenAnswer(invocation -> {
            trip.setStatus(TripStatus.IN_TRANSIT);
            return trip;
        });
        service.startTrip(10L);
        assertThrows(AppException.class, () -> service.startTrip(10L));
        verify(tripStatusService, org.mockito.Mockito.times(1)).transitionTo(10L, TripStatus.IN_TRANSIT, 8L);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(departureReadiness, tripStatusService);
        order.verify(departureReadiness).lockAssignedTrip(10L, driver);
        order.verify(departureReadiness).canStartLocked(trip, driver);
        order.verify(tripStatusService).transitionTo(10L, TripStatus.IN_TRANSIT, 8L);
    }

    @Test
    void listCarriesTheTripNameForTheDriverCard() {
        trip.setTripName("Tuyến Biên Hoà - Vũng Tàu");
        when(tripRepository.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(8L, 1L)).thenReturn(List.of(trip));

        assertEquals("Tuyến Biên Hoà - Vũng Tàu", service.listTrips(null).get(0).getTripName());
    }

    @Test
    void ownTripStaysViewable() {
        trip.setStatus(TripStatus.IN_TRANSIT);

        assertSame(trip, service.requireOwnOrOpenTrip("10"));
    }

    @Test
    void openPlannedTripOfTheSameCompanyIsViewableByAnyDriver() {
        trip.setDriver(null);
        trip.setStatus(TripStatus.PLANNED);

        assertSame(trip, service.requireOwnOrOpenTrip("10"));
    }

    @Test
    void openDraftTripOfTheSameCompanyIsViewableByAnyDriver() {
        trip.setDriver(null);
        trip.setStatus(TripStatus.DRAFT);

        assertSame(trip, service.requireOwnOrOpenTrip("10"));
    }

    @Test
    void tripAssignedToAnotherDriverIsNotViewable() {
        trip.setDriver(User.builder().id(9L).company(trip.getCompany()).build());
        trip.setStatus(TripStatus.PLANNED);

        AppException error = assertThrows(AppException.class, () -> service.requireOwnOrOpenTrip("10"));

        assertEquals(ErrorCode.TRIP_NOT_ASSIGNED_TO_DRIVER, error.getErrorCode());
    }

    @Test
    void openLoadingTripOfTheSameCompanyIsViewableByAnyDriver() {
        trip.setDriver(null);
        trip.setStatus(TripStatus.LOADING);

        assertSame(trip, service.requireOwnOrOpenTrip("10"));
    }

    @Test
    void unassignedTripBeyondClaimableIsNotViewable() {
        trip.setDriver(null);
        trip.setStatus(TripStatus.IN_TRANSIT);

        AppException error = assertThrows(AppException.class, () -> service.requireOwnOrOpenTrip("10"));

        assertEquals(ErrorCode.TRIP_NOT_ASSIGNED_TO_DRIVER, error.getErrorCode());
    }

    @Test
    void listIsScopedByBothPrincipalDriverAndCompanyWithoutDroppingTransitOrHistory() {
        Trip transit = Trip.builder().id(11L).status(TripStatus.IN_TRANSIT).build();
        Trip delivered = Trip.builder().id(12L).status(TripStatus.DELIVERED).build();
        when(tripRepository.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(8L, 1L))
                .thenReturn(List.of(trip, transit, delivered));
        assertEquals(List.of("LOADING", "IN_TRANSIT", "DELIVERED"),
                service.listTrips(null).stream().map(DriverTripResponse::getStatus).toList());
        verify(tripRepository).findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(8L, 1L);
        verify(tripRepository, never()).findByDriver_IdOrderByDepartureTimeDesc(any());
    }

    @Test
    void noCompanyCannotListTrips() {
        driver.setCompany(null);
        assertEquals(ErrorCode.USER_COMPANY_NOT_FOUND,
                assertThrows(AppException.class, () -> service.listTrips(null)).getErrorCode());
    }

    @Test
    void startRequiresCompletedLoading() {
        when(departureReadiness.canStartLocked(trip, driver))
                .thenReturn(false);

        AppException error = assertThrows(AppException.class, () -> service.startTrip(10L));

        assertEquals(ErrorCode.LOADING_NOT_COMPLETED, error.getErrorCode());
        verify(tripStatusService, never()).transitionTo(any(), any(), any());
    }

    @Test
    void startMovesRequirementsIntoTripAndTripInTransit() {
        DeliveryRequirement requirement = DeliveryRequirement.builder()
                .id(20L).status(DeliveryRequirementStatus.ASSIGNED).build();
        when(departureReadiness.canStartLocked(trip, driver))
                .thenReturn(true);
        when(deliveryRequirementRepository.findByTripId(10L)).thenReturn(List.of(requirement));
        when(tripStatusService.transitionTo(10L, TripStatus.IN_TRANSIT, 8L)).thenAnswer(invocation -> {
            trip.setStatus(TripStatus.IN_TRANSIT);
            return trip;
        });

        assertEquals("IN_TRANSIT", service.startTrip(10L).getStatus());
        assertEquals(DeliveryRequirementStatus.IN_TRIP, requirement.getStatus());
        assertNotNull(trip.getDepartedAt());
    }

    @Test
    void anotherDriversTripIsRejected() {
        trip.setDriver(User.builder().id(99L).build());

        AppException error = assertThrows(AppException.class, () -> service.startTrip(10L));

        assertEquals(ErrorCode.TRIP_NOT_ASSIGNED_TO_DRIVER, error.getErrorCode());
    }

    @Test
    void driverIdOfSomeoneElseIsRejected() {
        AppException error = assertThrows(AppException.class, () -> service.listTrips(99L));

        assertEquals(ErrorCode.UNAUTHORIZED, error.getErrorCode());
    }

    @Test
    void unloadBeforeArrivalIsRejected() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).build();
        CargoPackage pkg = CargoPackage.builder().id(1L).trackingBarcode("PK-1").status(PackageStatus.LOADED).build();
        when(cargoPackageRepository.findById(1L)).thenReturn(Optional.of(pkg));
        when(tripPackageResolver.stopOfPackage(pkg)).thenReturn(Optional.of(stop));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));

        AppException error = assertThrows(AppException.class, () -> service.confirmUnload(1L, null));

        assertEquals(ErrorCode.DELIVERY_STOP_NOT_ARRIVED, error.getErrorCode());
        verify(unloadConfirmationRepository, never()).save(any());
        assertEquals(PackageStatus.LOADED, pkg.getStatus());
    }

    @Test
    void unloadFindsStopThroughDeliveryRequirement() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .actualArrival(LocalDateTime.of(2026, 11, 6, 9, 0)).build();
        CargoPackage pkg = CargoPackage.builder().id(1L).trackingBarcode("PK-1").status(PackageStatus.LOADED).build();
        when(cargoPackageRepository.findById(1L)).thenReturn(Optional.of(pkg));
        when(tripPackageResolver.stopOfPackage(pkg)).thenReturn(Optional.of(stop));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
        when(unloadConfirmationRepository.save(any())).thenAnswer(invocation -> {
            UnloadConfirmation saved = invocation.getArgument(0);
            saved.setId(40L);
            return saved;
        });
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(pkg));
        when(unloadConfirmationRepository.countByDeliveryStopId(30L)).thenReturn(1L);

        ConfirmUnloadResponse response = service.confirmUnload(1L, null);

        assertEquals(30L, response.getStopId());
        assertEquals(0, response.getRemainingPackagesCount());
        assertEquals(PackageStatus.DELIVERED, pkg.getStatus());
        ArgumentCaptor<UnloadConfirmation> saved = ArgumentCaptor.forClass(UnloadConfirmation.class);
        verify(unloadConfirmationRepository).save(saved.capture());
        assertEquals(LabelMethod.QR, saved.getValue().getMethod(), "không gửi cách đối chiếu là quét QR");
    }

    @Test
    void unloadByTypedCodeRecordsTheMethod() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .actualArrival(LocalDateTime.of(2026, 11, 6, 9, 0)).build();
        CargoPackage pkg = CargoPackage.builder().id(1L).trackingBarcode("PK-1").status(PackageStatus.LOADED).build();
        when(cargoPackageRepository.findById(1L)).thenReturn(Optional.of(pkg));
        when(tripPackageResolver.stopOfPackage(pkg)).thenReturn(Optional.of(stop));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
        when(unloadConfirmationRepository.save(any())).thenAnswer(invocation -> {
            UnloadConfirmation saved = invocation.getArgument(0);
            saved.setId(40L);
            return saved;
        });
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(pkg));

        service.confirmUnload(1L, null, LabelMethod.CODE);

        ArgumentCaptor<UnloadConfirmation> saved = ArgumentCaptor.forClass(UnloadConfirmation.class);
        verify(unloadConfirmationRepository).save(saved.capture());
        assertEquals(LabelMethod.CODE, saved.getValue().getMethod());
    }

    @Test
    void completingLastStopDeliversTripThroughStatusService() {
        completeLastStop();
    }

    @Test
    void completingInterWarehouseTripWithoutGpsKeepsHomeRegionAndDestination() {
        driver.setRegion(Region.I);
        trip.setRegion(Region.I);
        trip.setDestinationWarehouse(CompanyWarehouse.builder().id(77L).company(trip.getCompany())
                .region(Region.III).isActive(true).build());
        completeLastStop();
        assertEquals(Region.I, driver.getRegion());
        assertEquals(Region.III, trip.getDestinationWarehouse().getRegion());
    }

    private void completeLastStop() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).build();
        CargoPackage pkg = CargoPackage.builder().id(1L).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(pkg));
        when(unloadConfirmationRepository.findConfirmedPackageIds(List.of(1L))).thenReturn(List.of(1L));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.empty());
        when(tripStatusService.transitionTo(10L, TripStatus.DELIVERED, 8L)).thenAnswer(invocation -> {
            trip.setStatus(TripStatus.DELIVERED);
            return trip;
        });

        CompleteStopResponse response = service.completeStop(30L, 8L);

        assertTrue(response.getTripCompleted());
        assertEquals("DELIVERED", response.getTripStatus());
        assertEquals(DeliveryStopStatus.COMPLETED, stop.getStatus());
        assertNotNull(stop.getCompletedAt());
        assertNotNull(trip.getCompletedAt());
    }

    @Test
    void deliveredTripsCarryCompletionTime() {
        LocalDateTime recorded = LocalDateTime.of(2026, 11, 6, 15, 30);
        LocalDateTime lastArrival = LocalDateTime.of(2026, 11, 5, 16, 10);
        Trip done = Trip.builder().id(12L).company(trip.getCompany()).driver(driver).status(TripStatus.DELIVERED).completedAt(recorded).build();
        Trip older = Trip.builder().id(13L).company(trip.getCompany()).driver(driver).status(TripStatus.DELIVERED).build();
        when(tripRepository.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(8L, 1L)).thenReturn(List.of(trip, done, older));
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of());
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(12L)).thenReturn(List.of());
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(13L)).thenReturn(List.of(
                DeliveryStop.builder().id(40L).trip(older).stopSequence(1).actualArrival(lastArrival.minusHours(2)).build(),
                DeliveryStop.builder().id(41L).trip(older).stopSequence(2).actualArrival(lastArrival).build()));

        List<DriverTripResponse> trips = service.listTrips(null);

        assertNull(trips.get(0).getCompletedAt());
        assertEquals(recorded, trips.get(1).getCompletedAt());
        assertEquals(lastArrival, trips.get(2).getCompletedAt());
    }

    @Test
    void completingStopLeavesNextStopPendingUntilDriverArrives() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).actualArrival(LocalDateTime.now()).build();
        DeliveryStop next = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2)
                .status(DeliveryStopStatus.PENDING).build();
        CargoPackage pkg = CargoPackage.builder().id(1L).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(pkg));
        when(unloadConfirmationRepository.findConfirmedPackageIds(List.of(1L))).thenReturn(List.of(1L));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(next));

        CompleteStopResponse response = service.completeStop(30L, 8L);

        assertEquals(31L, response.getNextStopId());
        assertEquals(DeliveryStopStatus.PENDING, next.getStatus());
        assertNull(next.getActualArrival());
    }

    @Test
    void legacyPickupStopWithoutPackagesCanStillBeArrivedAndCompleted() {
        // Nhận hàng dọc đường đã bỏ: điểm PICKUP chưa hoàn tất của chuyến cũ là điểm không có kiện, tài xế vẫn đi tiếp được
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop legacy = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).stopName("Điểm nhận cũ")
                .stopType(fu.se184491.loadmaster_be.constant.trip.DeliveryStopType.PICKUP)
                .status(DeliveryStopStatus.PENDING).build();
        DeliveryStop next = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2)
                .status(DeliveryStopStatus.PENDING).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(legacy));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(legacy));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of());

        ArriveStopResponse arrived = service.arriveAtStop(30L);
        assertEquals("ARRIVED", arrived.getStatus());

        var current = service.getCurrentStop(10L);
        assertEquals(30L, current.getStopId());
        assertEquals("PICKUP", current.getStopType());
        assertTrue(current.getPackages().isEmpty());

        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(next));
        CompleteStopResponse completed = service.completeStop(30L, 8L);

        assertEquals(DeliveryStopStatus.COMPLETED, legacy.getStatus());
        assertNotNull(legacy.getCompletedAt());
        assertEquals(31L, completed.getNextStopId());
        assertFalse(completed.getTripCompleted());
    }

    @Test
    void listTripsFlagsLoadingCompletedTrips() {
        Trip waiting = Trip.builder().id(11L).company(trip.getCompany()).driver(driver).status(TripStatus.LOADING).build();
        when(tripRepository.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(8L, 1L)).thenReturn(List.of(trip, waiting));
        when(departureReadiness.canStart(trip, driver)).thenReturn(true);
        when(departureReadiness.canStart(waiting, driver)).thenReturn(false);

        List<DriverTripResponse> trips = service.listTrips(null);

        assertEquals(2, trips.size());
        assertEquals("LOADING", trips.get(0).getStatus());
        assertTrue(trips.get(0).getLoadingCompleted());
        assertFalse(trips.get(1).getLoadingCompleted());
    }

    @Test
    void listTripsIncludesPackageWeightDistanceAndEstimatedCompletion() {
        LocalDateTime departure = LocalDateTime.of(2026, 11, 5, 8, 0);
        LocalDateTime lastPlanned = LocalDateTime.of(2026, 11, 5, 10, 30);
        trip.setDepartureTime(departure);
        DeliveryStop stop1 = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).plannedArrival(LocalDateTime.of(2026, 11, 5, 9, 15)).build();
        DeliveryStop stop2 = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2).plannedArrival(lastPlanned).build();
        CargoPackage p1 = CargoPackage.builder().id(1L).actualWeightKg(new BigDecimal("12.5")).build();
        CargoPackage p2 = CargoPackage.builder().id(2L).actualWeightKg(new BigDecimal("17.5")).build();
        RoutePlan plan = RoutePlan.builder().id(5L).trip(trip).isActive(true).planVersion(3).totalDistanceMeters(18500).totalDurationSeconds(5400).build();

        when(tripRepository.findByDriver_IdAndCompany_IdOrderByDepartureTimeDesc(8L, 1L)).thenReturn(List.of(trip));
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of(stop1, stop2));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(p1));
        when(tripPackageResolver.packagesOfStop(31L)).thenReturn(List.of(p2));
        when(routePlanRepository.findByTripIdAndIsActiveTrue(10L)).thenReturn(Optional.of(plan));

        List<DriverTripResponse> trips = service.listTrips(null);

        assertEquals(1, trips.size());
        DriverTripResponse row = trips.get(0);
        assertEquals(2, row.getStopCount());
        assertEquals(2, row.getTotalPackages());
        assertEquals(0, new BigDecimal("30.0").compareTo(row.getTotalWeightKg()));
        assertEquals(18500, row.getTotalDistanceMeters());
        assertEquals(5400, row.getTotalDurationSeconds());
        assertEquals(3, row.getPlanVersion());
        assertEquals(lastPlanned, row.getEstimatedCompletionTime());
    }

    @Test
    void arrivingRecordsActualArrivalAndAuditLog() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).stopName("Biên Hoà").build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));

        ArriveStopResponse response = service.arriveAtStop(30L);

        assertEquals("ARRIVED", response.getStatus());
        assertNotNull(response.getActualArrival());
        assertEquals(DeliveryStopStatus.ARRIVED, stop.getStatus());
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(audit.capture());
        assertEquals("STOP_ARRIVED", audit.getValue().getActionType());
        assertEquals(1L, audit.getValue().getCompanyId());
    }

    /** Request mang giờ thật của việc đã làm lúc mất mạng. */
    private static void occurredAt(LocalDateTime at) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Occurred-At", at.atZone(ZoneId.systemDefault()).toInstant().toString());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void replayedArrivalKeepsTheTimeTheDriverArrived() {
        LocalDateTime arrivedAt = LocalDateTime.now().minusHours(2).withNano(0);
        trip.setStatus(TripStatus.IN_TRANSIT);
        trip.setDepartedAt(arrivedAt.minusHours(1));
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).stopName("Biên Hoà").build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
        occurredAt(arrivedAt);

        service.arriveAtStop(30L);

        assertEquals(arrivedAt, stop.getActualArrival());
    }

    @Test
    void replayedArrivalNeverComesBeforeTheTruckLeft() {
        LocalDateTime departedAt = LocalDateTime.now().minusHours(1).withNano(0);
        trip.setStatus(TripStatus.IN_TRANSIT);
        trip.setDepartedAt(departedAt);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
        occurredAt(departedAt.minusMinutes(3));

        service.arriveAtStop(30L);

        assertEquals(departedAt, stop.getActualArrival());
    }

    @Test
    void replayedUnloadKeepsTheTimeThePackageLeftTheTruck() {
        LocalDateTime arrivedAt = LocalDateTime.now().minusHours(2).withNano(0);
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).actualArrival(arrivedAt).build();
        CargoPackage pkg = CargoPackage.builder().id(1L).trackingBarcode("PK-1").status(PackageStatus.LOADED).build();
        when(cargoPackageRepository.findById(1L)).thenReturn(Optional.of(pkg));
        when(tripPackageResolver.stopOfPackage(pkg)).thenReturn(Optional.of(stop));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
        when(unloadConfirmationRepository.save(any())).thenAnswer(invocation -> {
            UnloadConfirmation saved = invocation.getArgument(0);
            saved.setId(40L);
            return saved;
        });
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(pkg));
        occurredAt(arrivedAt.plusMinutes(12));

        service.confirmUnload(1L, null, LabelMethod.CODE);

        ArgumentCaptor<UnloadConfirmation> saved = ArgumentCaptor.forClass(UnloadConfirmation.class);
        verify(unloadConfirmationRepository).save(saved.capture());
        assertEquals(arrivedAt.plusMinutes(12), saved.getValue().getUnloadedAt());
    }

    @Test
    void replayedLastStopCompletesTheTripAtTheRealTime() {
        LocalDateTime arrivedAt = LocalDateTime.now().minusHours(2).withNano(0);
        LocalDateTime completedAt = arrivedAt.plusMinutes(40);
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).actualArrival(arrivedAt).build();
        CargoPackage pkg = CargoPackage.builder().id(1L).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(pkg));
        when(unloadConfirmationRepository.findConfirmedPackageIds(List.of(1L))).thenReturn(List.of(1L));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.empty());
        when(tripStatusService.transitionTo(10L, TripStatus.DELIVERED, 8L)).thenAnswer(invocation -> {
            trip.setStatus(TripStatus.DELIVERED);
            return trip;
        });
        occurredAt(completedAt);

        service.completeStop(30L, 8L);

        assertEquals(completedAt, stop.getCompletedAt());
        assertEquals(completedAt, trip.getCompletedAt());
        assertEquals(arrivedAt, stop.getActualArrival());
    }

    @Test
    void currentStopCarriesArrivalCodesAndUnloadState() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        LocalDateTime arrivedAt = LocalDateTime.of(2026, 11, 6, 9, 30);
        LocalDateTime unloadedAt = LocalDateTime.of(2026, 11, 6, 9, 40);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).actualArrival(arrivedAt).build();
        CargoPackage done = CargoPackage.builder().id(1L).packageCode("SHIP-1").qrToken("qr-1")
                .trackingBarcode("PK-1").status(PackageStatus.DELIVERED).build();
        CargoPackage waiting = CargoPackage.builder().id(2L).packageCode("SHIP-2").qrToken("qr-2")
                .trackingBarcode("PK-2").status(PackageStatus.LOADED).build();
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(done, waiting));
        when(unloadConfirmationRepository.findByDeliveryStopId(30L)).thenReturn(List.of(
                UnloadConfirmation.builder().id(40L).cargoPackage(done).deliveryStop(stop).unloadedAt(unloadedAt).build()));

        var response = service.getCurrentStop(10L);

        assertEquals(arrivedAt, response.getActualArrival());
        assertEquals("DELIVERY", response.getStopType());
        assertEquals(2, response.getPackages().size());
        var first = response.getPackages().get(0);
        assertEquals("qr-1", first.getQrToken());
        assertEquals("SHIP-1", first.getPackageCode());
        assertEquals("PK-1", first.getTrackingBarcode());
        assertTrue(first.getUnloaded());
        assertEquals(unloadedAt, first.getUnloadedAt());
        var second = response.getPackages().get(1);
        assertFalse(second.getUnloaded());
        assertEquals(null, second.getUnloadedAt());
    }

    @Test
    void arrivingTwiceIsRejected() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .actualArrival(LocalDateTime.now()).status(DeliveryStopStatus.ARRIVED).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));

        AppException error = assertThrows(AppException.class, () -> service.arriveAtStop(30L));

        assertEquals(ErrorCode.DELIVERY_STOP_ALREADY_ARRIVED, error.getErrorCode());
        verify(auditLogRepository, never()).save(any());
    }

    @Test
    void arrivingAtLaterStopIsRejected() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop current = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).build();
        DeliveryStop later = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2).build();
        when(deliveryStopRepository.findById(31L)).thenReturn(Optional.of(later));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(current));

        AppException error = assertThrows(AppException.class, () -> service.arriveAtStop(31L));

        assertEquals(ErrorCode.DELIVERY_STOP_NOT_CURRENT, error.getErrorCode());
    }

    @Test
    void arrivingAtCompletedStopOrBeforeDepartureIsRejected() {
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.COMPLETED).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));

        AppException notInTransit = assertThrows(AppException.class, () -> service.arriveAtStop(30L));
        assertEquals(ErrorCode.GPS_TRIP_NOT_IN_TRANSIT, notInTransit.getErrorCode());

        trip.setStatus(TripStatus.IN_TRANSIT);
        AppException completed = assertThrows(AppException.class, () -> service.arriveAtStop(30L));
        assertEquals(ErrorCode.DELIVERY_STOP_ALREADY_COMPLETED, completed.getErrorCode());
    }

    @Test
    void completingStopWithPendingManualConfirmIsRejected() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(manualConfirmationRepository.countByDeliveryStopIdAndStatus(30L, ManualConfirmStatus.PENDING)).thenReturn(1L);

        AppException error = assertThrows(AppException.class, () -> service.completeStop(30L, null));

        assertEquals(ErrorCode.MANUAL_CONFIRM_PENDING, error.getErrorCode());
        assertEquals(DeliveryStopStatus.ARRIVED, stop.getStatus());
    }

    @Test
    void completingStopStillNeedsUnloadWhenThePackageHasAnIssue() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).build();
        CargoPackage refused = CargoPackage.builder().id(2L).status(PackageStatus.LOADED).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(refused));
        when(unloadConfirmationRepository.findConfirmedPackageIds(List.of(2L))).thenReturn(List.of());

        assertThrows(fu.se184491.loadmaster_be.exception.IncompleteStopException.class, () -> service.completeStop(30L, null));
        assertEquals(PackageStatus.LOADED, refused.getStatus());
        assertEquals(DeliveryStopStatus.ARRIVED, stop.getStatus());
    }

    @Test
    void completingStopDeliversPackagesThatHaveAnIssue() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).build();
        DeliveryStop next = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2)
                .status(DeliveryStopStatus.PENDING).build();
        CargoPackage delivered = CargoPackage.builder().id(1L).build();
        CargoPackage withIssue = CargoPackage.builder().id(2L).status(PackageStatus.DELIVERED).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(delivered, withIssue));
        when(unloadConfirmationRepository.findConfirmedPackageIds(List.of(1L, 2L))).thenReturn(List.of(1L, 2L));
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(next));

        CompleteStopResponse response = service.completeStop(30L, null);

        assertEquals(2, response.getDeliveredCount());
        assertEquals(0, response.getReturnedCount());
        assertEquals(PackageStatus.DELIVERED, withIssue.getStatus());
        assertEquals(DeliveryStopStatus.COMPLETED, stop.getStatus());
        assertEquals(31L, response.getNextStopId());
    }

    @Test
    void completingStopStillNeedsPackagesWithoutAnIssue() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).build();
        CargoPackage waiting = CargoPackage.builder().id(2L).build();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(waiting));
        when(unloadConfirmationRepository.findConfirmedPackageIds(List.of(2L))).thenReturn(List.of());

        assertThrows(fu.se184491.loadmaster_be.exception.IncompleteStopException.class, () -> service.completeStop(30L, null));
    }

    @Test
    void currentStopCarriesIssueAndManualConfirmState() {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).build();
        CargoPackage refused = CargoPackage.builder().id(1L).status(PackageStatus.LOADED).build();
        CargoPackage rejected = CargoPackage.builder().id(2L).status(PackageStatus.LOADED).build();
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(List.of(refused, rejected));
        when(deliveryIssueRepository.findByDeliveryStopIdOrderByReportedAtAsc(30L)).thenReturn(List.of(
                DeliveryIssue.builder().id(50L).cargoPackage(refused).kind(DeliveryIssueKind.REFUSED).note("Khách không nhận").build()));
        when(manualConfirmationRepository.findByDeliveryStopIdOrderByRequestedAtAsc(30L)).thenReturn(List.of(
                ManualUnloadConfirmation.builder().id(60L).cargoPackage(rejected)
                        .status(ManualConfirmStatus.REJECTED).decisionNote("Quét lại nhãn").build()));

        var response = service.getCurrentStop(10L);

        assertEquals("REFUSED", response.getPackages().get(0).getIssueKind());
        assertEquals("Khách không nhận", response.getPackages().get(0).getIssueNote());
        assertEquals("REJECTED", response.getPackages().get(1).getManualStatus());
        assertEquals("Quét lại nhãn", response.getPackages().get(1).getManualRejectReason());
    }
    @ParameterizedTest
    @ValueSource(ints = {1, 50})
    void completingStopReadsUnloadConfirmationsOnce(int packageCount) {
        trip.setStatus(TripStatus.IN_TRANSIT);
        DeliveryStop stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1)
                .status(DeliveryStopStatus.ARRIVED).build();
        DeliveryStop next = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2)
                .status(DeliveryStopStatus.PENDING).build();
        List<Long> ids = java.util.stream.LongStream.rangeClosed(1, packageCount).boxed().toList();
        List<CargoPackage> packages = ids.stream().map(id -> CargoPackage.builder().id(id).build()).toList();
        when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        when(tripPackageResolver.packagesOfStop(30L)).thenReturn(packages);
        when(unloadConfirmationRepository.findConfirmedPackageIds(ids)).thenReturn(ids);
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(next));

        CompleteStopResponse response = service.completeStop(30L, 8L);

        assertEquals(packageCount, response.getDeliveredCount());
        assertEquals(DeliveryStopStatus.COMPLETED, stop.getStatus());
        verify(unloadConfirmationRepository).findConfirmedPackageIds(ids);
        verify(unloadConfirmationRepository, never()).existsByCargoPackageId(org.mockito.ArgumentMatchers.anyLong());
    }

}
