package fu.se184491.loadmaster_be.service.route;

import fu.se184491.loadmaster_be.entity.route.RouteLeg;
import fu.se184491.loadmaster_be.entity.route.RoutePlan;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.repository.route.RouteLegRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Canonical writer for structured route geometry ({@link RoutePlan} + {@link RouteLeg}).
 * Callers may still sync a short JSON cache on {@link Trip#getRoutePlan()} for legacy readers.
 */
@Service
@RequiredArgsConstructor
public class RoutePlanWriter {

    private final RoutePlanRepository routePlanRepository;
    private final RouteLegRepository routeLegRepository;

    public record LegDraft(
            int legSequence,
            DeliveryStop startStop,
            DeliveryStop endStop,
            int distanceMeters,
            int durationSeconds,
            String polyline,
            List<Map<String, Object>> steps
    ) {
        public LegDraft(
                int legSequence,
                DeliveryStop startStop,
                DeliveryStop endStop,
                int distanceMeters,
                int durationSeconds,
                String polyline
        ) {
            this(legSequence, startStop, endStop, distanceMeters, durationSeconds, polyline, null);
        }
    }

    public record CandidateMeta(
            String runId,
            String candidateLabel,
            String objective,
            Map<String, Object> proposalJson
    ) {
    }

    @Transactional
    public RoutePlan persistNewActivePlan(
            Trip trip,
            Integer totalDistanceMeters,
            Integer totalDurationSeconds,
            List<LegDraft> legs
    ) {
        return persistPlan(trip, totalDistanceMeters, totalDurationSeconds, legs, true, null);
    }

    /** Tuyến theo thứ tự điều phối viên tự chốt: có hiệu lực ngay, giữ nội dung tuyến như bản ứng viên nhưng không mang nhãn A·B·C. */
    @Transactional
    public RoutePlan persistNewActivePlan(
            Trip trip,
            Integer totalDistanceMeters,
            Integer totalDurationSeconds,
            List<LegDraft> legs,
            Map<String, Object> proposalJson
    ) {
        return persistPlan(trip, totalDistanceMeters, totalDurationSeconds, legs, true,
                new CandidateMeta(null, null, null, proposalJson));
    }

    @Transactional
    public RoutePlan persistCandidate(
            Trip trip,
            Integer totalDistanceMeters,
            Integer totalDurationSeconds,
            List<LegDraft> legs,
            CandidateMeta meta
    ) {
        return persistPlan(trip, totalDistanceMeters, totalDurationSeconds, legs, false, meta);
    }

    private RoutePlan persistPlan(
            Trip trip,
            Integer totalDistanceMeters,
            Integer totalDurationSeconds,
            List<LegDraft> legs,
            boolean active,
            CandidateMeta meta
    ) {
        if (active) {
            routePlanRepository.deactivateAllByTripId(trip.getId());
        }

        int nextVersion = routePlanRepository.findByTripId(trip.getId()).size() + 1;
        RoutePlan.RoutePlanBuilder builder = RoutePlan.builder()
                .trip(trip)
                .planVersion(nextVersion)
                .totalDistanceMeters(totalDistanceMeters)
                .totalDurationSeconds(totalDurationSeconds)
                .isActive(active)
                .approved(false);
        if (meta != null) {
            builder.runId(meta.runId())
                    .candidateLabel(meta.candidateLabel())
                    .objective(meta.objective())
                    .proposalJson(meta.proposalJson());
        }
        RoutePlan saved = routePlanRepository.save(builder.build());

        List<RouteLeg> toSave = new ArrayList<>();
        if (legs != null) {
            for (LegDraft draft : legs) {
                toSave.add(RouteLeg.builder()
                        .routePlan(saved)
                        .legSequence(draft.legSequence())
                        .startStop(draft.startStop())
                        .endStop(draft.endStop())
                        .distanceMeters(draft.distanceMeters())
                        .durationSeconds(draft.durationSeconds())
                        .polyline(draft.polyline())
                        .steps(draft.steps())
                        .build());
            }
        }
        if (!toSave.isEmpty()) {
            routeLegRepository.saveAll(toSave);
        }
        return saved;
    }

    public record LegOverride(
            Integer distanceMeters,
            Integer durationSeconds,
            String polyline,
            List<Map<String, Object>> steps
    ) {
    }

    @Transactional
    public RoutePlan cloneActiveWithLegOverride(
            Trip trip,
            RoutePlan active,
            List<RouteLeg> currentLegs,
            Long targetLegId,
            Integer distanceMeters,
            Integer durationSeconds,
            String polyline
    ) {
        return cloneActiveWithLegOverride(
                trip, active, currentLegs, targetLegId, distanceMeters, durationSeconds, polyline, null);
    }

    @Transactional
    public RoutePlan cloneActiveWithLegOverride(
            Trip trip,
            RoutePlan active,
            List<RouteLeg> currentLegs,
            Long targetLegId,
            Integer distanceMeters,
            Integer durationSeconds,
            String polyline,
            List<Map<String, Object>> steps
    ) {
        Map<Long, LegOverride> overrides = new HashMap<>();
        if (targetLegId != null) {
            overrides.put(targetLegId, new LegOverride(distanceMeters, durationSeconds, polyline, steps));
        }
        return cloneActiveWithLegOverrides(trip, active, currentLegs, overrides);
    }

    /** Clone the active plan, replacing every listed leg's geometry; other legs keep their current polyline. */
    @Transactional
    public RoutePlan cloneActiveWithLegOverrides(
            Trip trip,
            RoutePlan active,
            List<RouteLeg> currentLegs,
            Map<Long, LegOverride> overrides
    ) {
        Map<Long, LegOverride> map = overrides == null ? Map.of() : overrides;
        List<LegDraft> drafts = new ArrayList<>();
        int totalDistance = 0;
        int totalDuration = 0;
        for (RouteLeg leg : currentLegs) {
            LegOverride override = leg.getId() != null ? map.get(leg.getId()) : null;
            int distance = override != null && override.distanceMeters() != null
                    ? override.distanceMeters()
                    : zero(leg.getDistanceMeters());
            int duration = override != null && override.durationSeconds() != null
                    ? override.durationSeconds()
                    : zero(leg.getDurationSeconds());
            String line = override != null && override.polyline() != null ? override.polyline() : leg.getPolyline();
            List<Map<String, Object>> stepList = override != null && override.steps() != null
                    ? override.steps()
                    : leg.getSteps();
            drafts.add(new LegDraft(
                    leg.getLegSequence(),
                    leg.getStartStop(),
                    leg.getEndStop(),
                    distance,
                    duration,
                    line,
                    stepList));
            totalDistance += distance;
            totalDuration += duration;
        }
        return persistNewActivePlan(trip, totalDistance, totalDuration, drafts);
    }

    private static int zero(Integer value) {
        return value == null ? 0 : value;
    }
}
