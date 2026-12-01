package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.cargo.LabelMethod;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.driver.ConfirmUnloadResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.driver.UnloadConfirmation;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.DuplicateUnloadException;
import fu.se184491.loadmaster_be.exception.IncompleteStopException;
import fu.se184491.loadmaster_be.exception.WrongStopException;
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
import fu.se184491.loadmaster_be.service.trip.TripDepartureReadiness;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F-14 Stop Unload QR Scan: {@link DriverServiceImpl#confirmUnload} accepts only boxes of the current stop after arrival,
 * rejects boxes of a later stop ({@link WrongStopException}) and a second unload ({@link DuplicateUnloadException});
 * {@link DriverServiceImpl#completeStop} refuses a stop with boxes still on the truck ({@link IncompleteStopException}).
 */
@ExtendWith(MockitoExtension.class)
class CommitmentF14DriverUnloadTest {

    @Mock private TripDepartureReadiness departureReadiness;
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
    @InjectMocks private DriverServiceImpl service;

    private Trip trip;
    private DeliveryStop stop1;
    private DeliveryStop stop3;

    @BeforeEach
    void setUp() {
        Company company = Company.builder().id(1L).build();
        User driver = User.builder().id(8L).company(company).build();
        trip = Trip.builder().id(10L).company(company).driver(driver).status(TripStatus.IN_TRANSIT).build();
        stop1 = DeliveryStop.builder().id(31L).trip(trip).stopSequence(1).status(DeliveryStopStatus.ARRIVED)
                .actualArrival(LocalDateTime.of(2026, 12, 1, 9, 0)).build();
        stop3 = DeliveryStop.builder().id(33L).trip(trip).stopSequence(3).status(DeliveryStopStatus.PENDING).build();
        when(currentUserService.getCurrentUser()).thenReturn(driver);
    }

    private CargoPackage loadedBoxOf(long id, DeliveryStop stop) {
        CargoPackage pkg = CargoPackage.builder().id(id).company(trip.getCompany()).trackingBarcode("PK-" + id)
                .status(PackageStatus.LOADED).build();
        when(cargoPackageRepository.findById(id)).thenReturn(Optional.of(pkg));
        when(tripPackageResolver.stopOfPackage(pkg)).thenReturn(Optional.of(stop));
        return pkg;
    }

    private void currentStopIs(DeliveryStop stop) {
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(stop));
    }

    @Test
    @DisplayName("TC-F14-01 – scanning a box of the current stop after arrival unloads it (DELIVERED) and counts what is left")
    void tcF14_01_boxOfCurrentStopIsUnloaded() {
        CargoPackage box = loadedBoxOf(101L, stop1);
        CargoPackage other = CargoPackage.builder().id(102L).build();
        currentStopIs(stop1);
        when(unloadConfirmationRepository.save(any())).thenAnswer(call -> {
            UnloadConfirmation saved = call.getArgument(0);
            saved.setId(500L);
            return saved;
        });
        when(tripPackageResolver.packagesOfStop(31L)).thenReturn(List.of(box, other));
        when(unloadConfirmationRepository.countByDeliveryStopId(31L)).thenReturn(1L);

        ConfirmUnloadResponse response = service.confirmUnload(101L, null, LabelMethod.QR);

        assertEquals(31L, response.getStopId());
        assertEquals(1, response.getRemainingPackagesCount());
        assertEquals(PackageStatus.DELIVERED, box.getStatus());
        ArgumentCaptor<UnloadConfirmation> saved = ArgumentCaptor.forClass(UnloadConfirmation.class);
        verify(unloadConfirmationRepository).save(saved.capture());
        assertEquals(LabelMethod.QR, saved.getValue().getMethod());
        assertEquals(stop1, saved.getValue().getDeliveryStop());
    }

    @Test
    @DisplayName("TC-F14-02 – scanning a Stop 3 box while at Stop 1 is rejected with WrongStopException, nothing unloaded")
    void tcF14_02_boxOfALaterStopIsRejected() {
        CargoPackage box = loadedBoxOf(103L, stop3);
        currentStopIs(stop1);

        WrongStopException error = assertThrows(WrongStopException.class,
                () -> service.confirmUnload(103L, null, LabelMethod.QR));

        assertTrue(error.getMessage().contains("Stop 3"));
        assertEquals(PackageStatus.LOADED, box.getStatus());
        verify(unloadConfirmationRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F14-03 – a box already unloaded is rejected with DuplicateUnloadException")
    void tcF14_03_secondUnloadOfTheSameBoxIsRejected() {
        loadedBoxOf(101L, stop1);
        currentStopIs(stop1);
        when(unloadConfirmationRepository.existsByCargoPackageId(101L)).thenReturn(true);

        assertThrows(DuplicateUnloadException.class, () -> service.confirmUnload(101L, null, LabelMethod.QR));

        verify(unloadConfirmationRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F14-04 – boundary: a stop with 1 of 2 boxes still on the truck cannot be completed (IncompleteStopException)")
    void tcF14_04_stopWithBoxesLeftCannotBeCompleted() {
        CargoPackage unloaded = CargoPackage.builder().id(101L).build();
        CargoPackage stillOnTruck = CargoPackage.builder().id(102L).build();
        when(deliveryStopRepository.findById(31L)).thenReturn(Optional.of(stop1));
        when(tripPackageResolver.packagesOfStop(31L)).thenReturn(List.of(unloaded, stillOnTruck));
        when(unloadConfirmationRepository.existsByCargoPackageId(101L)).thenReturn(true);
        when(unloadConfirmationRepository.existsByCargoPackageId(102L)).thenReturn(false);

        IncompleteStopException error = assertThrows(IncompleteStopException.class, () -> service.completeStop(31L, 8L));

        assertTrue(error.getMessage().contains("1 kiện"));
        assertEquals(DeliveryStopStatus.ARRIVED, stop1.getStatus());
        verify(tripStatusService, never()).transitionTo(any(), any(), any());
    }
}
