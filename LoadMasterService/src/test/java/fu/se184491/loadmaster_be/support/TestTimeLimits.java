package fu.se184491.loadmaster_be.support;

import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.service.optimization.OptimizationTimeLimitPolicy;

import static org.mockito.Mockito.mock;

/** Giới hạn thời gian tối ưu cho test không đọc kiện: bậc mặc định, chuyến 0 kiện nên luôn 60 giây. */
public final class TestTimeLimits {
    private TestTimeLimits() {}

    public static OptimizationTimeLimitPolicy sixtySeconds() {
        return new OptimizationTimeLimitPolicy(mock(CargoPackageRepository.class), "150=60,300=90,600=120", 180);
    }
}
