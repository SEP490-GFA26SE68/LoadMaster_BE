package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.client.GoongMapsClient;
import fu.se184491.loadmaster_be.dto.goong.DirectionsResponse;
import fu.se184491.loadmaster_be.dto.goong.LatLng;
import fu.se184491.loadmaster_be.dto.route.RouteOptimizationResult;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.RouteOptimizationUnavailableException;
import fu.se184491.loadmaster_be.exception.ServiceUnavailableException;
import lombok.RequiredArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Dựng một tuyến đi qua các điểm theo <b>đúng thứ tự đã cho</b>: hỏi đường từng chặng rồi cộng dồn giờ đến. Không đổi thứ tự,
 * không đọc ghi dữ liệu. Tối ưu tuyến (ba phương án A, B, C) và lệnh chốt thứ tự của điều phối viên dùng chung chỗ này nên cùng
 * một thứ tự thì cùng quãng đường và cùng giờ đến.
 */
@RequiredArgsConstructor
final class RouteBuilder {

    private static final int SERVICE_TIME_SECONDS = 15 * 60;

    private final GoongMapsClient goongMapsClient;

    /** Một điểm phải đi qua. */
    record Point(Long stopId, LatLng position) {
    }

    /**
     * @param directionsCache chặng đã hỏi trong cùng một lượt, để các phương án đi chung chặng không hỏi bản đồ hai lần
     * @param missedDeadlines từ giờ đến của các điểm ra danh sách điểm trễ hạn
     */
    RouteOptimizationResult build(
            LatLng origin,
            LocalDateTime departure,
            List<Point> points,
            boolean avoidCongestion,
            Map<String, DirectionsResponse> directionsCache,
            Function<List<RouteOptimizationResult.StopSchedule>, List<Long>> missedDeadlines
    ) {
        List<RouteOptimizationResult.RouteSegment> segments = new ArrayList<>();
        List<RouteOptimizationResult.StopSchedule> schedules = new ArrayList<>();
        int travelSeconds = 0;
        long distanceMeters = 0;
        int elapsedSeconds = 0;
        LatLng segmentOrigin = origin;
        Long previousStopId = null;
        for (int index = 0; index < points.size(); index++) {
            Point point = points.get(index);
            DirectionsResponse directions = cachedDirections(segmentOrigin, point.position(), directionsCache);
            DirectionsResponse.Route shortest = RoutePathSelector.shortest(directions);
            DirectionsResponse.Route chosen = avoidCongestion
                    ? RoutePathSelector.quieter(directions, shortest, departure)
                    : shortest;
            int segmentSeconds = Math.toIntExact(chosen.getDurationSeconds());
            travelSeconds += segmentSeconds;
            distanceMeters += chosen.getDistanceMeters();
            elapsedSeconds += segmentSeconds;
            LocalDateTime plannedArrival = departure.plusSeconds(elapsedSeconds);
            elapsedSeconds += SERVICE_TIME_SECONDS;
            segments.add(new RouteOptimizationResult.RouteSegment(
                    previousStopId, point.stopId(), segmentSeconds,
                    chosen.getDistanceMeters(), chosen.getPolyline(),
                    chosen.toGuidanceSteps()));
            schedules.add(new RouteOptimizationResult.StopSchedule(point.stopId(), index + 1, plannedArrival));
            previousStopId = point.stopId();
            segmentOrigin = point.position();
        }
        return new RouteOptimizationResult(
                new RouteOptimizationResult.Origin(origin.latitude(), origin.longitude()),
                points.stream().map(Point::stopId).toList(),
                travelSeconds,
                distanceMeters,
                elapsedSeconds,
                missedDeadlines.apply(schedules),
                segments,
                schedules);
    }

    private DirectionsResponse cachedDirections(
            LatLng origin,
            LatLng destination,
            Map<String, DirectionsResponse> cache
    ) {
        String key = origin.latitude() + "," + origin.longitude() + ">" + destination.latitude() + "," + destination.longitude();
        return cache.computeIfAbsent(key, ignored -> getDirections(origin, destination));
    }

    private DirectionsResponse getDirections(LatLng origin, LatLng destination) {
        try {
            return goongMapsClient.getDirections(origin, destination, true);
        } catch (ServiceUnavailableException exception) {
            throw new RouteOptimizationUnavailableException(exception);
        }
    }

    /** Nơi xuất phát của chuyến; chuyến cũ chỉ ghi trong {@code route_plan} thì đọc ở đó. Rỗng khi chưa có toạ độ. */
    static Optional<LatLng> originOf(Trip trip) {
        if (trip.getOriginLatitude() != null && trip.getOriginLongitude() != null) {
            return Optional.of(new LatLng(
                    trip.getOriginLatitude().doubleValue(),
                    trip.getOriginLongitude().doubleValue()
            ));
        }
        Map<String, Object> routePlan = trip.getRoutePlan();
        if (routePlan != null) {
            Double latitude = number(routePlan.get("originLat"));
            Double longitude = number(routePlan.get("originLng"));
            if (latitude != null && longitude != null) {
                return Optional.of(new LatLng(latitude, longitude));
            }
            Object storedOrigin = routePlan.get("origin");
            if (storedOrigin instanceof Map<?, ?> originMap) {
                latitude = number(originMap.get("latitude"));
                longitude = number(originMap.get("longitude"));
                if (latitude != null && longitude != null) {
                    return Optional.of(new LatLng(latitude, longitude));
                }
            }
        }
        return Optional.empty();
    }

    /** Toạ độ của điểm giao; {@code null} khi điểm chưa có toạ độ. */
    static LatLng positionOf(DeliveryStop stop) {
        return stop.getLatitude() == null || stop.getLongitude() == null
                ? null
                : new LatLng(stop.getLatitude().doubleValue(), stop.getLongitude().doubleValue());
    }

    private static Double number(Object value) {
        return value instanceof Number numberValue ? numberValue.doubleValue() : null;
    }
}
