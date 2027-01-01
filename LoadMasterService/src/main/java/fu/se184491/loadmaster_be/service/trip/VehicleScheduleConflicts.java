package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.trip.ScheduleConflict;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Xe trùng lịch: xe đã gắn với một chuyến khác ở Nháp hoặc Đã lập kế hoạch, xuất phát cùng ngày với chuyến đang xét.
 * Giờ xuất phát lưu là giờ Việt Nam không múi giờ, nên "cùng ngày" là cùng {@code toLocalDate()}.
 *
 * <p>Chỉ cảnh báo và đổi thứ tự gợi ý — không chặn, không thay luật xe bận ({@code VEHICLE_BUSY}…). Chuyến kia chưa có giờ
 * xuất phát thì nằm ở {@code unknown}, không coi là trùng. Chuyến đang xét chưa có giờ thì không so gì.</p>
 */
public final class VehicleScheduleConflicts {

    private static final List<TripStatus> STATUSES = List.of(TripStatus.DRAFT, TripStatus.PLANNED);

    /** Lịch của một xe: các chuyến trùng ngày và mã các chuyến chưa rõ giờ. */
    public record Schedule(List<ScheduleConflict> conflicts, List<String> unknown) {
        public static final Schedule NONE = new Schedule(List.of(), List.of());

        public boolean conflicting() {
            return !conflicts.isEmpty();
        }
    }

    private final Map<Long, Schedule> byVehicle;

    private VehicleScheduleConflicts(Map<Long, Schedule> byVehicle) {
        this.byVehicle = byVehicle;
    }

    public Schedule forVehicle(Long vehicleId) {
        return byVehicle.getOrDefault(vehicleId, Schedule.NONE);
    }

    /** Đọc chuyến của công ty rồi tính. Không có giờ xuất phát thì không đọc gì: mọi xe như không trùng. */
    public static VehicleScheduleConflicts load(TripRepository trips, Long companyId, LocalDateTime departureTime,
                                                Long ignoredTripId) {
        List<Trip> others = new ArrayList<>();
        if (departureTime != null) {
            for (TripStatus status : STATUSES) {
                others.addAll(trips.findByCompanyIdAndStatus(companyId, status));
            }
        }
        return of(departureTime, ignoredTripId, others);
    }

    public static VehicleScheduleConflicts of(LocalDateTime departureTime, Long ignoredTripId, Collection<Trip> trips) {
        Map<Long, List<ScheduleConflict>> planned = new HashMap<>();
        for (Trip trip : trips) {
            if (trip.getVehicle() == null || !STATUSES.contains(trip.getStatus())
                    || (ignoredTripId != null && Objects.equals(trip.getId(), ignoredTripId))) {
                continue;
            }
            planned.computeIfAbsent(trip.getVehicle().getId(), id -> new ArrayList<>())
                    .add(new ScheduleConflict(trip.getTripCode(), trip.getDepartureTime()));
        }
        Map<Long, Schedule> byVehicle = new HashMap<>();
        planned.forEach((vehicleId, others) -> byVehicle.put(vehicleId, schedule(departureTime, others)));
        return new VehicleScheduleConflicts(byVehicle);
    }

    /** Luật cho một xe: {@code others} là các chuyến Nháp / Đã lập kế hoạch khác của xe, giờ có thể null. */
    public static Schedule schedule(LocalDateTime departureTime, Collection<ScheduleConflict> others) {
        if (departureTime == null) {
            return Schedule.NONE;
        }
        List<ScheduleConflict> conflicts = others.stream()
                .filter(other -> other.departureTime() != null
                        && other.departureTime().toLocalDate().equals(departureTime.toLocalDate()))
                .sorted(Comparator.comparing(ScheduleConflict::departureTime)
                        .thenComparing(ScheduleConflict::tripCode, Comparator.nullsLast(String::compareTo)))
                .toList();
        List<String> unknown = others.stream().filter(other -> other.departureTime() == null)
                .map(ScheduleConflict::tripCode).filter(Objects::nonNull).sorted().toList();
        return new Schedule(conflicts, unknown);
    }
}
