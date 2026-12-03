package fu.se184491.loadmaster_be.service.dashboard;

import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.dto.response.dashboard.ManagerDashboardResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.optimization.LoadPlan;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleListRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.dashboard.ManagerDashboardCalculator.TripFacts;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Đọc dữ kiện của các chuyến trong kỳ (chỉ công ty của phiên) rồi giao cho {@link ManagerDashboardCalculator}.
 */
@Service
@RequiredArgsConstructor
public class ManagerDashboardService {

    /** Kỳ dài nhất đọc được một lần. */
    static final long MAX_PERIOD_DAYS = 366;

    private final TripRepository tripRepository;
    private final LoadPlanRepository loadPlanRepository;
    private final DeliveryStopRepository deliveryStopRepository;
    private final VehicleRepository vehicleRepository;
    private final TripPackageResolver tripPackageResolver;
    private final CargoPackageRepository cargoPackageRepository;

    /** @param from, to ngày theo giờ Việt Nam, khoảng đóng. */
    @Transactional(readOnly = true)
    public ManagerDashboardResponse get(Long companyId, LocalDate from, LocalDate to) {
        return get(companyId, from, to, ManagerDashboardCalculator.RECENT_TRIPS);
    }

    /** @param recentLimit số chuyến gần đây, kẹp về 1 → {@link ManagerDashboardCalculator#MAX_RECENT_TRIPS}. */
    @Transactional(readOnly = true)
    public ManagerDashboardResponse get(Long companyId, LocalDate from, LocalDate to, int recentLimit) {
        if (from == null || to == null || from.isAfter(to)
                || ChronoUnit.DAYS.between(from, to) >= MAX_PERIOD_DAYS) {
            throw new AppException(ErrorCode.INVALID_INPUT,
                    "Kỳ không hợp lệ: from phải trước hoặc bằng to, tối đa " + MAX_PERIOD_DAYS + " ngày");
        }
        // departure_time là giờ Việt Nam không kèm múi giờ.
        List<Trip> trips = tripRepository.findDepartingBetween(
                companyId, from.atStartOfDay(), to.plusDays(1).atStartOfDay());
        List<Long> tripIds = trips.stream()
                .map(Trip::getId)
                .toList();

        Map<Long, BigDecimal> approvedFillByTrip = new HashMap<>();

        if (!tripIds.isEmpty()) {
            for (Object[] row : loadPlanRepository
                    .findDashboardApprovedFillByTripIds(
                            companyId,
                            tripIds
                    )) {

                Long tripId = (Long) row[0];
                BigDecimal approvedFill = (BigDecimal) row[1];

                approvedFillByTrip.put(tripId, approvedFill);
            }
        }

        Map<Long, List<CargoPackageRepository.TripPackageRow>>
                packagesByTrip = tripIds.isEmpty()
                ? Map.of()
                : loadPackagesByTrip(tripIds);

        Map<Long, List<DeliveryStop>> stopsByTrip = new HashMap<>();

// 1. Lấy toàn bộ điểm giao của các chuyến trước.
        if (!tripIds.isEmpty()) {
            for (Object[] row : deliveryStopRepository
                    .findDashboardStopsByTripIds(tripIds)) {

                Long tripId = (Long) row[0];
                DeliveryStop stop = (DeliveryStop) row[1];

                stopsByTrip
                        .computeIfAbsent(
                                tripId,
                                ignored -> new ArrayList<>()
                        )
                        .add(stop);
            }
        }

// 2. Sau khi đã có dữ liệu mới lọc Stop hoàn thành.
        List<Long> completedStopIds = stopsByTrip.values()
                .stream()
                .flatMap(List::stream)
                .filter(stop -> stop.getStatus() == DeliveryStopStatus.COMPLETED)
                .map(DeliveryStop::getId)
                .distinct()
                .toList();

// stopId -> (packageId -> thông tin kiện)
// LinkedHashMap giúp khử trùng giống TripPackageResolver.merge().
        Map<Long, Map<Long, CargoPackageRepository.DashboardStopPackageRow>>
                packagesByStop = new HashMap<>();

        if (!completedStopIds.isEmpty()) {

            // Ưu tiên đường liên kết mới.
            for (var row : cargoPackageRepository
                    .findDashboardRequirementStopPackages(completedStopIds)) {

                packagesByStop
                        .computeIfAbsent(
                                row.getStopId(),
                                ignored -> new LinkedHashMap<>()
                        )
                        .putIfAbsent(row.getPackageId(), row);
            }

            // Bổ sung dữ liệu từ đường liên kết cũ.
            for (var row : cargoPackageRepository
                    .findDashboardOrderStopPackages(completedStopIds)) {

                packagesByStop
                        .computeIfAbsent(
                                row.getStopId(),
                                ignored -> new LinkedHashMap<>()
                        )
                        .putIfAbsent(row.getPackageId(), row);
            }
        }

        List<TripFacts> facts = trips.stream()
                .map(trip -> factsOf(
                        trip,
                        packagesByTrip.getOrDefault(
                                trip.getId(), List.of()
                        ),
                        stopsByTrip.getOrDefault(
                                trip.getId(), List.of()
                        ),
                        packagesByStop,
                        approvedFillByTrip.get(trip.getId())
                ))
                .toList();


        Set<Long> occupiedVehicleIds = new HashSet<>(
                vehicleRepository.findOccupiedVehicleIds(
                        companyId,
                        List.of(
                                TripStatus.LOADING,
                                TripStatus.IN_TRANSIT
                        )
                )
        );

        List<VehicleStatus> vehicles = vehicleRepository
                .findByCompanyId(companyId, Pageable.unpaged())
                .getContent()
                .stream()
                .map(vehicle -> {
                    VehicleStatus stored = vehicle.getStatus();

                    if (stored == VehicleStatus.RETIRED
                            || stored == VehicleStatus.MAINTENANCE) {
                        return stored;
                    }

                    return occupiedVehicleIds.contains(vehicle.getId())
                            ? VehicleStatus.IN_TRIP
                            : VehicleStatus.AVAILABLE;
                })
                .toList();
        return ManagerDashboardCalculator.compute(from, to, facts, vehicles, recentLimit);
    }

    private TripFacts factsOf(
            Trip trip,
            List<CargoPackageRepository.TripPackageRow> tripPackages,
            List<DeliveryStop> tripStops,
            Map<Long, Map<Long, CargoPackageRepository.DashboardStopPackageRow>>
                    packagesByStop,
            BigDecimal approvedFill
    ) {


        BigDecimal deliveredWeight = tripPackages.stream()
                .filter(row ->
                        row.getPackageStatus() == PackageStatus.DELIVERED)
                .map(CargoPackageRepository.TripPackageRow::getActualWeightKg)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        long clean = 0;
        long finished = 0;

        for (DeliveryStop stop : tripStops) {
            if (stop.getStatus() != DeliveryStopStatus.COMPLETED) {
                continue;
            }

            var packages = packagesByStop.getOrDefault(
                    stop.getId(),
                    Map.of()
            ).values();

            finished += packages.size();

            clean += packages.stream()
                    .filter(row ->
                            row.getPackageStatus() == PackageStatus.DELIVERED)
                    .count();
        }

        Vehicle vehicle = trip.getVehicle();
        return new TripFacts(
                trip.getId(),
                trip.getTripCode(),
                trip.getTripName(),
                trip.getDepartureTime(),
                trip.getStatus(),
                vehicle == null ? null : vehicle.getId(),
                vehicle == null ? null : vehicle.getName(),
                trip.getDriver() == null ? null : trip.getDriver().getFullName(),
                approvedFill,
                deliveredWeight,
                clean,
                finished);
    }

    private Map<Long, List<CargoPackageRepository.TripPackageRow>>
    loadPackagesByTrip(List<Long> tripIds) {

        Map<Long, Map<Long, CargoPackageRepository.TripPackageRow>>
                grouped = new HashMap<>();

        List<CargoPackageRepository.TripPackageRow> rows =
                new ArrayList<>();

        // Ưu tiên đường mới, giống TripPackageResolver.merge()
        rows.addAll(
                cargoPackageRepository
                        .findDashboardPackagesByRequirementTripIds(tripIds)
        );

        // Sau đó bổ sung kiện từ đường cũ
        rows.addAll(
                cargoPackageRepository
                        .findDashboardPackagesByOrderTripIds(tripIds)
        );

        for (var row : rows) {
            grouped.computeIfAbsent(
                    row.getTripId(),
                    ignored -> new LinkedHashMap<>()
            ).putIfAbsent(row.getPackageId(), row);
        }

        Map<Long, List<CargoPackageRepository.TripPackageRow>>
                result = new HashMap<>();

        grouped.forEach((tripId, packages) ->
                result.put(tripId, new ArrayList<>(packages.values()))
        );

        return result;
    }
}
