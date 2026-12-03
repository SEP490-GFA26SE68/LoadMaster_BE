package fu.se184491.loadmaster_be.service.monitoring;

import fu.se184491.loadmaster_be.constant.monitoring.DeadlineStatus;
import fu.se184491.loadmaster_be.dto.response.monitoring.TripLiveStopResponse;
import fu.se184491.loadmaster_be.entity.monitoring.GpsTracking;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;

import java.util.List;
import java.util.Set;

public interface EtaCalculationService {

    /**
     * Estimate ETAs for remaining PENDING/ARRIVED stops from current GPS, update risk alerts.
     */
    List<TripLiveStopResponse> recalculateAndAlert(Trip trip, GpsTracking currentLocation);

    record AlertKey(
            Long tripId,
            Long stopId,
            DeadlineStatus status
    ) {}

    List<TripLiveStopResponse> recalculateAndAlert(
            Trip trip,
            GpsTracking currentLocation,
            Set<AlertKey> existingAlertKeys
    );

    List<TripLiveStopResponse> recalculateAndAlert(
            Trip trip,
            GpsTracking currentLocation,
            Set<AlertKey> existingAlertKeys,
            List<DeliveryStop> allStops
    );
}
