package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.client.OptimizationSuggestClient;
import fu.se184491.loadmaster_be.client.OptimizationSuggestClient.Row;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.optimization.PackingReview3;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.dto.response.trip.TripVehicleConfigResponse;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse.Cargo;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse.Item;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse.Reason;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.company.RegionalRules;
import fu.se184491.loadmaster_be.service.optimization.OptimizationEntitlementService;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Semaphore;

/**
 * Gợi ý xe (Review 3 giai đoạn 5, _fix/r3/gd5/thiet-ke.md G1–G6, G12, mục 4.1) — thay {@code TripVehicleSuggestionService}
 * cũ (gợi ý loại xe theo thể tích, ngưỡng 70 %).
 *
 * <ul>
 *   <li>Lớp 1 (Java, mọi lúc): xe rảnh ở kho xuất phát (cùng nguồn với {@code VehicleDepartureEligibility}: trạng thái,
 *   có mặt ở kho, không bận chuyến / điều chuyển — mỗi lý do một mã để màn nói rõ) và chở được tổng hàng
 *   ({@link VehicleCargoFit}, cờ bật thì bỏ tải trục).</li>
 *   <li>Lớp 2 (OptimizeService, chỉ khi cờ {@code PACKING_REVIEW3} bật): các xe qua lớp 1 được xếp thử
 *   ({@link OptimizationSuggestClient}) bằng đúng thuật toán gói của công ty được chạy
 *   ({@link OptimizationEntitlementService#suggestionAlgorithm}); lỗi hay hết giờ thì chỉ còn lớp 1
 *   ({@code packingChecked = false}).</li>
 * </ul>
 * Không tạo job, không trừ credit (G2). Phần đọc DB chạy trong một giao dịch chỉ đọc; lời gọi sang OptimizeService ở ngoài.
 */
@Service
@RequiredArgsConstructor
public class VehicleSuggestionService {

    private static final List<TripStatus> BUSY = List.of(TripStatus.LOADING, TripStatus.IN_TRANSIT);

    /**
     * Số lời gọi xếp thử chạy cùng lúc. Với open-in-view, mỗi lời gọi giữ một kết nối DB của request tới khi OptimizeService
     * trả lời (tối đa 30 s), mà pool chỉ có 5: lời gọi thứ ba không chờ, rơi về lớp 1 ({@code packingChecked = false}).
     */
    static final int MAX_CONCURRENT_PACKING_CHECKS = 2;

    private final TripRepository tripRepository;
    private final VehicleRepository vehicleRepository;
    private final DeliveryRequirementRepository deliveryRequirementRepository;
    private final DeliveryStopRepository deliveryStopRepository;
    private final CargoPackageRepository cargoPackageRepository;
    private final VehiclePresenceStore presenceStore;
    private final TripPackageResolver tripPackageResolver;
    private final CurrentUserService currentUserService;
    private final OptimizationSuggestClient suggestClient;
    private final OptimizationEntitlementService entitlements;
    private final PlatformTransactionManager transactionManager;

    @Value(PackingReview3.FLAG)
    private boolean packingReview3;

    private final Semaphore packingSlots = new Semaphore(MAX_CONCURRENT_PACKING_CHECKS);

    /** Một xe sau phần đọc DB: lý do không rảnh ({@code availability}) và lý do lớp 1 ({@code layer1}). */
    public record Candidate(long vehicleId, TripVehicleConfigResponse config, String status, boolean current,
                            List<Reason> availability, List<Reason> layer1,
                            VehicleScheduleConflicts.Schedule schedule) {
        public Candidate(long vehicleId, TripVehicleConfigResponse config, String status, boolean current,
                         List<Reason> availability, List<Reason> layer1) {
            this(vehicleId, config, status, current, availability, layer1, VehicleScheduleConflicts.Schedule.NONE);
        }

        boolean available() {
            return availability.isEmpty();
        }

        boolean passesLayer1() {
            return available() && layer1.isEmpty();
        }
    }

    record Prepared(long companyId, Long tripId, List<Long> requirementIds, Cargo cargo, List<Candidate> candidates) {
    }

    /** {@code POST /api/trips/vehicle-suggestions}: các yêu cầu còn chờ, theo thứ tự giao, xuất phát ở kho đã chọn. */
    public VehicleSuggestionsResponse forRequirements(Long originWarehouseId, List<Long> requirementIds,
                                                      LocalDateTime departureTime) {
        if (originWarehouseId == null || requirementIds == null || requirementIds.isEmpty()
                || requirementIds.stream().anyMatch(Objects::isNull)
                || new HashSet<>(requirementIds).size() != requirementIds.size()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        return finish(readOnly().execute(status -> prepareRequirements(originWarehouseId, List.copyOf(requirementIds),
                departureTime)));
    }

    /** {@code GET /api/trips/{id}/vehicle-suggestions}: hàng hiện có của chuyến Nháp / Đã lập kế hoạch. */
    public VehicleSuggestionsResponse forTrip(Long tripId) {
        return finish(readOnly().execute(status -> prepareTrip(tripId)));
    }

    private TransactionTemplate readOnly() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template;
    }

    private Prepared prepareRequirements(Long warehouseId, List<Long> requirementIds, LocalDateTime departureTime) {
        long companyId = currentUserService.getCurrentCompanyId();
        Region region = RegionalRules.workRegion(currentUserService.getCurrentUser());
        if (!presenceStore.warehouseInRegion(warehouseId, companyId, region)) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        List<CargoPackage> cargo = new ArrayList<>();
        for (Long requirementId : requirementIds) {
            DeliveryRequirement requirement = deliveryRequirementRepository.findByIdAndCompanyId(requirementId, companyId)
                    .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
            // Như assignRequirementToTrip (bản đọc, không khoá): cùng vùng, còn chờ, chưa có điểm giao, đủ kiện.
            Region.requireSame(region, requirement.getRegion());
            if (requirement.getStatus() != DeliveryRequirementStatus.PENDING || requirement.getTrip() != null
                    || deliveryStopRepository.existsByDeliveryRequirementIdAndTrip_StatusNot(requirementId,
                    TripStatus.CANCELLED)) {
                throw new AppException(ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION);
            }
            int expected = RequirementPackageRules.requireExpected(requirement.getExpectedPackageCount());
            List<Long> ids = cargoPackageRepository.findIdsByRequirementId(requirementId);
            List<CargoPackage> packages = ids.isEmpty() ? List.of() : cargoPackageRepository.findAllById(ids);
            RequirementPackageRules.requireComplete(companyId, expected, ids, packages,
                    () -> deliveryRequirementRepository.countOtherAssignedPackageLinks(ids, requirementId));
            cargo.addAll(packages);
        }
        return new Prepared(companyId, null, requirementIds, cargoOf(cargo),
                candidates(companyId, region, warehouseId, null, null, departureTime, cargo));
    }

    private Prepared prepareTrip(Long tripId) {
        long companyId = currentUserService.getCurrentCompanyId();
        Trip trip = tripRepository.findByIdAndCompanyId(tripId, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
        Region.requireSame(trip.getRegion(), currentUserService.getCurrentUser().getRegion());
        if (trip.getStatus() != TripStatus.DRAFT && trip.getStatus() != TripStatus.PLANNED) {
            throw new AppException(ErrorCode.TRIP_NOT_EDITABLE);
        }
        List<CargoPackage> cargo = tripPackageResolver.packagesOfTrip(tripId);
        Long warehouseId = trip.getOriginWarehouse() == null ? null : trip.getOriginWarehouse().getId();
        Long currentId = trip.getVehicle() == null ? null : trip.getVehicle().getId();
        return new Prepared(companyId, tripId, null, cargoOf(cargo),
                candidates(companyId, trip.getRegion(), warehouseId, tripId, currentId, trip.getDepartureTime(), cargo));
    }

    private List<Candidate> candidates(long companyId, Region region, Long warehouseId, Long tripId, Long currentId,
                                       LocalDateTime departureTime, List<CargoPackage> cargo) {
        Map<Long, String> busyTrip = new HashMap<>();
        for (TripStatus status : BUSY) {
            for (Trip other : tripRepository.findByCompanyIdAndStatus(companyId, status)) {
                if (other.getVehicle() != null && !Objects.equals(other.getId(), tripId)) {
                    busyTrip.put(other.getVehicle().getId(), other.getTripCode());
                }
            }
        }
        List<Candidate> out = new ArrayList<>();
        VehicleScheduleConflicts schedules =
                VehicleScheduleConflicts.load(tripRepository, companyId, departureTime, tripId);
        for (Vehicle vehicle : vehicleRepository.findByCompanyId(companyId, Pageable.unpaged()).getContent()) {
            if (vehicle.getRegion() != region || vehicle.getVehicleType() == null) {
                continue;
            }
            List<Reason> availability = new ArrayList<>();
            if (vehicle.getStatus() != VehicleStatus.AVAILABLE) {
                availability.add(reason("VEHICLE_UNAVAILABLE", "status",
                        vehicle.getStatus() == null ? "UNKNOWN" : vehicle.getStatus().name()));
            }
            String busy = busyTrip.get(vehicle.getId());
            if (busy != null) {
                availability.add(reason("VEHICLE_BUSY", "tripCode", busy));
            } else if (presenceStore.busy(vehicle.getId(), tripId)) {
                // Bận vì đang điều chuyển giữa hai kho (hoặc chuyến của công ty khác — không có mã để nêu).
                availability.add(new Reason("VEHICLE_BUSY", Map.of()));
            }
            var presence = presenceStore.presence(vehicle.getId(), companyId);
            if (warehouseId == null || !"AT_WAREHOUSE".equals(presence.status())
                    || !Objects.equals(warehouseId, presence.warehouseId())) {
                availability.add(new Reason("VEHICLE_NOT_AT_WAREHOUSE", Map.of()));
            }
            List<Reason> layer1 = VehicleCargoFit.issues(vehicle.getVehicleType(), cargo, !packingReview3).stream()
                    .map(issue -> new Reason(issue.code(), issue.params()))
                    .toList();
            out.add(new Candidate(vehicle.getId(), TripVehicleConfigResponse.of(vehicle),
                    vehicle.getStatus() == null ? null : vehicle.getStatus().name(),
                    Objects.equals(vehicle.getId(), currentId), List.copyOf(availability), layer1,
                    schedules.forVehicle(vehicle.getId())));
        }
        return out;
    }

    private VehicleSuggestionsResponse finish(Prepared prepared) {
        List<Long> ids = prepared.candidates().stream().filter(Candidate::passesLayer1)
                .map(Candidate::vehicleId).toList();
        Optional<List<Row>> rows = Optional.empty();
        if (packingReview3 && !ids.isEmpty() && prepared.cargo().count() > 0) {
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("company_id", prepared.companyId());
            if (prepared.tripId() != null) {
                request.put("trip_id", prepared.tripId());
            } else {
                request.put("requirement_ids", prepared.requirementIds());
            }
            request.put("vehicle_ids", ids);
            if (packingSlots.tryAcquire()) {
                try {
                    request.put("algorithm_name", entitlements.suggestionAlgorithm(prepared.companyId()).name());
                    rows = suggestClient.suggest(request);
                } finally {
                    packingSlots.release();
                }
            }
        }
        return compose(prepared.cargo(), prepared.candidates(), rows);
    }

    /**
     * Ghép lớp 1 với kết quả lớp 2 (thuần). {@code rows} rỗng = chưa xếp thử (cờ tắt, OptimizeService lỗi): chỉ lớp 1.
     * Python "chắc chắn không vừa" (CANNOT_FIT — ví dụ vật cản làm thể tích dùng được nhỏ hơn) tính như trượt lớp 1, với mã
     * riêng {@code PACKING_CANNOT_FIT} (chưa xếp thử nên không có số kiện xếp được). Trong cùng một mức, xe trùng lịch đứng sau
     * xe rảnh lịch, nên chỉ được đề xuất khi mọi xe xếp đủ đều trùng; trùng lịch không loại xe nào.
     */
    public static VehicleSuggestionsResponse compose(Cargo cargo, List<Candidate> candidates, Optional<List<Row>> rows) {
        boolean checked = rows.isPresent();
        Map<Long, Row> byId = new HashMap<>();
        rows.ifPresent(list -> list.forEach(row -> byId.put(row.vehicleId(), row)));
        int total = cargo.count();
        boolean anyFull = checked && candidates.stream().filter(Candidate::passesLayer1)
                .map(c -> byId.get(c.vehicleId())).anyMatch(row -> row != null && "FULL".equals(row.result()));

        List<Item> items = new ArrayList<>();
        boolean anyAvailable = false;
        boolean anyPassing = false;
        for (Candidate c : candidates) {
            anyAvailable |= c.available();
            List<Reason> reasons = new ArrayList<>(c.availability());
            reasons.addAll(c.layer1());
            if (!reasons.isEmpty()) {
                items.add(item(c, "EXCLUDED", false, null, total, reasons));
                continue;
            }
            Row row = checked ? byId.get(c.vehicleId()) : null;
            String python = row == null ? "NOT_TRIED" : row.result();
            switch (python) {
                case "FULL" -> {
                    anyPassing = true;
                    items.add(item(c, "FITS", true, total, total, List.of()));
                }
                case "SHORT" -> {
                    anyPassing = true;
                    Integer placed = row.placed();
                    if (anyFull) {
                        items.add(item(c, "EXCLUDED", false, placed, total,
                                List.of(packingShort(placed, total))));
                    } else {
                        items.add(item(c, "SHORT", true, placed, total, List.of()));
                    }
                }
                case "CANNOT_FIT" -> items.add(item(c, "EXCLUDED", false, null,
                        total, List.of(new Reason("PACKING_CANNOT_FIT", Map.of()))));
                default -> {
                    anyPassing = true;
                    items.add(item(c, "NOT_TRIED", true, null, total, List.of()));
                }
            }
        }
        items.sort(Comparator.comparingInt((Item item) -> rank(item.result()))
                .thenComparing(item -> !item.scheduleConflicts().isEmpty())
                .thenComparing(Item::vehicle, SMALLER_FIRST));
        String recommended = null;
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if ("FITS".equals(item.result())) {
                items.set(i, new Item(item.vehicle(), item.status(), item.current(), "RECOMMENDED", true, item.placed(),
                        item.total(), item.reasons(), item.scheduleConflicts(), item.scheduleUnknown()));
                recommended = item.vehicle().vehicleId() == null ? null : String.valueOf(item.vehicle().vehicleId());
                break;
            }
        }
        String verdict;
        if (!anyAvailable) {
            verdict = "NO_VEHICLE";
        } else if (!anyPassing) {
            verdict = "CANNOT_FIT";
        } else if (!checked) {
            verdict = "UNCHECKED";
        } else {
            verdict = anyFull ? "RECOMMENDED" : "NOT_FOUND";
        }
        return new VehicleSuggestionsResponse(verdict, checked, cargo, recommended, List.copyOf(items));
    }

    private static Item item(Candidate c, String result, boolean selectable, Integer placed, int total,
                             List<Reason> reasons) {
        return new Item(c.config(), c.status(), c.current(), result, selectable, placed, total, reasons,
                c.schedule().conflicts(), c.schedule().unknown());
    }

    /** Sức chứa: thể tích lòng thùng, rồi tải trọng (thiếu số xếp sau). */
    public static final Comparator<TripVehicleConfigResponse> CAPACITY = Comparator
            .comparing(VehicleSuggestionService::volumeOf, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(TripVehicleConfigResponse::maxPayloadKg, Comparator.nullsLast(Comparator.naturalOrder()));

    /** Thứ tự "xe nhỏ hơn" (G12): thể tích lòng thùng, rồi tải trọng, rồi tên xe (rồi mã, để thứ tự luôn xác định). */
    public static final Comparator<TripVehicleConfigResponse> SMALLER_FIRST = CAPACITY
            .thenComparing(TripVehicleConfigResponse::vehicleName, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(TripVehicleConfigResponse::vehicleId, Comparator.nullsLast(Comparator.naturalOrder()));

    static Long volumeOf(TripVehicleConfigResponse config) {
        if (config.innerLength() == null || config.innerWidth() == null || config.innerHeight() == null) {
            return null;
        }
        return (long) config.innerLength() * config.innerWidth() * config.innerHeight();
    }

    private static int rank(String result) {
        return switch (result) {
            case "RECOMMENDED", "FITS" -> 0;
            case "NOT_TRIED" -> 1;
            case "SHORT" -> 2;
            default -> 3;
        };
    }

    private static Reason packingShort(Integer placed, int total) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("placed", placed == null ? 0 : placed);
        params.put("total", total);
        return new Reason("PACKING_SHORT", params);
    }

    private static Reason reason(String code, String key, Object value) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(key, value);
        return new Reason(code, params);
    }

    private static Cargo cargoOf(List<CargoPackage> packages) {
        BigDecimal totalKg = packages.stream().map(CargoPackage::getActualWeightKg).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCm3 = packages.stream()
                .filter(p -> p.getActualLength() != null && p.getActualWidth() != null && p.getActualHeight() != null)
                .map(p -> p.getActualLength().multiply(p.getActualWidth()).multiply(p.getActualHeight()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Cargo(packages.size(), totalKg, totalCm3);
    }
}
