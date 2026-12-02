package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.cargo.LabelMethod;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.warehouse.StagingMethod;
import fu.se184491.loadmaster_be.dto.request.warehouse.ConfirmPlacementRequest;
import fu.se184491.loadmaster_be.dto.response.warehouse.ConfirmPlacementResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.warehouse.PlacementConfirmation;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.optimization.PackagePlacementRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.warehouse.DeviationRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingDamageRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import fu.se184491.loadmaster_be.repository.warehouse.PlacementConfirmationRepository;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseProgress;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseSessionLookup;
import fu.se184491.loadmaster_be.service.warehouse.Impl.WarehouseServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F-13 Warehouse Step-Order QR Scan: {@link WarehouseServiceImpl#confirmPlacement} checks the scanned label against the
 * package and only accepts the placement whose earlier steps are all handled (INVALID_SEQUENCE_ORDER otherwise).
 */
@ExtendWith(MockitoExtension.class)
class CommitmentF13WarehouseScanTest {

    @Mock private TripRepository tripRepository;
    @Mock private VehicleDepartureEligibility vehicleEligibility;
    @Mock private LoadPlanRepository loadPlanRepository;
    @Mock private LoadingExecutionRepository loadingExecutionRepository;
    @Mock private PackagePlacementRepository packagePlacementRepository;
    @Mock private UserRepository userRepository;
    @Mock private PlacementConfirmationRepository placementConfirmationRepository;
    @Mock private DeviationRepository deviationRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private CurrentUserService currentUserService;
    @Mock private TripStatusService tripStatusService;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private TripPackageResolver tripPackageResolver;
    @Mock private WarehouseProgress warehouseProgress;
    @Mock private LoadingDamageRepository loadingDamageRepository;
    @Mock private VehiclePresenceStore presenceStore;
    @Mock private EntityManager entityManager;
    @InjectMocks private WarehouseServiceImpl service;

    private Trip trip;
    private LoadPlan plan;

    @BeforeEach
    void setUp() {
        Company company = Company.builder().id(1L).build();
        User worker = User.builder().id(9L).company(company).build();
        trip = Trip.builder().id(10L).company(company).tripCode("TRIP-10").status(TripStatus.LOADING)
                .vehicle(Vehicle.builder().id(3L).build()).build();
        plan = LoadPlan.builder().id(50L).approved(true).build();
        plan.setJob(OptimizationJob.builder().trip(trip).build());
        WarehouseSessionLookup lookup = new WarehouseSessionLookup(currentUserService, tripRepository, loadPlanRepository,
                loadingExecutionRepository, packagePlacementRepository, placementConfirmationRepository,
                deviationRepository, tripPackageResolver, warehouseProgress, auditLogRepository);
        ReflectionTestUtils.setField(lookup, "entityManager", entityManager);
        ReflectionTestUtils.setField(service, "lookup", lookup);
        when(currentUserService.getCurrentUser()).thenReturn(worker);
        lenient().when(tripRepository.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(trip));
        lenient().when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(trip));
        lenient().when(loadPlanRepository.findFirstByJobTripIdAndApprovedTrueOrderByIdDesc(10L)).thenReturn(Optional.of(plan));
        lenient().when(loadingExecutionRepository.existsByLoadPlanIdAndStatus(50L, LoadingExecutionStatus.IN_PROGRESS))
                .thenReturn(true);
        lenient().when(loadingExecutionRepository.findByLoadPlanId(50L)).thenReturn(Optional.of(
                LoadingExecution.builder().id(60L).loadPlan(plan).status(LoadingExecutionStatus.IN_PROGRESS).build()));
    }

    /** Box of step {@code sequence} in the approved plan; its label is {@code PK-<id>} and QR {@code QR-<id>}. */
    private PackagePlacement placement(long id, int sequence) {
        PackagePlacement placement = PackagePlacement.builder().id(id).loadPlan(plan).stepSequence(sequence)
                .cargoPackage(CargoPackage.builder().id(id).company(trip.getCompany()).status(PackageStatus.PLANNED)
                        .packageCode("PK-" + id).qrToken("QR-" + id).build())
                .build();
        lenient().when(packagePlacementRepository.findById(id)).thenReturn(Optional.of(placement));
        return placement;
    }

    private static ConfirmPlacementRequest qr(String code) {
        return new ConfirmPlacementRequest(10L, StagingMethod.QR, code);
    }

    @Test
    @DisplayName("TC-F13-01 – scanning the QR of step 1 confirms it, marks the box LOADED and points to step 2")
    void tcF13_01_inOrderScanIsConfirmedAndNextStepReturned() {
        PackagePlacement first = placement(71L, 1);
        PackagePlacement second = placement(72L, 2);
        when(packagePlacementRepository.findByLoadPlanIdOrderByStepSequenceAsc(50L)).thenReturn(List.of(first, second));
        when(placementConfirmationRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        ConfirmPlacementResponse response = service.confirmPlacement(71L, null, qr("qr-71"));

        assertEquals("CONFIRMED", response.getStatus());
        assertEquals(72L, response.getNextPlacement().getPlacementId());
        assertEquals(PackageStatus.LOADED, first.getCargoPackage().getStatus());
        ArgumentCaptor<PlacementConfirmation> saved = ArgumentCaptor.forClass(PlacementConfirmation.class);
        verify(placementConfirmationRepository).save(saved.capture());
        assertEquals(LabelMethod.QR, saved.getValue().getMethod());
    }

    @Test
    @DisplayName("TC-F13-02 – scanning step 2 while step 1 is not loaded is rejected with INVALID_SEQUENCE_ORDER")
    void tcF13_02_outOfOrderScanIsRejected() {
        PackagePlacement first = placement(71L, 1);
        PackagePlacement second = placement(72L, 2);
        when(packagePlacementRepository.findByLoadPlanIdOrderByStepSequenceAsc(50L)).thenReturn(List.of(first, second));

        AppException error = assertThrows(AppException.class, () -> service.confirmPlacement(72L, null, qr("QR-72")));

        assertEquals(ErrorCode.INVALID_SEQUENCE_ORDER, error.getErrorCode());
        verify(placementConfirmationRepository, never()).save(any());
        assertEquals(PackageStatus.PLANNED, second.getCargoPackage().getStatus());
    }

    @Test
    @DisplayName("TC-F13-03 – the QR of another box is PACKAGE_CODE_MISMATCH; a second scan of a confirmed step is rejected")
    void tcF13_03_wrongLabelAndDoubleScanAreRejected() {
        PackagePlacement only = placement(71L, 1);
        when(packagePlacementRepository.findByLoadPlanIdOrderByStepSequenceAsc(50L)).thenReturn(List.of(only));

        AppException mismatch = assertThrows(AppException.class, () -> service.confirmPlacement(71L, null, qr("QR-72")));
        assertEquals(ErrorCode.PACKAGE_CODE_MISMATCH, mismatch.getErrorCode());

        when(placementConfirmationRepository.existsByPlacementId(71L)).thenReturn(true);
        AppException twice = assertThrows(AppException.class, () -> service.confirmPlacement(71L, null, qr("QR-71")));
        assertEquals(ErrorCode.PLACEMENT_ALREADY_CONFIRMED, twice.getErrorCode());

        verify(placementConfirmationRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F13-04 – boundary: step 2 is accepted as soon as step 1 is confirmed (handled), without other steps")
    void tcF13_04_nextStepAcceptedOnceThePreviousIsHandled() {
        PackagePlacement first = placement(71L, 1);
        PackagePlacement second = placement(72L, 2);
        PackagePlacement third = placement(73L, 3);
        when(packagePlacementRepository.findByLoadPlanIdOrderByStepSequenceAsc(50L)).thenReturn(List.of(first, second, third));
        when(placementConfirmationRepository.existsByPlacementId(org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(call -> Long.valueOf(71L).equals(call.getArgument(0)));
        when(placementConfirmationRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        ConfirmPlacementResponse response = service.confirmPlacement(72L, null, qr("QR-72"));

        assertEquals("CONFIRMED", response.getStatus());
        assertEquals(73L, response.getNextPlacement().getPlacementId());
    }
}
