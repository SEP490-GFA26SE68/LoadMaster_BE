package fu.se184491.loadmaster_be.service.vehicle;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.dto.response.vehicle.VehicleResponse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.company.RegionalRules;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

@Service
@RequiredArgsConstructor
public class VehicleDepartureEligibility {
    private final VehiclePresenceStore store;
    private final VehicleRepository vehicles;
    private final TripRepository trips;
    private final CurrentUserService current;

    public boolean eligible(Vehicle vehicle, Long warehouse, Long trip) {
        if (vehicle == null || warehouse == null || vehicle.getCompany() == null) return false;
        var p = store.presence(vehicle.getId(), vehicle.getCompany().getId());
        return vehicle.getStatus() == VehicleStatus.AVAILABLE
                && "AT_WAREHOUSE".equals(p.status()) && Objects.equals(warehouse, p.warehouseId())
                && !store.busy(vehicle.getId(), trip);
    }

    private Trip scopedTrip(long company, long tripId, Region region) {
        return trips.findByIdAndCompanyId(tripId, company)
                .filter(trip -> trip.getRegion() == region)
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
    }

    /** The caller holds the trip lock (if any). Lock vehicle before warehouse. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Vehicle requireLocked(long company, Long warehouse, long vehicle, Long trip) {
        Region region = RegionalRules.workRegion(current.getCurrentUser());
        if (trip != null) scopedTrip(company, trip, region);
        if (warehouse == null) throw new AppException(ErrorCode.INVALID_INPUT);
        var locked = store.lockVehicle(vehicle, company);
        if (!region.name().equals(locked.get("region")) || !store.lockWarehouse(warehouse, company)
                || !store.warehouseInRegion(warehouse, company, region)) {
            throw new AppException(ErrorCode.VEHICLE_DEPARTURE_INELIGIBLE);
        }
        var p = store.presence(vehicle, company);
        if (!"AVAILABLE".equals(locked.get("status")) || !"AT_WAREHOUSE".equals(p.status())
                || !Objects.equals(warehouse, p.warehouseId()) || store.busy(vehicle, trip)) {
            throw new AppException(ErrorCode.VEHICLE_DEPARTURE_INELIGIBLE);
        }
        return vehicles.findByIdAndCompanyId(vehicle, company)
                .filter(v -> v.getRegion() == region)
                .orElseThrow(() -> new AppException(ErrorCode.VEHICLE_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public Page<VehicleResponse> choices(long warehouse, Long tripId, int page, int size) {
        long company = current.getCurrentCompanyId();
        Region region = RegionalRules.workRegion(current.getCurrentUser());
        if (page < 0 || size < 1 || size > 100 || !store.warehouseInRegion(warehouse, company, region)) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        if (tripId != null) {
            Trip trip = scopedTrip(company, tripId, region);
            if (trip.getStatus() != TripStatus.DRAFT && trip.getStatus() != TripStatus.PLANNED) {
                throw new AppException(ErrorCode.TRIP_NOT_EDITABLE);
            }
        }
        var data = store.eligibleIds(company, warehouse, tripId, page, size).stream()
                .map(id -> vehicles.findByIdAndCompanyId(id, company)
                        .filter(v -> v.getRegion() == region)
                        .orElseThrow(() -> new AppException(ErrorCode.VEHICLE_NOT_FOUND)))
                .map(v -> VehicleResponse.builder().id(v.getId()).name(v.getName()).licensePlate(v.getLicensePlate())
                        .companyId(company).companyName(v.getCompany().getCompanyName()).region(v.getRegion())
                        .vehicleTypeId(v.getVehicleType().getId()).vehicleTypeName(v.getVehicleType().getName())
                        .status(v.getStatus()).build())
                .toList();
        return new PageImpl<>(data, PageRequest.of(page, size), store.eligibleCount(company, warehouse, tripId));
    }
}
