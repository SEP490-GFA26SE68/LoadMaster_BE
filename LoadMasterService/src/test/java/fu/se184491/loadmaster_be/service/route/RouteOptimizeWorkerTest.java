package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationResult;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationRunResponse;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizationJob;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.RouteOptimizationUnavailableException;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizationJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RouteOptimizeWorkerTest {

    @Mock private RouteOptimizationJobRepository jobRepository;
    @Mock private RouteOptimizationJobService jobService;
    @Mock private RouteOptimizationService routeOptimizationService;
    @Mock private RouteOptimizeJobSupport jobSupport;

    private RouteOptimizeWorker worker;
    private Trip trip;
    private List<DeliveryStop> stops;
    private RouteOptimizationJob job;

    @BeforeEach
    void setUp() {
        worker = new RouteOptimizeWorker(jobRepository, jobService, routeOptimizationService, jobSupport);
        trip = Trip.builder()
                .id(10L)
                .originLatitude(new BigDecimal("10.8500000"))
                .originLongitude(new BigDecimal("106.7700000"))
                .build();
        stops = List.of(
                DeliveryStop.builder().id(1L).stopSequence(1)
                        .latitude(new BigDecimal("10.7700000")).longitude(new BigDecimal("106.7000000")).build()
        );
        job = RouteOptimizationJob.builder()
                .jobUuid("job-1")
                .trip(trip)
                .companyId(1L)
                .requestedByUserId(9L)
                .status(RouteOptimizationJobStatus.PENDING)
                .stopFingerprint(RouteStopFingerprint.of(trip, stops))
                .attemptCount(0)
                .build();
    }

    @Test
    void goongFailureMarksRetryAndDoesNotComplete() {
        when(jobRepository.findByJobUuidWithTrip("job-1")).thenReturn(Optional.of(job));
        when(jobSupport.claimRunning("job-1")).thenReturn(true);
        when(jobService.prepare(1L, 10L)).thenReturn(new RouteOptimizationJobService.PreparedTrip(trip, stops));
        when(routeOptimizationService.optimizeRoute(1L, 10L, 9L))
                .thenThrow(new RouteOptimizationUnavailableException(new RuntimeException("Goong down")));

        worker.execute("job-1");

        verify(jobSupport).markRetryOrFailed("job-1");
        verify(jobSupport, never()).markCompleted(any(), any());
    }

    @Test
    void successPersistsRunIdOnJob() {
        when(jobRepository.findByJobUuidWithTrip("job-1")).thenReturn(Optional.of(job));
        when(jobSupport.claimRunning("job-1")).thenReturn(true);
        when(jobService.prepare(1L, 10L)).thenReturn(new RouteOptimizationJobService.PreparedTrip(trip, stops));
        when(routeOptimizationService.optimizeRoute(1L, 10L, 9L)).thenReturn(new RouteOptimizationRunResponse(
                "run-abc", new RouteOptimizationResult.Origin(10.85, 106.77), List.of()));

        worker.execute("job-1");

        verify(jobSupport).markCompleted("job-1", "run-abc");
        verify(jobSupport, never()).markRetryOrFailed(any());
    }

    @Test
    void completedJobIsNotRunAgain() {
        job.setStatus(RouteOptimizationJobStatus.COMPLETED);
        when(jobRepository.findByJobUuidWithTrip("job-1")).thenReturn(Optional.of(job));

        worker.execute("job-1");

        verify(jobSupport, never()).claimRunning(any());
        verify(routeOptimizationService, never()).optimizeRoute(anyLong(), anyLong(), any());
    }

    @Test
    void stopChangeCancelsTheJobInsteadOfCallingGoong() {
        when(jobRepository.findByJobUuidWithTrip("job-1")).thenReturn(Optional.of(job));
        when(jobSupport.claimRunning("job-1")).thenReturn(true);
        DeliveryStop moved = DeliveryStop.builder().id(1L).stopSequence(1)
                .latitude(new BigDecimal("10.9000000")).longitude(new BigDecimal("106.8000000")).build();
        when(jobService.prepare(1L, 10L)).thenReturn(new RouteOptimizationJobService.PreparedTrip(trip, List.of(moved)));

        worker.execute("job-1");

        verify(jobSupport).markCancelled("job-1");
        verify(routeOptimizationService, never()).optimizeRoute(anyLong(), anyLong(), any());
    }
}
