package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs;
import fu.se184491.loadmaster_be.service.planning.RequirementCargoPriority;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Phần chung của duyệt phương án tuyến và lệnh chốt thứ tự điểm giao: đánh số lại điểm, cho phương án xếp hàng thành lỗi thời,
 * đưa chuyến Nháp sang Đã lập kế hoạch. Nơi gọi phải đang ở trong transaction và đang giữ khoá dòng chuyến
 * ({@link TripStatusService#lockForTransition}).
 */
@Component
@RequiredArgsConstructor
public class StopOrderWriter {

    private final DeliveryStopRepository deliveryStopRepository;
    private final RequirementCargoPriority requirementCargoPriority;
    private final LoadPlanRepository loadPlanRepository;
    private final TripStatusService tripStatusService;
    private final SupersededLoadJobs supersededLoadJobs;

    /**
     * Đánh số 1..n cho điểm giao theo {@code orderedStopIds} — phải là đúng mọi điểm của chuyến, mỗi điểm một lần. Thứ tự đổi thì
     * các lần tối ưu xếp hàng chưa xong của chuyến kết thúc luôn: chúng đang xếp theo thứ tự cũ. Chuyến Nháp cũng vậy, dù thứ tự
     * không đổi: lần chạy nhận việc trước khi chuyến về Nháp, có thể thiếu kiện hay điểm vừa thêm.
     *
     * @param stops điểm giao của chuyến theo thứ tự đang lưu
     * @return thứ tự có đổi hay không
     */
    public boolean reorder(Trip trip, List<DeliveryStop> stops, List<Long> orderedStopIds) {
        List<Long> currentIds = stops.stream().map(DeliveryStop::getId).toList();
        if (orderedStopIds == null || orderedStopIds.isEmpty()
                || orderedStopIds.size() != currentIds.size()
                || !new HashSet<>(orderedStopIds).equals(new HashSet<>(currentIds))) {
            throw new AppException(ErrorCode.STOP_ORDER_INVALID);
        }
        Map<Long, DeliveryStop> stopsById = stops.stream()
                .collect(Collectors.toMap(DeliveryStop::getId, Function.identity()));
        List<DeliveryStop> ordered = orderedStopIds.stream().map(stopsById::get).toList();
        boolean changed = !currentIds.equals(orderedStopIds);
        boolean endsRuns = changed || trip.getStatus() == TripStatus.DRAFT;
        if (endsRuns) {
            supersededLoadJobs.lockFenced(trip.getId());
        }
        if (!numberedInOrder(ordered)) {
            renumber(ordered);
        }
        if (endsRuns) {
            supersededLoadJobs.end(trip, SupersededLoadJobs.STOP_ORDER_CHANGED);
        }
        return changed;
    }

    /** Cho mọi phương án xếp hàng của chuyến thành lỗi thời; trả {@code true} khi trước đó còn phương án chưa lỗi thời. */
    public boolean markLoadPlansStale(Long tripId) {
        boolean anyFresh = loadPlanRepository.countFreshPlansOfTrip(tripId, EnumSet.allOf(OptimizationJobStatus.class)) > 0;
        loadPlanRepository.markStaleByTripId(tripId);
        return anyFresh;
    }

    /**
     * Thứ tự giữ nguyên: chỉ phương án không còn đúng xe, đúng hàng của chuyến thành lỗi thời; trả {@code true} khi có phương án
     * vừa bị đánh dấu.
     */
    public boolean markMismatchedLoadPlansStale(Long tripId) {
        return loadPlanRepository.markStaleWhereTripDiffers(tripId) > 0;
    }

    /** Thứ tự đã chốt: kiện nhận ưu tiên theo yêu cầu giao của điểm, chuyến Nháp sang Đã lập kế hoạch (có ghi nhật ký). */
    public void settle(Trip trip, List<DeliveryStop> stops, Long actorUserId) {
        requirementCargoPriority.applyStops(stops);
        if (trip.getStatus() == TripStatus.DRAFT) {
            tripStatusService.transitionTo(trip.getId(), TripStatus.PLANNED, actorUserId);
        }
    }

    private static boolean numberedInOrder(List<DeliveryStop> ordered) {
        for (int index = 0; index < ordered.size(); index++) {
            if (!Integer.valueOf(index + 1).equals(ordered.get(index).getStopSequence())) {
                return false;
            }
        }
        return true;
    }

    /** Hai lượt: số tạm lớn hơn mọi số đang có rồi mới về 1..n, vì (chuyến, số thứ tự) là khoá duy nhất. */
    private void renumber(List<DeliveryStop> ordered) {
        int temporarySequence = ordered.stream()
                .map(DeliveryStop::getStopSequence)
                .filter(Objects::nonNull)
                .max(Integer::compareTo)
                .orElse(0) + 1;
        for (int index = 0; index < ordered.size(); index++) {
            ordered.get(index).setStopSequence(temporarySequence + index);
        }
        deliveryStopRepository.flush();
        for (int index = 0; index < ordered.size(); index++) {
            ordered.get(index).setStopSequence(index + 1);
        }
        deliveryStopRepository.flush();
    }
}
