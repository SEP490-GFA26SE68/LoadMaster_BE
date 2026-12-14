package fu.se184491.loadmaster_be.service.monitoring.Impl;

import fu.se184491.loadmaster_be.constant.monitoring.RerouteRouteType;
import fu.se184491.loadmaster_be.dto.goong.DirectionsResponse;
import fu.se184491.loadmaster_be.dto.goong.DistanceMatrixResponse;
import fu.se184491.loadmaster_be.dto.response.monitoring.RerouteOptionResponse;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static fu.se184491.loadmaster_be.constant.monitoring.RerouteRouteType.BYPASS;
import static fu.se184491.loadmaster_be.constant.monitoring.RerouteRouteType.HIGHWAY;
import static fu.se184491.loadmaster_be.constant.monitoring.RerouteRouteType.RING_ROAD;
import static org.assertj.core.api.Assertions.assertThat;

class RerouteOptionsTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 12, 8, 0);

    @Test
    void longLegOffersBypassRingRoadAndHighwayAtTheirOwnSpeeds() {
        List<RerouteOptionResponse> options = RerouteServiceImpl.buildOptions(
                new RerouteServiceImpl.LegMetrics(20.0, 1800), AT);

        assertThat(options).extracting(RerouteOptionResponse::getRoute)
                .containsExactly("BYPASS", "RING_ROAD", "HIGHWAY");
        assertThat(options).extracting(RerouteOptionResponse::getDistanceKm).containsExactly(23.0, 26.0, 30.0);
        assertThat(options).extracting(RerouteOptionResponse::getDurationMinutes).containsExactly(28, 28, 23);
        assertThat(options.get(2).getEta()).startsWith("2026-11-12T08:22");
    }

    @Test
    void shortLegHasNoHighway() {
        List<RerouteOptionResponse> options = RerouteServiceImpl.buildOptions(
                new RerouteServiceImpl.LegMetrics(14.9, 1500), AT);

        assertThat(options).extracting(RerouteOptionResponse::getRoute).containsExactly("BYPASS", "RING_ROAD");
        assertThat(options.get(0).getExtraMs()).isZero();
    }

    @Test
    void goongAlternativesKeepRealKmAndPolylineAndUniqueLabels() {
        List<RerouteServiceImpl.ProposedRoute> proposed = RerouteServiceImpl.fromGoong(List.of(
                goongRoute(20_000, 1800, "poly-a"),
                goongRoute(26_000, 2000, "poly-b"),
                goongRoute(32_000, 1400, "poly-c")
        ), AT);

        assertThat(proposed).extracting(item -> item.option().getRoute())
                .containsExactly("BYPASS", "RING_ROAD", "HIGHWAY");
        assertThat(proposed).extracting(RerouteServiceImpl.ProposedRoute::polyline)
                .containsExactly("poly-a", "poly-b", "poly-c");
        assertThat(proposed).extracting(item -> item.option().getDistanceKm())
                .containsExactly(20.0, 26.0, 32.0);
        assertThat(proposed.get(2).option().getDurationMinutes()).isEqualTo(23);
    }

    @Test
    void labelsPreferBypassThenHighwayWhenLongerAndFasterThenUnusedType() {
        RerouteServiceImpl.LegMetrics baseline = new RerouteServiceImpl.LegMetrics(20.0, 1800);
        Set<RerouteRouteType> used = new LinkedHashSet<>();

        assertThat(RerouteServiceImpl.labelOf(20.0, 1800, baseline, used)).isEqualTo(BYPASS);
        used.add(BYPASS);
        assertThat(RerouteServiceImpl.labelOf(32.0, 1400, baseline, used)).isEqualTo(HIGHWAY);
        used.add(HIGHWAY);
        assertThat(RerouteServiceImpl.labelOf(21.0, 1700, baseline, used)).isEqualTo(RING_ROAD);
    }

    @Test
    void remainingLegPicksFasterAlternativeWhenRecommendedMissesDeadline() {
        DirectionsResponse.Route slow = goongRoute(10_000, 3600, "slow");
        DirectionsResponse.Route fast = goongRoute(12_000, 900, "fast");
        DirectionsResponse.Route chosen = RerouteServiceImpl.pickForDeadline(
                List.of(slow, fast),
                AT,
                AT.plusMinutes(20));

        assertThat(chosen.getPolyline()).isEqualTo("fast");
    }

    @Test
    void remainingLegKeepsRecommendedWhenItMeetsDeadline() {
        DirectionsResponse.Route recommended = goongRoute(10_000, 600, "keep");
        DirectionsResponse.Route other = goongRoute(8_000, 500, "other");
        DirectionsResponse.Route chosen = RerouteServiceImpl.pickForDeadline(
                List.of(recommended, other),
                AT,
                AT.plusMinutes(20));

        assertThat(chosen.getPolyline()).isEqualTo("keep");
    }

    static DirectionsResponse.Route goongRoute(int meters, int seconds, String polyline) {
        DistanceMatrixResponse.Measure distance = new DistanceMatrixResponse.Measure(meters + " m", meters);
        DistanceMatrixResponse.Measure duration = new DistanceMatrixResponse.Measure(seconds + " s", seconds);
        DirectionsResponse.Leg leg = new DirectionsResponse.Leg(distance, duration);
        return new DirectionsResponse.Route(
                List.of(leg),
                new DirectionsResponse.OverviewPolyline(polyline));
    }
}
