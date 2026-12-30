package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.dto.request.trip.TripCreateRequest;
import fu.se184491.loadmaster_be.dto.response.trip.TripResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.planning.RequirementCargoPriority;
import fu.se184491.loadmaster_be.service.trip.impl.TripServiceImpl;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Review 3 giai đoạn 5 (_fix/r3/gd5/thiet-ke.md mục 4.2, 4.3; mục 6 điểm 3): không tạo được chuyến với xe bị loại, kể cả
 * gọi thẳng API — tạo kèm {@code requirementIds} với xe quá tải hay xe bận / không ở kho, và gán thêm yêu cầu làm xe quá tải.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TripCreateWithRequirementsTest {

    @Mock TripRepository trips;
    @Mock VehicleDepartureEligibility eligibility;
    @Mock VehicleRepository vehicles;
    @Mock UserRepository users;
    @Mock CurrentUserService current;
    @Mock CompanyWarehouseRepository warehouses;
    @Mock CargoPackageRepository cargo;
    @Mock DeliveryStopRepository stops;
    @Mock DeliveryRequirementRepository requirements;
    @Mock RoutePlanRepository routes;
    @Mock TripStatusService statuses;
    @Mock LoadPlanRepository plans;
    @Mock RequirementCargoPriority priority;
    @Mock TripPackageResolver resolver;
    @Mock private fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs supersededLoadJobs;
    @InjectMocks TripServiceImpl service;

    private final Company company = Company.builder().id(1L).build();

    private static VehicleType type(int payloadKg) {
        return VehicleType.builder().innerLength(400).innerWidth(200).innerHeight(200)
                .doorWidth(200).doorHeight(200).maxPayloadKg(BigDecimal.valueOf(payloadKg)).build();
    }

    private Vehicle vehicle(long id, int payloadKg) {
        return Vehicle.builder().id(id).company(company).region(Region.I).name("Xe " + id).licensePlate("51C-" + id)
                .status(VehicleStatus.AVAILABLE).vehicleType(type(payloadKg)).build();
    }

    private CargoPackage box(long id, double kg) {
        return CargoPackage.builder().id(id).company(company).packageCode("PK-" + id)
                .actualLength(BigDecimal.valueOf(100)).actualWidth(BigDecimal.valueOf(80))
                .actualHeight(BigDecimal.valueOf(60)).actualWeightKg(BigDecimal.valueOf(kg)).build();
    }

    private static TripCreateRequest request(List<Long> requirementIds) {
        return new TripCreateRequest("Chuyến thử", LocalDateTime.of(2026, 12, 23, 8, 0), 3L, null, 101L, 101L,
                requirementIds);
    }

    @BeforeEach
    void fixture() {
        when(current.getCurrentUser()).thenReturn(User.builder().id(7L).company(company).region(Region.I).build());
        when(current.getCurrentCompanyId()).thenReturn(1L);
        CompanyWarehouse warehouse = CompanyWarehouse.builder().id(101L).company(company).region(Region.I).isActive(true)
                .latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build();
        when(warehouses.findByIdAndCompanyId(101L, 1L)).thenReturn(Optional.of(warehouse));
        when(requirements.findByIdAndCompanyId(20L, 1L))
                .thenReturn(Optional.of(DeliveryRequirement.builder().id(20L).company(company).region(Region.I).build()));
        when(requirements.findByIdAndCompanyId(21L, 1L))
                .thenReturn(Optional.of(DeliveryRequirement.builder().id(21L).company(company).region(Region.I).build()));
        when(cargo.findIdsByRequirementId(20L)).thenReturn(List.of(31L, 32L));
        when(cargo.findAllById(List.of(31L, 32L))).thenReturn(List.of(box(31, 400), box(32, 400)));
        when(cargo.findIdsByRequirementId(21L)).thenReturn(List.of(33L));
        when(cargo.findAllById(List.of(33L))).thenReturn(List.of(box(33, 100)));
        when(trips.save(any(Trip.class))).thenAnswer(call -> {
            Trip trip = call.getArgument(0);
            trip.setId(55L);
            return trip;
        });
    }

    @Test
    void overloadedVehicleIsRejectedWithIssuesAndNothingIsCreated() {
        when(eligibility.requireLocked(1L, 101L, 3L, null)).thenReturn(vehicle(3, 500));

        assertThatThrownBy(() -> service.createTrip(request(List.of(20L, 21L))))
                .isInstanceOfSatisfying(AppException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VEHICLE_CANNOT_CARRY_CARGO);
                    @SuppressWarnings("unchecked")
                    var issues = (List<Map<String, Object>>) ((Map<String, Object>) error.getDetails()).get("issues");
                    assertThat(issues).extracting(issue -> issue.get("code")).containsExactly("CARGO_WEIGHT_EXCEEDED");
                });
        verify(trips, never()).save(any());
    }

    @Test
    void busyOrAwayVehicleIsRejectedBeforeAnythingIsRead() {
        // Xe bận chuyến khác / không có mặt ở kho xuất phát: VehicleDepartureEligibility.requireLocked từ chối.
        when(eligibility.requireLocked(1L, 101L, 3L, null))
                .thenThrow(new AppException(ErrorCode.VEHICLE_DEPARTURE_INELIGIBLE));

        assertThatThrownBy(() -> service.createTrip(request(List.of(20L))))
                .isInstanceOfSatisfying(AppException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VEHICLE_DEPARTURE_INELIGIBLE));
        verify(trips, never()).save(any());
        verify(cargo, never()).findIdsByRequirementId(anyLong());
    }

    @Test
    void duplicateOrEmptyRequirementListIsInvalid() {
        when(eligibility.requireLocked(1L, 101L, 3L, null)).thenReturn(vehicle(3, 3000));

        for (List<Long> ids : List.of(List.<Long>of(), List.of(20L, 20L))) {
            assertThatThrownBy(() -> service.createTrip(request(ids)))
                    .isInstanceOfSatisfying(AppException.class,
                            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        }
        verify(trips, never()).save(any());
    }

    @Test
    void requirementOfAnotherCompanyIsNotFound() {
        when(eligibility.requireLocked(1L, 101L, 3L, null)).thenReturn(vehicle(3, 3000));

        assertThatThrownBy(() -> service.createTrip(request(List.of(99L))))
                .isInstanceOfSatisfying(AppException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
        verify(trips, never()).save(any());
    }

    @Test
    void vehicleThatCarriesEverythingCreatesTheTripThenAssignsInOrder() {
        when(eligibility.requireLocked(1L, 101L, 3L, null)).thenReturn(vehicle(3, 3000));
        TripServiceImpl spied = spy(service);
        doReturn(null).when(spied).assignRequirementToTrip(anyLong(), anyLong());

        TripResponse response = spied.createTrip(request(List.of(21L, 20L)));

        assertThat(response.id()).isEqualTo(55L);
        InOrder order = inOrder(trips, spied);
        order.verify(trips).save(any(Trip.class));
        order.verify(spied).assignRequirementToTrip(55L, 21L);
        order.verify(spied).assignRequirementToTrip(55L, 20L);
    }

    @Test
    void withoutRequirementIdsCreationIsUnchanged() {
        when(eligibility.requireLocked(1L, 101L, 3L, null)).thenReturn(vehicle(3, 500));
        TripServiceImpl spied = spy(service);

        spied.createTrip(request(null));

        verify(trips).save(any(Trip.class));
        verify(spied, never()).assignRequirementToTrip(anyLong(), anyLong());
        verify(cargo, never()).findIdsByRequirementId(anyLong());
    }

    // ---- gán thêm yêu cầu vào chuyến có sẵn (G8) ----------------------------------------------------------------------

    private void existingTripWithSmallVehicle() {
        Trip trip = Trip.builder().id(10L).company(company).region(Region.I).status(TripStatus.DRAFT)
                .vehicle(vehicle(3, 500)).build();
        when(trips.findByIdAndCompanyIdForUpdate(10L, 1L)).thenReturn(Optional.of(trip));
        DeliveryRequirement requirement = DeliveryRequirement.builder().id(20L).company(company).region(Region.I)
                .expectedPackageCount(2).destination("Kho khách").build();
        when(requirements.findByIdAndCompanyIdForUpdate(20L, 1L)).thenReturn(Optional.of(requirement));
        when(cargo.findAllByIdForUpdate(List.of(31L, 32L))).thenReturn(List.of(box(31, 400), box(32, 400)));
        when(requirements.countOtherAssignedPackageLinks(anyList(), any())).thenReturn(0L);
        when(stops.findMaxStopSequenceByTripId(10L)).thenReturn(0);
        when(stops.save(any(DeliveryStop.class))).thenAnswer(call -> call.getArgument(0));
        // Sau khi gán, chuyến có 800 kg — quá tải trọng 500 kg của xe.
        when(resolver.packagesOfTrip(10L)).thenReturn(List.of(box(31, 400), box(32, 400)));
    }

    @Test
    void assigningARequirementThatOverloadsTheVehicleIsRejectedWhenTheFlagIsOn() {
        ReflectionTestUtils.setField(service, "packingReview3", true);
        existingTripWithSmallVehicle();

        assertThatThrownBy(() -> service.assignRequirementToTrip(10L, 20L))
                .isInstanceOfSatisfying(AppException.class, error -> {
                    assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VEHICLE_CANNOT_CARRY_CARGO);
                    assertThat(error.getDetails()).isInstanceOf(Map.class);
                });
    }

    @Test
    void assigningKeepsTheOldBehaviourWhenTheFlagIsOff() {
        existingTripWithSmallVehicle();

        service.assignRequirementToTrip(10L, 20L);

        verify(resolver, never()).packagesOfTrip(anyLong());
        verify(plans).markStaleByTripId(10L);
    }
}
