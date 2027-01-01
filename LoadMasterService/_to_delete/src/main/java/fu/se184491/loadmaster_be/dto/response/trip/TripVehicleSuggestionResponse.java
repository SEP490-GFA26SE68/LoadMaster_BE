package fu.se184491.loadmaster_be.dto.response.trip;

import java.math.BigDecimal;
import java.util.List;

public record TripVehicleSuggestionResponse(
        Suggestion current,
        Suggestion smaller,
        Suggestion larger,
        double cargoVolumeM3,
        double cargoWeightKg
) {
    public record Suggestion(
            Long vehicleTypeId,
            String name,
            BigDecimal maxPayloadKg,
            Integer innerLength,
            Integer innerWidth,
            Integer innerHeight,
            String kind,
            String reason
    ) {}

    public List<Suggestion> items() {
        java.util.ArrayList<Suggestion> list = new java.util.ArrayList<>();
        if (smaller != null) {
            list.add(smaller);
        }
        if (larger != null) {
            list.add(larger);
        }
        return list;
    }
}
