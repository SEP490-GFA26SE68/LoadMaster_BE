package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.route.RouteOptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationJobStatusResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationJobSubmitResponse;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizeRequestedEvent;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizationJob;
import fu.se184491.loadmaster_be.entity.route.RouteOptimizeOutbox;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.exception.MissingCoordinatesException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizationJobRepository;
import fu.se184491.loadmaster_be.repository.route.RouteOptimizeOutboxRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class RouteOptimizationJobService {

    static final List<RouteOptimizationJobStatus> OPEN_STATUSES = List.of(
            RouteOptimizationJobStatus.PENDING,
            RouteOptimizationJobStatus.RUNNING,
            RouteOptimizationJobStatus.RETRY
    );

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final TripRepository tripRepository;
    @Autowired
    private CurrentUserService currentUserService;
    private final DeliveryStopRepository deliveryStopRepository;
    private final TripStatusService tripStatusService;
    private final RouteOptimizationJobRepository jobRepository;
    private final RouteOptimizeOutboxRepository outboxRepository;

    public RouteOptimizationJobService(
            TripRepository tripRepository,
            DeliveryStopRepository deliveryStopRepository,
            TripStatusService tripStatusService,
            RouteOptimizationJobRepository jobRepository,
            RouteOptimizeOutboxRepository outboxRepository
    ) {
        this.tripRepository = tripRepository;
        this.deliveryStopRepository = deliveryStopRepository;
        this.tripStatusService = tripStatusService;
        this.jobRepository = jobRepository;
        this.outboxRepository = outboxRepository;
    }

    @Transactional
    public RouteOptimizationJobSubmitResponse submit(Long companyId, Long tripId, Long actorUserId) {
        PreparedTrip prepared = prepare(companyId, tripId);
        Trip trip = prepared.trip();
        if (trip.getRegion() != null) {
            Region.requireSame(trip.getRegion(), currentUserService.getCurrentUser().getRegion());
        }
        String fingerprint = RouteStopFingerprint.of(prepared.trip(), prepared.stops());
        List<RouteOptimizationJob> openJobs = jobRepository.findByTripIdAndStatusIn(tripId, OPEN_STATUSES);
        if (!openJobs.isEmpty()) {
            RouteOptimizationJob open = openJobs.getFirst();
            if (fingerprint.equals(open.getStopFingerprint())) {
                return new RouteOptimizationJobSubmitResponse(
                        open.getJobUuid(), open.getStatus().name(), "ALREADY_ACCEPTED");
            }
            open.setStatus(RouteOptimizationJobStatus.CANCELLED);
            open.setNextAttemptAt(null);
            open.setFinishedAt(RouteOptimizeJobSupport.nowVn());
            jobRepository.saveAndFlush(open);
        }
        String jobUuid = UUID.randomUUID().toString();
        RouteOptimizationJob job = RouteOptimizationJob.builder()
                .jobUuid(jobUuid)
                .trip(prepared.trip())
                .companyId(companyId)
                .requestedByUserId(actorUserId)
                .status(RouteOptimizationJobStatus.PENDING)
                .stopFingerprint(fingerprint)
                .attemptCount(0)
                .build();
        jobRepository.save(job);
        enqueue(job);
        return new RouteOptimizationJobSubmitResponse(jobUuid, RouteOptimizationJobStatus.PENDING.name(), "ACCEPTED");
    }

    @Transactional(readOnly = true)
    public RouteOptimizationJobStatusResponse getJob(Long companyId, String jobUuid) {
        RouteOptimizationJob job = jobRepository.findByJobUuidAndCompanyId(jobUuid, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.ROUTE_OPTIMIZATION_JOB_NOT_FOUND));
        return toStatus(job);
    }

    @Transactional
    public void enqueueRetry(RouteOptimizationJob job) {
        if (outboxRepository.existsByJobUuidAndPublishedAtIsNull(job.getJobUuid())) {
            return;
        }
        enqueue(job);
    }

    @Transactional
    PreparedTrip prepare(Long companyId, Long tripId) {
        Trip trip = tripRepository.findByIdAndCompanyId(tripId, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
        tripStatusService.lockForTransition(trip.getId());
        if (trip.getStatus() != TripStatus.DRAFT && trip.getStatus() != TripStatus.PLANNED) {
            throw new AppException(ErrorCode.TRIP_NOT_EDITABLE);
        }
        List<DeliveryStop> stops = deliveryStopRepository.findByTripIdWithRequirementOrderByStopSequenceAsc(tripId);
        if (stops.isEmpty()) {
            throw new AppException(ErrorCode.TRIP_HAS_NO_STOPS);
        }
        stops.stream()
                .filter(stop -> stop.getLatitude() == null || stop.getLongitude() == null)
                .findFirst()
                .ifPresent(stop -> {
                    throw new MissingCoordinatesException(stop.getId());
                });
        return new PreparedTrip(trip, stops);
    }

    void enqueue(RouteOptimizationJob job) {
        RouteOptimizeRequestedEvent event = new RouteOptimizeRequestedEvent(
                job.getJobUuid(),
                job.getTrip().getId(),
                job.getCompanyId(),
                Instant.now().toString()
        );
        outboxRepository.save(RouteOptimizeOutbox.builder()
                .jobUuid(job.getJobUuid())
                .tripId(job.getTrip().getId())
                .companyId(job.getCompanyId())
                .payload(writePayload(event))
                .build());
    }

    private String writePayload(RouteOptimizeRequestedEvent event) {
        try {
            return JSON.writeValueAsString(event);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("Cannot write route optimize outbox payload", exception);
        }
    }

    static RouteOptimizationJobStatusResponse toStatus(RouteOptimizationJob job) {
        return new RouteOptimizationJobStatusResponse(
                job.getJobUuid(),
                job.getStatus().name(),
                job.getRunId(),
                job.getFailureCode(),
                job.getNextAttemptAt(),
                job.getAttemptCount() == null ? 0 : job.getAttemptCount()
        );
    }

    record PreparedTrip(Trip trip, List<DeliveryStop> stops) {
    }
}
