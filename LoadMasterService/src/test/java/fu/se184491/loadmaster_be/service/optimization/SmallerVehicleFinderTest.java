package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.client.OptimizationClient;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationAlgorithm;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationObjective;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.optimization.OptimizationJob;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import fu.se184491.loadmaster_be.support.TestTimeLimits;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Lớp 3 của gợi ý xe (Review 3 giai đoạn 5, G9): Java chọn xe nhỏ hơn liền trước và gửi kèm job Ultimate. */
class SmallerVehicleFinderTest {

    private final TripRepository trips = mock(TripRepository.class);
    private final VehicleRepository vehicles = mock(VehicleRepository.class);
    private final TripPackageResolver resolver = mock(TripPackageResolver.class);
    private final VehicleDepartureEligibility eligibility = mock(VehicleDepartureEligibility.class);
    private final SmallerVehicleFinder finder = new SmallerVehicleFinder(trips, vehicles, resolver, eligibility);
    private final Company company = Company.builder().id(1L).build();
    private Trip trip;

    private Vehicle vehicle(long id, String name, int length, int payloadKg) {
        VehicleType type = VehicleType.builder().id(id).innerLength(length).innerWidth(200).innerHeight(200)
                .doorWidth(200).doorHeight(200).maxPayloadKg(BigDecimal.valueOf(payloadKg)).build();
        return Vehicle.builder().id(id).company(company).region(Region.I).name(name).licensePlate("51C-" + id)
                .status(VehicleStatus.AVAILABLE).vehicleType(type).build();
    }

    private static OptimizationJob job(OptimizationAlgorithm algorithm, Long parentPlanId) {
        return OptimizationJob.builder().jobUuid("job-1").trip(Trip.builder().id(10L).build())
                .algorithmName(algorithm).parentPlanId(parentPlanId).status(OptimizationJobStatus.PENDING).build();
    }

    @BeforeEach
    void fixture() {
        ReflectionTestUtils.setField(finder, "packingReview3", true);
        trip = Trip.builder().id(10L).company(company).region(Region.I).vehicle(vehicle(1, "Hiện tại", 400, 3000))
                .originWarehouse(CompanyWarehouse.builder().id(101L).build()).build();
        when(trips.findById(10L)).thenReturn(Optional.of(trip));
        when(resolver.packagesOfTrip(10L)).thenReturn(List.of(CargoPackage.builder().packageCode("PK-1")
                .actualLength(BigDecimal.valueOf(100)).actualWidth(BigDecimal.valueOf(100))
                .actualHeight(BigDecimal.valueOf(100)).actualWeightKg(BigDecimal.valueOf(800)).build()));
        Vehicle small = vehicle(2, "Nhỏ", 250, 3000);
        Vehicle nextSmaller = vehicle(3, "Liền trước", 350, 3000);
        Vehicle busy = vehicle(4, "Bận", 380, 3000);
        Vehicle tooWeak = vehicle(5, "Yếu", 390, 500);
        Vehicle sameSize = vehicle(6, "Cùng cỡ", 400, 3000);
        Vehicle bigger = vehicle(7, "Lớn", 600, 5000);
        when(vehicles.findByCompanyId(eq(1L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(
                bigger, small, trip.getVehicle(), busy, nextSmaller, tooWeak, sameSize)));
        when(eligibility.eligible(any(Vehicle.class), eq(101L), eq(10L)))
                .thenAnswer(call -> ((Vehicle) call.getArgument(0)).getId() != 4L);
    }

    @Test
    void picksTheLargestFreeVehicleThatIsStrictlySmallerAndCarriesTheCargo() {
        assertThat(finder.forJob(job(OptimizationAlgorithm.EP_DBLF_GA_AI, null))).isEqualTo(3L);
    }

    @Test
    void onlyUltimateJobsWithoutPinsAndWithTheFlagOn() {
        assertThat(finder.forJob(job(OptimizationAlgorithm.EP_DBLF_GA, null))).isNull();
        assertThat(finder.forJob(job(OptimizationAlgorithm.EP_DBLF_GA_AI, 99L))).isNull();
        ReflectionTestUtils.setField(finder, "packingReview3", false);
        assertThat(finder.forJob(job(OptimizationAlgorithm.EP_DBLF_GA_AI, null))).isNull();
    }

    @Test
    void readFailureMeansNoSmallerVehicle() {
        when(resolver.packagesOfTrip(10L)).thenThrow(new IllegalStateException("db"));
        assertThat(finder.forJob(job(OptimizationAlgorithm.EP_DBLF_GA_AI, null))).isNull();
    }

    @Test
    void submissionSendsTheSmallerVehicleOnlyWhenThereIsOne() {
        OptimizationAdmissionService admission = mock(OptimizationAdmissionService.class);
        OptimizationClient client = mock(OptimizationClient.class);
        OptimizationSubmissionService submission = new OptimizationSubmissionService(admission, client,
                TestTimeLimits.sixtySeconds());
        SmallerVehicleFinder stub = mock(SmallerVehicleFinder.class);
        submission.setSmallerVehicles(stub);
        OptimizationJob ultimate = OptimizationJob.builder().jobUuid("job-1").status(OptimizationJobStatus.PENDING).build();
        when(admission.reserve(7L, null, OptimizationObjective.MAX_VOLUME, 60, null, "key")).thenReturn(ultimate);

        when(stub.forJob(ultimate)).thenReturn(3L);
        submission.submitInitial(7L, "key");
        verify(client).createJob(Map.of("trip_id", 7L, "job_uuid", "job-1", "smaller_vehicle_id", 3L));

        when(stub.forJob(ultimate)).thenThrow(new IllegalStateException("boom"));
        submission.submitInitial(7L, "key");
        verify(client).createJob(argThat(request -> !((Map<?, ?>) request).containsKey("smaller_vehicle_id")));
    }

    private Trip plannedThatDay(long id, long vehicleId) {
        return Trip.builder().id(id).tripCode("TRIP-" + id).status(TripStatus.PLANNED)
                .vehicle(vehicle(vehicleId, "Xe", 300, 3000)).departureTime(LocalDateTime.of(2027, 1, 5, 14, 0)).build();
    }

    @Test
    void aFreeSmallerVehicleWinsOverOneBookedThatDay() {
        trip.setDepartureTime(LocalDateTime.of(2027, 1, 5, 8, 0));
        when(trips.findByCompanyIdAndStatus(1L, TripStatus.PLANNED)).thenReturn(List.of(plannedThatDay(20, 3)));
        assertThat(finder.forJob(job(OptimizationAlgorithm.EP_DBLF_GA_AI, null))).isEqualTo(2L);

        when(trips.findByCompanyIdAndStatus(1L, TripStatus.PLANNED))
                .thenReturn(List.of(plannedThatDay(20, 3), plannedThatDay(21, 2)));
        assertThat(finder.forJob(job(OptimizationAlgorithm.EP_DBLF_GA_AI, null))).isEqualTo(3L);
    }
}
