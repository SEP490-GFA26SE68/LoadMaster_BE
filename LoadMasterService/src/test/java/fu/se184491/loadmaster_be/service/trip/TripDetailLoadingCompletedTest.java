package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.optimization.LoadingExecution;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import fu.se184491.loadmaster_be.service.trip.impl.TripServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Chi tiết chuyến nói kho đã xếp xong chưa, theo phiên xếp mới nhất của chuyến. */
@ExtendWith(MockitoExtension.class)
class TripDetailLoadingCompletedTest {

    @Mock TripRepository trips;
    @Mock CurrentUserService currentUser;
    @Mock DeliveryStopRepository stops;
    @Mock LoadingExecutionRepository loadingExecutions;

    @Mock private fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs supersededLoadJobs;
    @InjectMocks TripServiceImpl service;

    private boolean loadingCompleted(TripStatus status) {
        User driver = User.builder().id(7L).userRoleType(UserRole.DRIVER).build();
        when(currentUser.getCurrentCompanyId()).thenReturn(1L);
        when(currentUser.getCurrentUser()).thenReturn(driver);
        when(trips.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(Trip.builder().id(10L).status(status)
                .driver(driver).createdByDispatcher(driver).vehicle(Vehicle.builder().id(1L).build()).build()));
        when(stops.findByTripIdWithRequirementOrderByStopSequenceAsc(10L)).thenReturn(List.of());
        return service.getTripDetail(10L).loadingCompleted();
    }

    private void latestSession(LoadingExecutionStatus status) {
        when(loadingExecutions.findLatestByTripIds(List.of(10L)))
                .thenReturn(List.of(LoadingExecution.builder().status(status).build()));
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"LOADING", "IN_TRANSIT", "DELIVERED"})
    void trueOnceTheLatestSessionIsCompleted(TripStatus status) {
        latestSession(LoadingExecutionStatus.COMPLETED);

        assertThat(loadingCompleted(status)).isTrue();
    }

    @Test
    void falseWhileTheTripIsBeingLoadedAgainEvenIfAnEarlierSessionWasCompleted() {
        latestSession(LoadingExecutionStatus.IN_PROGRESS);

        assertThat(loadingCompleted(TripStatus.LOADING)).isFalse();
    }

    @Test
    void falseWithoutAnySession() {
        when(loadingExecutions.findLatestByTripIds(List.of(10L))).thenReturn(List.of());

        assertThat(loadingCompleted(TripStatus.LOADING)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, names = {"DRAFT", "PLANNED", "CANCELLED"})
    void falseWithoutReadingSessionsWhenTheTripIsNotLoading(TripStatus status) {
        assertThat(loadingCompleted(status)).isFalse();
        verifyNoInteractions(loadingExecutions);
    }
}
