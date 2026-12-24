package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.exception.InvalidTripStatusTransitionException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import fu.se184491.loadmaster_be.service.trip.TripDepartureReadiness;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Trip state machine of {@link TripStatusService}, the only place that changes {@code Trip.status}:
 * TC-SM12 (WF-03), TC-SM13..SM16 (WF-04) and TC-SM17, TC-SM20 (WF-05).
 */
@ExtendWith(MockitoExtension.class)
class CommitmentSmTripStatusTest {

    @Mock private CurrentUserService currentUserService;
    @Mock private TripDepartureReadiness departureReadiness;
    @Mock private TripRepository tripRepository;
    @Mock private VehicleDepartureEligibility vehicleEligibility;
    @Mock private VehiclePresenceService vehiclePresence;
    @Mock private UserRepository userRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private LoadingExecutionRepository loadingExecutionRepository;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private RoutePlanRepository routePlanRepository;
    @InjectMocks private TripStatusService service;

    private Trip trip(TripStatus status) {
        Trip trip = Trip.builder().id(10L).company(Company.builder().id(1L).build())
                .vehicle(Vehicle.builder().id(3L).build()).status(status).build();
        when(tripRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(trip));
        return trip;
    }

    private void saves() {
        when(tripRepository.save(any(Trip.class))).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    @DisplayName("TC-SM12 – Trip: DRAFT -> CANCELLED is allowed, CANCELLED -> DRAFT is not")
    void tcSm12_draftCanBeCancelledButNotReopened() {
        Trip draft = trip(TripStatus.DRAFT);
        saves();

        assertEquals(TripStatus.CANCELLED, service.transitionTo(10L, TripStatus.CANCELLED, null).getStatus());
        assertThrows(InvalidTripStatusTransitionException.class, () -> service.transitionTo(10L, TripStatus.DRAFT, null));
        assertEquals(TripStatus.CANCELLED, draft.getStatus());
    }

    @Test
    @DisplayName("TC-SM13 – Trip: DRAFT -> PLANNED once the stop order is settled; an optimized route is optional")
    void tcSm13_draftWithStopsBecomesPlannedWithoutARoute() {
        Trip draft = trip(TripStatus.DRAFT);
        when(deliveryStopRepository.countByTripId(10L)).thenReturn(2L);
        saves();

        service.transitionTo(10L, TripStatus.PLANNED, null);

        assertEquals(TripStatus.PLANNED, draft.getStatus());
        verify(auditLogRepository).save(any());
    }

    @Test
    @DisplayName("TC-SM14 – Trip: DRAFT -> PLANNED without any delivery stop is an invalid transition")
    void tcSm14_draftWithoutStopsCannotBePlanned() {
        Trip draft = trip(TripStatus.DRAFT);

        assertThrows(InvalidTripStatusTransitionException.class, () -> service.transitionTo(10L, TripStatus.PLANNED, null));

        assertEquals(TripStatus.DRAFT, draft.getStatus());
        verify(tripRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-SM15 – Trip: DRAFT -> LOADING (skipping PLANNED) is an invalid transition")
    void tcSm15_draftCannotSkipToLoading() {
        Trip draft = trip(TripStatus.DRAFT);

        assertThrows(InvalidTripStatusTransitionException.class, () -> service.transitionTo(10L, TripStatus.LOADING, null));

        assertEquals(TripStatus.DRAFT, draft.getStatus());
        verify(vehicleEligibility, never()).requireLocked(org.mockito.ArgumentMatchers.anyLong(), any(), org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test
    @DisplayName("TC-SM16 – Trip: PLANNED -> DRAFT is allowed (route no longer valid, re-plan)")
    void tcSm16_plannedGoesBackToDraft() {
        Trip planned = trip(TripStatus.PLANNED);
        saves();

        service.transitionTo(10L, TripStatus.DRAFT, null);

        assertEquals(TripStatus.DRAFT, planned.getStatus());
    }

    @Test
    @DisplayName("TC-SM17 – Trip: PLANNED -> LOADING only while a loading execution is IN_PROGRESS")
    void tcSm17_plannedToLoadingNeedsAnOpenLoadingExecution() {
        Trip planned = trip(TripStatus.PLANNED);
        when(loadingExecutionRepository.existsByLoadPlanJobTripIdAndStatus(10L, LoadingExecutionStatus.IN_PROGRESS))
                .thenReturn(false, true);
        saves();

        assertThrows(InvalidTripStatusTransitionException.class, () -> service.transitionTo(10L, TripStatus.LOADING, null));
        assertEquals(TripStatus.PLANNED, planned.getStatus());

        service.transitionTo(10L, TripStatus.LOADING, null);
        assertEquals(TripStatus.LOADING, planned.getStatus());
        verify(vehicleEligibility).requireLocked(1L, null, 3L, 10L);
    }

    @Test
    @DisplayName("TC-SM20 – Trip: IN_TRANSIT -> DELIVERED only when no stop is left un-COMPLETED")
    void tcSm20_inTransitToDeliveredNeedsAllStopsCompleted() {
        Trip inTransit = trip(TripStatus.IN_TRANSIT);
        when(deliveryStopRepository.countByTripId(10L)).thenReturn(3L);
        when(deliveryStopRepository.findFirstByTripIdAndStatusNotOrderByStopSequenceAsc(10L, DeliveryStopStatus.COMPLETED))
                .thenReturn(Optional.of(DeliveryStop.builder().id(33L).stopSequence(3).build()), Optional.empty());
        saves();

        assertThrows(InvalidTripStatusTransitionException.class,
                () -> service.transitionTo(10L, TripStatus.DELIVERED, null));
        assertEquals(TripStatus.IN_TRANSIT, inTransit.getStatus());

        service.transitionTo(10L, TripStatus.DELIVERED, null);
        assertEquals(TripStatus.DELIVERED, inTransit.getStatus());
    }
}
