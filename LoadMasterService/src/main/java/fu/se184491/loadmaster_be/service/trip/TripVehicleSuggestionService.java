package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.dto.response.trip.TripVehicleSuggestionResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleTypeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

@Service
@RequiredArgsConstructor
public class TripVehicleSuggestionService {

    private static final double FILL_THRESHOLD = 0.70;

    private final TripRepository tripRepository;
    private final CargoPackageRepository cargoPackageRepository;
    private final VehicleTypeRepository vehicleTypeRepository;
    private final CurrentUserService currentUserService;

    @Transactional(readOnly = true)
    public TripVehicleSuggestionResponse suggest(Long tripId) {
        Long companyId = currentUserService.getCurrentCompanyId();
        Trip trip = tripRepository.findByIdAndCompanyId(tripId, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
        List<CargoPackage> packages = cargoPackageRepository.findByRequirementTripId(tripId);
        double cargoM3 = 0;
        double cargoKg = 0;
        for (CargoPackage pkg : packages) {
            if (pkg.getActualLength() != null && pkg.getActualWidth() != null && pkg.getActualHeight() != null) {
                cargoM3 += pkg.getActualLength().doubleValue()
                        * pkg.getActualWidth().doubleValue()
                        * pkg.getActualHeight().doubleValue()
                        / 1e6;
            }
            if (pkg.getActualWeightKg() != null) {
                cargoKg += pkg.getActualWeightKg().doubleValue();
            }
        }
        VehicleType current = trip.getVehicle() == null ? null : trip.getVehicle().getVehicleType();
        TripVehicleSuggestionResponse.Suggestion currentRow = current == null ? null : row(current, "CURRENT", null);
        double currentVol = volumeM3(current);
        double currentPayload = payload(current);
        final double cargoVolume = cargoM3;
        final double cargoWeight = cargoKg;
        List<VehicleType> types = vehicleTypeRepository.findAllByCompanyId(companyId, Pageable.unpaged()).getContent();

        VehicleType smaller = types.stream()
                .filter(type -> current == null || !type.getId().equals(current.getId()))
                .filter(type -> fits(type, cargoVolume, cargoWeight))
                .filter(type -> volumeM3(type) < currentVol - 1e-6 || payload(type) < currentPayload - 1e-3)
                .min(Comparator.comparingDouble(TripVehicleSuggestionService::volumeM3)
                        .thenComparingDouble(TripVehicleSuggestionService::payload))
                .orElse(null);
        if (smaller != null && currentVol > 0 && cargoVolume / currentVol >= FILL_THRESHOLD
                && currentPayload > 0 && cargoWeight / currentPayload >= FILL_THRESHOLD) {
            smaller = null;
        }

        boolean tooSmall = (currentVol > 0 && cargoVolume > currentVol + 1e-6)
                || (currentPayload > 0 && cargoWeight > currentPayload + 1e-3);
        VehicleType larger = types.stream()
                .filter(type -> current == null || !type.getId().equals(current.getId()))
                .filter(type -> fits(type, cargoVolume, cargoWeight))
                .filter(type -> volumeM3(type) > currentVol + 1e-6 || payload(type) > currentPayload + 1e-3)
                .min(Comparator.comparingDouble(TripVehicleSuggestionService::volumeM3)
                        .thenComparingDouble(TripVehicleSuggestionService::payload))
                .orElse(null);
        if (!tooSmall) {
            larger = null;
        }

        return new TripVehicleSuggestionResponse(
                currentRow,
                smaller == null ? null : row(smaller, "SMALLER",
                        "Loại xe nhỏ hơn vẫn chứa đủ kiện và đầy thùng hơn"),
                larger == null ? null : row(larger, "LARGER",
                        "Xe hiện tại quá nhỏ; loại lớn hơn chứa đủ kiện"),
                cargoVolume,
                cargoWeight
        );
    }

    private static boolean fits(VehicleType type, double cargoM3, double cargoKg) {
        return volumeM3(type) + 1e-6 >= cargoM3 && payload(type) + 1e-3 >= cargoKg;
    }

    private static double volumeM3(VehicleType type) {
        if (type == null || type.getInnerLength() == null || type.getInnerWidth() == null || type.getInnerHeight() == null) {
            return 0;
        }
        return type.getInnerLength() * type.getInnerWidth() * (double) type.getInnerHeight() / 1e6;
    }

    private static double payload(VehicleType type) {
        if (type == null || type.getMaxPayloadKg() == null) {
            return 0;
        }
        return type.getMaxPayloadKg().doubleValue();
    }

    private static TripVehicleSuggestionResponse.Suggestion row(VehicleType type, String kind, String reason) {
        return new TripVehicleSuggestionResponse.Suggestion(
                type.getId(),
                type.getName(),
                type.getMaxPayloadKg() == null ? BigDecimal.ZERO : type.getMaxPayloadKg(),
                type.getInnerLength(),
                type.getInnerWidth(),
                type.getInnerHeight(),
                kind,
                reason
        );
    }
}
