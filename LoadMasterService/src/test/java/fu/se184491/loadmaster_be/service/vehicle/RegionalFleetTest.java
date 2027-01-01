package fu.se184491.loadmaster_be.service.vehicle;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.request.vehicle.CreateVehicleRequest;
import fu.se184491.loadmaster_be.dto.response.company.CompanyWarehouseResponse;
import fu.se184491.loadmaster_be.dto.response.company.TripDestinationResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleTypeRepository;
import fu.se184491.loadmaster_be.service.company.Impl.CompanyWarehouseServiceImpl;
import fu.se184491.loadmaster_be.service.vehicle.Impl.VehicleServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RegionalFleetTest {
    private final Company company = Company.builder().id(7L).build();
    private final User actor = User.builder().id(3L).company(company).region(Region.I)
            .userRoleType(UserRole.DISPATCHER).status(UserStatus.ACTIVE).build();
    private final CurrentUserService current = mock(CurrentUserService.class);
    private final CompanyWarehouseRepository warehouses = mock(CompanyWarehouseRepository.class);
    private final VehicleRepository vehicles = mock(VehicleRepository.class);
    private final VehicleTypeRepository types = mock(VehicleTypeRepository.class);
    private final VehiclePresenceStore store = mock(VehiclePresenceStore.class);
    private final VehicleType type = VehicleType.builder().id(1L).company(company).build();
    private final CompanyWarehouseServiceImpl warehouseService =
            new CompanyWarehouseServiceImpl(warehouses, null, current, null);
    private final VehicleServiceImpl fleet = new VehicleServiceImpl(vehicles, store, null, types,
            mock(TripRepository.class), current, null, null);

    private CompanyWarehouse warehouse(long id, Region region) {
        return CompanyWarehouse.builder().id(id).company(company).region(region).isActive(true)
                .warehouseName("Kho " + id).latitude(BigDecimal.ONE).longitude(BigDecimal.TEN).build();
    }

    @BeforeEach
    void setup() {
        when(current.getCurrentCompanyId()).thenReturn(7L);
        when(current.getCurrentUser()).thenReturn(actor);
        var all = List.of(warehouse(11, Region.I), warehouse(12, Region.III), warehouse(13, null));
        when(warehouses.findByCompanyIdAndIsActiveTrueOrderByWarehouseNameAsc(7L)).thenReturn(all);
        when(warehouses.findByCompanyIdOrderByIsDefaultDescWarehouseNameAsc(7L)).thenReturn(all);
        when(warehouses.findByIdAndCompanyId(12L, 7L)).thenReturn(Optional.of(all.get(1)));
        when(types.findByIdAndCompanyId(1L, 7L)).thenReturn(Optional.of(type));
        when(vehicles.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void onlyManagerCanSeeAllOperationalWarehouses() {
        for (UserRole role : List.of(UserRole.DISPATCHER, UserRole.WAREHOUSE_WORKER)) {
            actor.setUserRoleType(role);
            for (boolean activeOnly : List.of(true, false)) {
                assertThat(warehouseService.getWarehouses(activeOnly))
                        .extracting(CompanyWarehouseResponse::id).containsExactly(11L);
            }
        }
        actor.setUserRoleType(UserRole.MANAGER);
        actor.setRegion(null);
        assertThat(warehouseService.getWarehouses(false)).hasSize(3);
    }

    @Test
    void warehouseDetailAlsoChecksWorkRegion() {
        assertThatThrownBy(() -> warehouseService.getWarehouse(12L)).isInstanceOf(AppException.class);
    }

    @Test
    void createdVehicleBelongsToDispatchersCompanyAndRegion() {
        fleet.createVehicle(new CreateVehicleRequest("Xe", "51C-12345", 1L));
        var saved = ArgumentCaptor.forClass(Vehicle.class);
        verify(vehicles).save(saved.capture());
        assertThat(saved.getValue().getCompany()).isSameAs(company);
        assertThat(saved.getValue().getRegion()).isEqualTo(Region.I);
    }

    @Test
    void interRegionDestinationOnlyExposesRoutingChoices() {
        assertThat(warehouseService.getTripDestinations())
                .containsExactly(new TripDestinationResponse(11L, "Kho 11", Region.I),
                        new TripDestinationResponse(12L, "Kho 12", Region.III));
        assertThatThrownBy(() -> warehouseService.getWarehouse(12L)).isInstanceOf(AppException.class);
    }

    @Test
    void onlyManagerCanReadAnotherRegionsVehicle() {
        var vehicle = Vehicle.builder().id(4L).company(company).vehicleType(type).region(Region.III).build();
        when(vehicles.findByIdAndCompanyId(4L, 7L)).thenReturn(Optional.of(vehicle));
        assertThatThrownBy(() -> fleet.getVehicleById(4L)).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> fleet.getVehicleConfig(4L)).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> fleet.deleteVehicle(4L)).isInstanceOf(AppException.class);
        actor.setUserRoleType(UserRole.MANAGER);
        actor.setRegion(null);
        assertThat(fleet.getVehicleById(4L).region()).isEqualTo(Region.III);
    }

    @Test
    void missingDispatcherRegionNeverCreatesUnscopedVehicles() {
        actor.setRegion(null);
        assertThatThrownBy(() -> fleet.createVehicle(new CreateVehicleRequest("Xe", "51C-12345", 1L)))
                .isInstanceOf(AppException.class);
    }

    @Test
    void physicallyPresentVehicleFromAnotherRegionCannotBeAssigned() {
        when(store.warehouseInRegion(11, 7, Region.I)).thenReturn(true);
        when(store.lockWarehouse(11, 7)).thenReturn(true);
        when(store.lockVehicle(4, 7)).thenReturn(Map.of("region", "III", "status", "AVAILABLE"));
        when(store.presence(4, 7)).thenReturn(new VehiclePresenceStore.Presence(
                4L, 7L, 11L, "AT_WAREHOUSE", null, null, null, 1));
        when(vehicles.findByIdAndCompanyId(4L, 7L)).thenReturn(Optional.of(Vehicle.builder().id(4L).company(company).region(Region.III).build()));
        var eligibility = new VehicleDepartureEligibility(store, vehicles, mock(TripRepository.class), current);
        assertThatThrownBy(() -> eligibility.requireLocked(7, 11L, 4, null)).isInstanceOf(AppException.class);
    }

    @Test
    void transferCannotMoveAnotherRegionsVehicle() {
        var transfers = mock(VehicleTransferStore.class);
        when(store.lockVehicle(4, 7)).thenReturn(Map.of("region", "III", "status", "AVAILABLE"));
        when(store.lockWarehouse(11, 7)).thenReturn(true);
        when(store.lockWarehouse(12, 7)).thenReturn(true);
        when(store.warehouseInRegion(11, 7, Region.I)).thenReturn(true);
        when(store.warehouseInRegion(12, 7, Region.I)).thenReturn(true);
        when(store.presence(4, 7)).thenReturn(new VehiclePresenceStore.Presence(
                4L, 7L, 11L, "AT_WAREHOUSE", null, null, null, 1));
        var service = new VehicleTransferService(transfers, store, current);
        assertThatThrownBy(() -> service.request(4, 11, 12, "Điều xe", UUID.randomUUID()))
                .isInstanceOf(AppException.class);
    }

    @Test
    void assignedWorkerCanCheckInVehicleFromTheirRegion() {
        actor.setUserRoleType(UserRole.WAREHOUSE_WORKER);
        when(store.warehouse(11, 7)).thenReturn(true);
        when(store.assigned(3, 7, 11)).thenReturn(true);
        when(store.loadingTripFrom(4, 7, 11)).thenReturn(null);
        when(store.lockAssignment(3, 7, 11)).thenReturn(true);
        when(store.lockVehicle(4, 7)).thenReturn(Map.of("region", "I", "status", "AVAILABLE"));
        var key = UUID.randomUUID();
        when(store.receipt(7, key.toString())).thenReturn(null);
        when(store.presence(4, 7)).thenReturn(
                new VehiclePresenceStore.Presence(4L, 7L, null, "UNKNOWN", null, null, null, 0),
                new VehiclePresenceStore.Presence(4L, 7L, 11L, "AT_WAREHOUSE", null, null, null, 1));
        var service = new VehiclePresenceService(store, current);
        assertThat(service.checkIn(11, 4, key).warehouseId()).isEqualTo(11L);
        verify(store).change(4, 7, 11L, "AT_WAREHOUSE", 3L, key.toString(), "CHECK_IN");
    }

    @Test
    void assignedWorkerCannotCheckInVehicleFromAnotherRegion() {
        actor.setUserRoleType(UserRole.WAREHOUSE_WORKER);
        when(store.warehouse(11, 7)).thenReturn(true);
        when(store.assigned(3, 7, 11)).thenReturn(true);
        when(store.loadingTripFrom(4, 7, 11)).thenReturn(null);
        when(store.lockAssignment(3, 7, 11)).thenReturn(true);
        when(store.lockVehicle(4, 7)).thenReturn(Map.of("region", "III", "status", "AVAILABLE"));
        when(store.presence(4, 7)).thenReturn(new VehiclePresenceStore.Presence(
                4L, 7L, null, "UNKNOWN", null, null, null, 0));
        var service = new VehiclePresenceService(store, current);
        assertThatThrownBy(() -> service.checkIn(11, 4, UUID.randomUUID())).isInstanceOf(AppException.class);
        when(store.lockTrip(20, 7)).thenReturn(Map.of("status", "LOADING", "origin_warehouse_id", 11L,
                "vehicle_id", 4L, "region", "I"));
        assertThatThrownBy(() -> service.confirmLoadingPresence(11, 20, 4, UUID.randomUUID()))
                .isInstanceOf(AppException.class);
    }
}
