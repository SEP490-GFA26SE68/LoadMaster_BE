package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.driver.ArriveStopResponse;
import fu.se184491.loadmaster_be.dto.response.driver.CompleteStopResponse;
import fu.se184491.loadmaster_be.dto.response.warehouse.CompleteLoadingResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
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
import fu.se184491.loadmaster_be.repository.warehouse.DeviationRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingDamageRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import fu.se184491.loadmaster_be.repository.warehouse.PlacementConfirmationRepository;
import fu.se184491.loadmaster_be.service.driver.Impl.DriverServiceImpl;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.trip.TripDepartureReadiness;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseProgress;
import fu.se184491.loadmaster_be.service.warehouse.WarehouseSessionLookup;
import fu.se184491.loadmaster_be.service.warehouse.Impl.WarehouseServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** State transitions of WF-05 (TC-SM18, TC-SM19): LoadingExecution and DeliveryStop. TC-SM17/SM20 are in {@link CommitmentSmTripStatusTest}. */
@ExtendWith(MockitoExtension.class)
class CommitmentSmWf05ExecutionTest {

    private static final Company COMPANY = Company.builder().id(1L).build();

    @Nested
    class Loading {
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

        @Test
        @DisplayName("TC-SM18 – LoadingExecution: IN_PROGRESS -> COMPLETED when every step is confirmed; trip stays LOADING")
        void tcSm18_executionCompletesWhenAllStepsAreConfirmed() {
            Trip trip = Trip.builder().id(10L).company(COMPANY).tripCode("TRIP-10").status(TripStatus.LOADING)
                    .vehicle(Vehicle.builder().id(3L).build()).build();
            LoadPlan plan = LoadPlan.builder().id(50L).approved(true).build();
            plan.setJob(OptimizationJob.builder().trip(trip).build());
            LoadingExecution execution = LoadingExecution.builder().id(60L).loadPlan(plan)
                    .status(LoadingExecutionStatus.IN_PROGRESS).build();
            CargoPackage a = CargoPackage.builder().id(1L).company(COMPANY).status(PackageStatus.PLANNED).build();
            CargoPackage b = CargoPackage.builder().id(2L).company(COMPANY).status(PackageStatus.PLANNED).build();
            PackagePlacement p1 = PackagePlacement.builder().id(71L).loadPlan(plan).cargoPackage(a).stepSequence(1).build();
            PackagePlacement p2 = PackagePlacement.builder().id(72L).loadPlan(plan).cargoPackage(b).stepSequence(2).build();
            WarehouseSessionLookup lookup = new WarehouseSessionLookup(currentUserService, tripRepository, loadPlanRepository,
                    loadingExecutionRepository, packagePlacementRepository, placementConfirmationRepository,
                    deviationRepository, tripPackageResolver, warehouseProgress, auditLogRepository);
            ReflectionTestUtils.setField(lookup, "entityManager", entityManager);
            ReflectionTestUtils.setField(service, "lookup", lookup);
            when(currentUserService.getCurrentUser()).thenReturn(User.builder().id(9L).company(COMPANY).build());
            when(tripRepository.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(trip));
            when(loadPlanRepository.findFirstByJobTripIdAndApprovedTrueOrderByIdDesc(10L)).thenReturn(Optional.of(plan));
            when(loadingExecutionRepository.findByLoadPlanId(50L)).thenReturn(Optional.of(execution));
            when(packagePlacementRepository.findByLoadPlanIdOrderByStepSequenceAsc(50L)).thenReturn(List.of(p1, p2));
            when(placementConfirmationRepository.existsByPlacementId(71L)).thenReturn(true);
            when(placementConfirmationRepository.existsByPlacementId(72L)).thenReturn(true);
            when(warehouseProgress.of(10L, 50L)).thenReturn(WarehouseProgress.State.empty());

            CompleteLoadingResponse response = service.completeLoading(10L);

            assertEquals(LoadingExecutionStatus.COMPLETED, execution.getStatus());
            assertNotNull(execution.getCompletedAt());
            assertEquals("COMPLETED", response.getStatus());
            assertEquals("LOADING", response.getTripStatus());
            assertEquals(2, response.getTotalPackages());
            assertEquals(PackageStatus.LOADED, a.getStatus());
            assertEquals(PackageStatus.LOADED, b.getStatus());
            verify(tripStatusService, never()).transitionTo(any(), any(), any());
        }
    }

    @Nested
    class Delivery {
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

        @Test
        @DisplayName("TC-SM19 – DeliveryStop: PENDING -> ARRIVED -> COMPLETED; the next stop stays PENDING, trip stays IN_TRANSIT")
        void tcSm19_stopGoesPendingArrivedCompleted() {
            User driver = User.builder().id(8L).company(COMPANY).build();
            Trip trip = Trip.builder().id(10L).company(COMPANY).driver(driver).status(TripStatus.IN_TRANSIT).build();
            DeliveryStop stop1 = DeliveryStop.builder().id(31L).trip(trip).stopSequence(1)
                    .status(DeliveryStopStatus.PENDING).build();
            DeliveryStop stop2 = DeliveryStop.builder().id(32L).trip(trip).stopSequence(2)
                    .status(DeliveryStopStatus.PENDING).build();
            CargoPackage box = CargoPackage.builder().id(101L).build();
            when(currentUserService.getCurrentUser()).thenReturn(driver);
            when(deliveryStopRepository.findById(31L)).thenReturn(Optional.of(stop1));
            when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                    .thenReturn(Optional.of(stop1), Optional.of(stop2));
            when(tripPackageResolver.packagesOfStop(31L)).thenReturn(List.of(box));
            when(unloadConfirmationRepository.findConfirmedPackageIds(List.of(101L))).thenReturn(List.of(101L));

            ArriveStopResponse arrived = service.arriveAtStop(31L);
            assertEquals("ARRIVED", arrived.getStatus());
            assertEquals(DeliveryStopStatus.ARRIVED, stop1.getStatus());

            CompleteStopResponse completed = service.completeStop(31L, 8L);
            assertEquals("COMPLETED", completed.getStopStatus());
            assertEquals(DeliveryStopStatus.COMPLETED, stop1.getStatus());
            assertEquals(32L, completed.getNextStopId());
            assertEquals(DeliveryStopStatus.PENDING, stop2.getStatus());
            assertFalse(completed.getTripCompleted());
            assertEquals(TripStatus.IN_TRANSIT, trip.getStatus());
            verify(tripStatusService, never()).transitionTo(any(), any(), any());
        }
    }
}
