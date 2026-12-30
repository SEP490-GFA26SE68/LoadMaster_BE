package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.customer.CustomerRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.planning.Impl.DeliveryRequirementServiceImpl;
import fu.se184491.loadmaster_be.service.planning.RequirementCargoPriority;
import fu.se184491.loadmaster_be.service.planning.RequirementPackageResolver;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import fu.se184491.loadmaster_be.service.trip.impl.TripServiceImpl;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * State transitions of WF-02 (TC-SM05..SM08): DeliveryRequirement PENDING -> ASSIGNED -> IN_TRIP and CargoPackage
 * PENDING -> PLANNED.
 */
@ExtendWith(MockitoExtension.class)
class CommitmentSmWf02RequirementPackageTest {

    private static final Company COMPANY = Company.builder().id(1L).build();

    private static DeliveryRequirement requirement(DeliveryRequirementStatus status) {
        return DeliveryRequirement.builder().id(20L).company(COMPANY).destination("Quận 7")
                .priority(DeliveryRequirementPriority.NORMAL).status(status).expectedPackageCount(1).build();
    }

    @Nested
    class RequirementService {
        @Mock private DeliveryRequirementRepository deliveryRequirementRepository;
        @Mock private CustomerRepository customerRepository;
        @Mock private DeliveryStopRepository deliveryStopRepository;
        @Mock private AuditLogRepository auditLogRepository;
        @Mock private UserRepository userRepository;
        @Mock private CargoPackageRepository cargoPackageRepository;
        @Mock private RequirementPackageResolver requirementPackageResolver;
        @InjectMocks private DeliveryRequirementServiceImpl service;

        @Test
        @DisplayName("TC-SM05 – DeliveryRequirement: PENDING -> ASSIGNED")
        void tcSm05_pendingRequirementBecomesAssigned() {
            DeliveryRequirement pending = requirement(DeliveryRequirementStatus.PENDING);
            when(deliveryRequirementRepository.findByIdAndCompanyId(20L, 1L)).thenReturn(Optional.of(pending));

            assertEquals(DeliveryRequirementStatus.ASSIGNED, service.markAssigned(1L, 20L).getStatus());
            assertEquals(DeliveryRequirementStatus.ASSIGNED, pending.getStatus());
        }

        @Test
        @DisplayName("TC-SM06 – DeliveryRequirement: ASSIGNED -> ASSIGNED again is INVALID_DELIVERY_REQUIREMENT_TRANSITION")
        void tcSm06_assigningTwiceIsRejected() {
            DeliveryRequirement assigned = requirement(DeliveryRequirementStatus.ASSIGNED);
            when(deliveryRequirementRepository.findByIdAndCompanyId(20L, 1L)).thenReturn(Optional.of(assigned));

            AppException error = assertThrows(AppException.class, () -> service.markAssigned(1L, 20L));

            assertEquals(ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION, error.getErrorCode());
            assertEquals(DeliveryRequirementStatus.ASSIGNED, assigned.getStatus());
        }

        @Test
        @DisplayName("TC-SM08 – DeliveryRequirement: PENDING -> IN_TRIP (skipping ASSIGNED) is rejected")
        void tcSm08_pendingCannotSkipToInTrip() {
            DeliveryRequirement pending = requirement(DeliveryRequirementStatus.PENDING);
            when(deliveryRequirementRepository.findByIdAndCompanyId(20L, 1L)).thenReturn(Optional.of(pending));

            AppException error = assertThrows(AppException.class, () -> service.markInTrip(1L, 20L));

            assertEquals(ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION, error.getErrorCode());
            assertEquals(DeliveryRequirementStatus.PENDING, pending.getStatus());
        }
    }

    @Nested
    class TripAssignment {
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

        @Test
        @DisplayName("TC-SM07 – CargoPackage: PENDING -> PLANNED when its requirement is put on a trip")
        void tcSm07_receivedPackageBecomesPlanned() {
            CargoPackage pkg = CargoPackage.builder().id(31L).company(COMPANY).status(PackageStatus.PENDING).build();
            DeliveryRequirement pending = requirement(DeliveryRequirementStatus.PENDING);
            pending.setPackages(new LinkedHashSet<>(List.of(pkg)));
            Trip trip = Trip.builder().id(10L).company(COMPANY).status(TripStatus.DRAFT).build();
            when(currentUserService.getCurrentCompanyId()).thenReturn(1L);
            when(tripRepository.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(trip));
            when(deliveryRequirementRepository.findByIdAndCompanyIdForUpdate(20L, 1L)).thenReturn(Optional.of(pending));
            when(cargoPackageRepository.findIdsByRequirementId(20L)).thenReturn(List.of(31L));
            when(cargoPackageRepository.findAllByIdForUpdate(List.of(31L))).thenReturn(List.of(pkg));
            when(deliveryRequirementRepository.countOtherAssignedPackageLinks(List.of(31L), 20L)).thenReturn(0L);
            when(deliveryStopRepository.existsByDeliveryRequirementIdAndTrip_StatusNot(20L, TripStatus.CANCELLED))
                    .thenReturn(false);
            when(deliveryStopRepository.findMaxStopSequenceByTripId(10L)).thenReturn(0);
            when(deliveryStopRepository.save(any(DeliveryStop.class))).thenAnswer(call -> call.getArgument(0));

            service.assignRequirementToTrip(10L, 20L);

            assertEquals(PackageStatus.PLANNED, pkg.getStatus());
            assertEquals(DeliveryRequirementStatus.ASSIGNED, pending.getStatus());
        }
    }
}
