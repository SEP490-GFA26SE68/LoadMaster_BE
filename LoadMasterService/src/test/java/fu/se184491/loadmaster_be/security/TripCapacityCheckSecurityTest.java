package fu.se184491.loadmaster_be.security;

import fu.se184491.loadmaster_be.controller.optimization.TripCapacityCheckController;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.service.optimization.capacity.Trip22Fixture;
import fu.se184491.loadmaster_be.service.optimization.capacity.TripCapacityCheckService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** GET /api/trips/{tripId}/capacity-check: điều phối viên và quản lý của cùng công ty; dữ liệu chuyến 22 giả. */
@WebMvcTest(TripCapacityCheckController.class)
@Import({TestJwtSupport.class, TripCapacityCheckService.class})
class TripCapacityCheckSecurityTest {

    @Autowired MockMvc mvc;
    @MockitoBean TripRepository trips;
    @MockitoBean CargoPackageRepository packages;
    @MockitoBean CargoPackagePackingProfileRepository profiles;
    @MockitoBean CurrentUserService currentUser;

    private final Trip22Fixture trip22 = new Trip22Fixture();

    @BeforeEach
    void setUp() {
        when(currentUser.getCurrentCompanyId()).thenReturn(5L);
        when(trips.findByIdAndCompanyId(22L, 5L)).thenReturn(Optional.of(trip22.trip));
        when(packages.findByRequirementTripId(22L)).thenReturn(trip22.packages);
        when(profiles.findByCargoPackageIdIn(anyCollection())).thenReturn(trip22.profiles);
    }

    @Test
    void anonymousIsUnauthorized() throws Exception {
        mvc.perform(get("/api/trips/22/capacity-check")).andExpect(status().isUnauthorized());
        verifyNoInteractions(trips);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DRIVER", "WAREHOUSE_WORKER", "COMPANY_ADMIN"})
    void otherRolesAreForbidden(String role) throws Exception {
        mvc.perform(get("/api/trips/22/capacity-check")
                        .header("Authorization", "Bearer " + TestJwtSupport.userToken("u", role)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(trips);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DISPATCHER", "MANAGER"})
    void dispatcherAndManagerReadTheCheck(String role) throws Exception {
        mvc.perform(get("/api/trips/22/capacity-check")
                        .header("Authorization", "Bearer " + TestJwtSupport.userToken("u", role)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.tripId").value(22))
                // Cờ bắt buộc xếp không còn được đọc; vượt sức chở và vượt sàn đều chỉ là cảnh báo.
                .andExpect(jsonPath("$.data.mustLoadVolumeM3").value(0.0))
                .andExpect(jsonPath("$.data.cargoVolumeM3").value(75.7))
                .andExpect(jsonPath("$.data.issues.length()").value(3))
                .andExpect(jsonPath("$.data.issues[0].code").value("CARGO_VOLUME_EXCEEDS"))
                .andExpect(jsonPath("$.data.issues[0].severity").value("WARNING"))
                .andExpect(jsonPath("$.data.issues[1].code").value("CARGO_WEIGHT_EXCEEDS"))
                .andExpect(jsonPath("$.data.issues[1].severity").value("WARNING"))
                .andExpect(jsonPath("$.data.issues[2].code").value("NON_STACKABLE_FLOOR_EXCEEDS"))
                .andExpect(jsonPath("$.data.issues[2].severity").value("WARNING"))
                .andExpect(jsonPath("$.data.blockingIssue").doesNotExist());
    }

    @Test
    void dataWarningsAreAlwaysAnArrayWithTheJobShape() throws Exception {
        mvc.perform(get("/api/trips/22/capacity-check")
                        .header("Authorization", "Bearer " + TestJwtSupport.userToken("u", "DISPATCHER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dataWarnings").isArray())
                .andExpect(jsonPath("$.data.dataWarnings.length()").value(0));

        when(packages.findIdsSentToOptimizer(22L)).thenReturn(java.util.List.of(2L, 1L));
        mvc.perform(get("/api/trips/22/capacity-check")
                        .header("Authorization", "Bearer " + TestJwtSupport.userToken("u", "DISPATCHER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dataWarnings.length()").value(1))
                .andExpect(jsonPath("$.data.dataWarnings[0].code").value("PACKAGE_TYPE_MISSING"))
                .andExpect(jsonPath("$.data.dataWarnings[0].packageIds[0]").value("2"))
                .andExpect(jsonPath("$.data.dataWarnings[0].packageIds[1]").value("1"));
    }

    @Test
    void tripOfAnotherCompanyIsNotFound() throws Exception {
        when(currentUser.getCurrentCompanyId()).thenReturn(6L);
        mvc.perform(get("/api/trips/22/capacity-check")
                        .header("Authorization", "Bearer " + TestJwtSupport.userToken("u", "DISPATCHER")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ErrorCode.TRIP_NOT_FOUND.name()));
        verifyNoInteractions(packages, profiles);
    }
}
