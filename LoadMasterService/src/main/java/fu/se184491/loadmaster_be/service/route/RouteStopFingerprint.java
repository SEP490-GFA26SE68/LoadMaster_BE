package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Vân tay điểm giao: đổi điểm/toạ độ khi job chưa xong thì huỷ job cũ. */
public final class RouteStopFingerprint {

    private RouteStopFingerprint() {
    }

    public static String of(Trip trip, List<DeliveryStop> stops) {
        StringBuilder value = new StringBuilder();
        value.append(trip.getOriginLatitude()).append(',').append(trip.getOriginLongitude()).append(';');
        for (DeliveryStop stop : stops) {
            value.append(stop.getId()).append(':')
                    .append(stop.getStopSequence()).append(':')
                    .append(stop.getLatitude()).append(':')
                    .append(stop.getLongitude()).append(';');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required to fingerprint route stops", exception);
        }
    }
}
