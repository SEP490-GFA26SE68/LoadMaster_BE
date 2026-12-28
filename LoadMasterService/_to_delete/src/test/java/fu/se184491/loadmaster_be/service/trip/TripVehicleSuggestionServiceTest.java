package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleTypeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TripVehicleSuggestionServiceTest {

    private final TripRepository trips = mock(TripRepository.class);
    private final CargoPackageRepository packages = mock(CargoPackageRepository.class);
    private final VehicleTypeRepository types = mock(VehicleTypeRepository.class);
    private final CurrentUserService user = mock(CurrentUserService.class);
    private final TripVehicleSuggestionService service =
            new TripVehicleSuggestionService(trips, packages, types, user);

    private final VehicleType small = type(1L, "2.5T", 300, 170, 170, "2500");
    private final VehicleType current = type(2L, "5T", 570, 210, 215, "5500");
    private final VehicleType large = type(3L, "8T", 700, 240, 240, "8000");

    @BeforeEach
    void setUp() {
        when(user.getCurrentCompanyId()).thenReturn(5L);
        when(trips.findByIdAndCompanyId(9L, 5L)).thenReturn(Optional.of(
                Trip.builder().id(9L).vehicle(Vehicle.builder().id(1L).vehicleType(current).build()).build()));
        when(types.findAllByCompanyId(eq(5L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(small, current, large)));
    }

    @Test
    void suggestsSmallerWhenCurrentIsOversized() {
        when(packages.findByRequirementTripId(9L)).thenReturn(List.of(pkg("50", "40", "30", "10")));
        var result = service.suggest(9L);
        assertNotNull(result.smaller());
        assertEquals("2.5T", result.smaller().name());
        assertNull(result.larger());
    }

    @Test
    void suggestsLargerWhenCargoExceedsCurrent() {
        when(packages.findByRequirementTripId(9L)).thenReturn(List.of(pkg("400", "200", "200", "6000")));
        var result = service.suggest(9L);
        assertNull(result.smaller());
        assertNotNull(result.larger());
        assertEquals("8T", result.larger().name());
    }

    private static VehicleType type(Long id, String name, int l, int w, int h, String payload) {
        return VehicleType.builder().id(id).name(name).innerLength(l).innerWidth(w).innerHeight(h)
                .maxPayloadKg(new BigDecimal(payload)).build();
    }

    private static CargoPackage pkg(String l, String w, String h, String kg) {
        return CargoPackage.builder()
                .actualLength(new BigDecimal(l)).actualWidth(new BigDecimal(w))
                .actualHeight(new BigDecimal(h)).actualWeightKg(new BigDecimal(kg)).build();
    }
}
