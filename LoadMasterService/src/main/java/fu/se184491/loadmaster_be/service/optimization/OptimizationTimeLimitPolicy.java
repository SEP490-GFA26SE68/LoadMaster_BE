package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Giới hạn thời gian (giây) của một lần tối ưu xếp hàng, tăng theo số kiện gửi sang OptimizeService.
 * Bậc cấu hình ở {@code app.optimization.time-limit} ("tối đa số kiện=giây", ngăn bằng dấu phẩy, số kiện tăng dần);
 * chuyến nhiều kiện hơn bậc cuối dùng {@code above-max-seconds}. Kết quả luôn nằm trong 10–600 giây, khoảng
 * OptimizeService nhận ({@code time_limit_sec}).
 */
@Component
public class OptimizationTimeLimitPolicy {
    public static final int MIN_SECONDS = 10;
    public static final int MAX_SECONDS = 600;

    private record Tier(long maxPackages, int seconds) {}

    private final CargoPackageRepository packages;
    private final List<Tier> tiers;
    private final int aboveMaxSeconds;

    public OptimizationTimeLimitPolicy(
            CargoPackageRepository packages,
            @Value("${app.optimization.time-limit.tiers:150=90,300=180,600=300}") String tiers,
            @Value("${app.optimization.time-limit.above-max-seconds:300}") int aboveMaxSeconds) {
        this.packages = packages;
        this.tiers = parse(tiers);
        this.aboveMaxSeconds = clamp(aboveMaxSeconds);
    }

    /** Giới hạn cho lần chạy của chuyến, theo số kiện OptimizeService sẽ đọc lúc này. */
    public int secondsForTrip(Long tripId) {
        return secondsForPackages(packages.countPackagesSentToOptimizer(tripId));
    }

    /** Bậc đầu tiên có số kiện tối đa không nhỏ hơn {@code packageCount}; vượt mọi bậc thì {@code above-max-seconds}. */
    public int secondsForPackages(long packageCount) {
        for (Tier tier : tiers) {
            if (packageCount <= tier.maxPackages()) return tier.seconds();
        }
        return aboveMaxSeconds;
    }

    private static List<Tier> parse(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalStateException("app.optimization.time-limit.tiers must not be empty");
        }
        List<Tier> parsed = new ArrayList<>();
        long previous = -1;
        for (String part : spec.split(",")) {
            String[] pair = part.trim().split("=");
            if (pair.length != 2) {
                throw new IllegalStateException("Invalid optimization time-limit tier: '" + part.trim() + "'");
            }
            long maxPackages;
            int seconds;
            try {
                maxPackages = Long.parseLong(pair[0].trim());
                seconds = Integer.parseInt(pair[1].trim());
            } catch (NumberFormatException ex) {
                throw new IllegalStateException("Invalid optimization time-limit tier: '" + part.trim() + "'", ex);
            }
            if (maxPackages <= previous || maxPackages < 0) {
                throw new IllegalStateException("Optimization time-limit tiers must have increasing package counts");
            }
            previous = maxPackages;
            parsed.add(new Tier(maxPackages, clamp(seconds)));
        }
        return List.copyOf(parsed);
    }

    private static int clamp(int seconds) {
        return Math.max(MIN_SECONDS, Math.min(MAX_SECONDS, seconds));
    }
}
