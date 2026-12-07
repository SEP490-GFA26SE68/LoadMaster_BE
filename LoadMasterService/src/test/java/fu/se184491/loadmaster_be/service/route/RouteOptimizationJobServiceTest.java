package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationJobSubmitResponse;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizationJob;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizeOutbox;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizationJobRepository;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizeOutboxRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RouteOptimizationJobServiceTest {

    @Mock private TripRepository tripRepository;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private TripStatusService tripStatusService;
    @Mock private RouteOptimizationJobRepository jobRepository;
    @Mock private RouteOptimizeOutboxRepository outboxRepository;

    private RouteOptimizationJobService service;
    private Trip trip;
    private List<DeliveryStop> stops;

    @BeforeEach
    void setUp() {
        service = new RouteOptimizationJobService(
                tripRepository, deliveryStopRepository, tripStatusService,
                jobRepository, outboxRepository);
        trip = Trip.builder()
                .id(10L)
                .company(Company.builder().id(1L).build())
                .status(TripStatus.DRAFT)
                .originLatitude(new BigDecimal("10.8500000"))
                .originLongitude(new BigDecimal("106.7700000"))
                .build();
        stops = List.of(
                DeliveryStop.builder().id(1L).stopSequence(1)
                        .latitude(new BigDecimal("10.7700000")).longitude(new BigDecimal("106.7000000")).build(),
                DeliveryStop.builder().id(2L).stopSequence(2)
                        .latitude(new BigDecimal("10.7300000")).longitude(new BigDecimal("106.7200000")).build()
        );
    }

    @Test
    void submitCreatesPendingJobAndOutbox() {
        stubEditableTrip();
        when(jobRepository.findByTripIdAndStatusIn(eq(10L), any())).thenReturn(List.of());
        when(jobRepository.save(any(RouteOptimizationJob.class))).thenAnswer(invocation -> invocation.getArgument(0));

        RouteOptimizationJobSubmitResponse response = service.submit(1L, 10L, 9L);

        assertEquals("PENDING", response.getStatus());
        assertEquals("ACCEPTED", response.getMessageCode());
        ArgumentCaptor<RouteOptimizationJob> jobCaptor = ArgumentCaptor.forClass(RouteOptimizationJob.class);
        verify(jobRepository).save(jobCaptor.capture());
        assertEquals(RouteOptimizationJobStatus.PENDING, jobCaptor.getValue().getStatus());
        assertEquals(RouteStopFingerprint.of(trip, stops), jobCaptor.getValue().getStopFingerprint());
        ArgumentCaptor<RouteOptimizeOutbox> outboxCaptor = ArgumentCaptor.forClass(RouteOptimizeOutbox.class);
        verify(outboxRepository).save(outboxCaptor.capture());
        assertEquals(response.getJobUuid(), outboxCaptor.getValue().getJobUuid());
        assertEquals(10L, outboxCaptor.getValue().getTripId());
    }

    @Test
    void submitReturnsSameJobWhenFingerprintMatches() {
        stubEditableTrip();
        RouteOptimizationJob open = RouteOptimizationJob.builder()
                .jobUuid("same-job")
                .trip(trip)
                .companyId(1L)
                .status(RouteOptimizationJobStatus.RETRY)
                .stopFingerprint(RouteStopFingerprint.of(trip, stops))
                .attemptCount(1)
                .build();
        when(jobRepository.findByTripIdAndStatusIn(eq(10L), any())).thenReturn(new ArrayList<>(List.of(open)));

        RouteOptimizationJobSubmitResponse response = service.submit(1L, 10L, 9L);

        assertEquals("same-job", response.getJobUuid());
        assertEquals("RETRY", response.getStatus());
        assertEquals("ALREADY_ACCEPTED", response.getMessageCode());
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void submitCancelsStaleOpenJobWhenStopsChanged() {
        stubEditableTrip();
        RouteOptimizationJob open = RouteOptimizationJob.builder()
                .jobUuid("old-job")
                .trip(trip)
                .companyId(1L)
                .status(RouteOptimizationJobStatus.PENDING)
                .stopFingerprint("different")
                .attemptCount(0)
                .build();
        when(jobRepository.findByTripIdAndStatusIn(eq(10L), any())).thenReturn(new ArrayList<>(List.of(open)));
        when(jobRepository.saveAndFlush(any(RouteOptimizationJob.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(jobRepository.save(any(RouteOptimizationJob.class))).thenAnswer(invocation -> invocation.getArgument(0));

        RouteOptimizationJobSubmitResponse response = service.submit(1L, 10L, 9L);

        assertEquals("ACCEPTED", response.getMessageCode());
        assertEquals(RouteOptimizationJobStatus.CANCELLED, open.getStatus());
        verify(jobRepository).saveAndFlush(open);
        ArgumentCaptor<RouteOptimizationJob> saved = ArgumentCaptor.forClass(RouteOptimizationJob.class);
        verify(jobRepository).save(saved.capture());
        assertEquals(RouteOptimizationJobStatus.PENDING, saved.getValue().getStatus());
    }

    @Test
    void submitRejectsTripThatIsNotEditable() {
        trip.setStatus(TripStatus.LOADING);
        when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(trip));

        AppException exception = assertThrows(AppException.class, () -> service.submit(1L, 10L, 9L));
        assertEquals(ErrorCode.TRIP_NOT_EDITABLE, exception.getErrorCode());
        verify(jobRepository, never()).save(any());
    }

    private void stubEditableTrip() {
        when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(trip));
        when(deliveryStopRepository.findByTripIdWithRequirementOrderByStopSequenceAsc(10L)).thenReturn(stops);
    }
}
