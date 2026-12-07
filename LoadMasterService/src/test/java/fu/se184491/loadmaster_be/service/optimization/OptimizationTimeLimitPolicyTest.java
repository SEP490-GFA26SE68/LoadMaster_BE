package fu.se184491.loadmaster_be.service.optimization;

import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Bậc giới hạn thời gian theo số kiện: mặc định của application.yml, kẹp 10–600, cấu hình sai thì không khởi động. */
class OptimizationTimeLimitPolicyTest {
    private final CargoPackageRepository packages = mock(CargoPackageRepository.class);
    private final OptimizationTimeLimitPolicy defaults =
            new OptimizationTimeLimitPolicy(packages, "150=60,300=90,600=120", 180);

    @ParameterizedTest(name = "{0} kiện -> {1} giây")
    @CsvSource({"0,60", "1,60", "136,60", "150,60", "151,90", "300,90", "301,120", "500,120", "600,120",
            "601,180", "1000,180", "100000,180"})
    void defaultTiersFollowPackageCount(long packageCount, int seconds) {
        assertEquals(seconds, defaults.secondsForPackages(packageCount));
    }

    @Test
    void tripLimitUsesThePackagesTheOptimizerWillRead() {
        when(packages.countPackagesSentToOptimizer(22L)).thenReturn(500L);
        assertEquals(120, defaults.secondsForTrip(22L));
        verify(packages).countPackagesSentToOptimizer(22L);
    }

    @Test
    void everyValueIsClampedToTheOptimizerRange() {
        var policy = new OptimizationTimeLimitPolicy(packages, "100=5, 200=900", 1000);
        assertEquals(10, policy.secondsForPackages(50));
        assertEquals(600, policy.secondsForPackages(150));
        assertEquals(600, policy.secondsForPackages(5000));
        assertEquals(10, new OptimizationTimeLimitPolicy(packages, "100=60", 1).secondsForPackages(101));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "150", "150=60,abc=90", "150=60,150=90", "300=60,150=90", "-1=60", "150=60=1"})
    void malformedTiersFailAtStartup(String tiers) {
        assertThrows(IllegalStateException.class, () -> new OptimizationTimeLimitPolicy(packages, tiers, 180));
    }
}
