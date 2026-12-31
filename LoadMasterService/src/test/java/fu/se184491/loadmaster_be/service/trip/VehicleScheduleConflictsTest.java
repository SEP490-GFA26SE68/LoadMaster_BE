package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.trip.ScheduleConflict;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Xe trùng lịch: đã gắn với chuyến Nháp / Đã lập kế hoạch khác xuất phát cùng ngày theo giờ Việt Nam. */
class VehicleScheduleConflictsTest {

    private static final LocalDateTime EIGHT = LocalDateTime.of(2027, 1, 5, 8, 0);

    private static Trip trip(long id, TripStatus status, LocalDateTime departureTime) {
        return Trip.builder().id(id).tripCode("TRIP-" + id).status(status)
                .vehicle(Vehicle.builder().id(3L).build()).departureTime(departureTime).build();
    }

    private static VehicleScheduleConflicts.Schedule schedule(LocalDateTime departureTime, Long ignoredTripId,
                                                              Trip... trips) {
        return VehicleScheduleConflicts.of(departureTime, ignoredTripId, List.of(trips)).forVehicle(3L);
    }

    @Test
    void draftAndPlannedTripsOnTheSameDayConflictEarliestFirst() {
        VehicleScheduleConflicts.Schedule schedule = schedule(EIGHT, null,
                trip(1, TripStatus.PLANNED, EIGHT.withHour(15)), trip(2, TripStatus.DRAFT, EIGHT.withHour(6)));

        assertThat(schedule.conflicting()).isTrue();
        assertThat(schedule.conflicts()).containsExactly(new ScheduleConflict("TRIP-2", EIGHT.withHour(6)),
                new ScheduleConflict("TRIP-1", EIGHT.withHour(15)));
        assertThat(schedule.unknown()).isEmpty();
    }

    @Test
    void anotherDayDoesNotConflict() {
        assertThat(schedule(EIGHT, null, trip(1, TripStatus.PLANNED, EIGHT.plusDays(1)),
                trip(2, TripStatus.PLANNED, EIGHT.minusDays(1)))).isEqualTo(VehicleScheduleConflicts.Schedule.NONE);
    }

    @Test
    void midnightSplitsTheDays() {
        LocalDateTime lastMinute = LocalDateTime.of(2027, 1, 5, 23, 59);
        LocalDateTime midnight = LocalDateTime.of(2027, 1, 6, 0, 0);

        assertThat(schedule(lastMinute, null, trip(1, TripStatus.PLANNED, midnight)).conflicting()).isFalse();
        assertThat(schedule(midnight, null, trip(1, TripStatus.PLANNED, lastMinute)).conflicting()).isFalse();
        assertThat(schedule(lastMinute, null, trip(1, TripStatus.PLANNED, LocalDateTime.of(2027, 1, 5, 0, 0)))
                .conflicting()).isTrue();
    }

    @Test
    void cancelledAndRunningTripsAreIgnored() {
        assertThat(schedule(EIGHT, null, trip(1, TripStatus.CANCELLED, EIGHT), trip(2, TripStatus.DELIVERED, EIGHT),
                trip(3, TripStatus.LOADING, EIGHT))).isEqualTo(VehicleScheduleConflicts.Schedule.NONE);
    }

    @Test
    void theTripBeingEditedIsIgnored() {
        assertThat(schedule(EIGHT, 1L, trip(1, TripStatus.PLANNED, EIGHT)).conflicting()).isFalse();
        assertThat(schedule(EIGHT, 9L, trip(1, TripStatus.PLANNED, EIGHT)).conflicting()).isTrue();
    }

    @Test
    void tripWithoutDepartureTimeIsUnknownAndNotAConflict() {
        VehicleScheduleConflicts.Schedule schedule = schedule(EIGHT, null, trip(1, TripStatus.DRAFT, null));

        assertThat(schedule.conflicting()).isFalse();
        assertThat(schedule.unknown()).containsExactly("TRIP-1");
    }

    @Test
    void onlyTheVehicleOfTheOtherTripConflicts() {
        VehicleScheduleConflicts conflicts = VehicleScheduleConflicts.of(EIGHT, null,
                List.of(trip(1, TripStatus.PLANNED, EIGHT)));

        assertThat(conflicts.forVehicle(4L)).isEqualTo(VehicleScheduleConflicts.Schedule.NONE);
    }

    @Test
    void withoutDepartureTimeNothingIsReadOrReported() {
        TripRepository trips = mock(TripRepository.class);

        assertThat(VehicleScheduleConflicts.load(trips, 1L, null, null).forVehicle(3L))
                .isEqualTo(VehicleScheduleConflicts.Schedule.NONE);
        verifyNoInteractions(trips);
        assertThat(schedule(null, null, trip(1, TripStatus.PLANNED, EIGHT), trip(2, TripStatus.DRAFT, null)))
                .isEqualTo(VehicleScheduleConflicts.Schedule.NONE);
    }

    @Test
    void loadReadsDraftAndPlannedTripsOfTheCompany() {
        TripRepository trips = mock(TripRepository.class);
        when(trips.findByCompanyIdAndStatus(1L, TripStatus.DRAFT)).thenReturn(List.of(trip(1, TripStatus.DRAFT, EIGHT)));
        when(trips.findByCompanyIdAndStatus(1L, TripStatus.PLANNED))
                .thenReturn(List.of(trip(2, TripStatus.PLANNED, EIGHT)));

        assertThat(VehicleScheduleConflicts.load(trips, 1L, EIGHT, null).forVehicle(3L).conflicts())
                .extracting(ScheduleConflict::tripCode).containsExactly("TRIP-1", "TRIP-2");
    }
}
