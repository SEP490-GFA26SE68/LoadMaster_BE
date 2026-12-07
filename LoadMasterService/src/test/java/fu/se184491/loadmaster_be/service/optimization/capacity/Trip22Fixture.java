package fu.se184491.loadmaster_be.service.optimization.capacity;

import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Dữ liệu giả dựng lại chuyến 22 (TRIP-6BF2DC2E-FB9) ngày 07/12: xe 4 Isuzu NQR 550, lòng thùng 570 × 210 × 215 cm
 * (25,7 m³), tải 5.500 kg; 872 kiện = 75,7 m³, 6.432 kg; 460 kiện bắt buộc xếp = 32,2 m³; 816 thùng carton có hồ sơ
 * stackable = false, σ = 0. Job chạy 60 giây rồi NO_SOLUTION. Kích thước từng nhóm là số chọn cho khớp các tổng đó.
 */
public final class Trip22Fixture {

    public final Company company = Company.builder().id(5L).status(CompanyStatus.ACTIVE).build();
    public final Vehicle vehicle = Vehicle.builder().id(4L).name("Isuzu NQR 550").vehicleType(VehicleType.builder()
            .innerLength(570).innerWidth(210).innerHeight(215).maxPayloadKg(new BigDecimal("5500")).build()).build();
    public final Trip trip = Trip.builder().id(22L).company(company).vehicle(vehicle).build();
    public final List<CargoPackage> packages = new ArrayList<>();
    public final List<CargoPackagePackingProfile> profiles = new ArrayList<>();

    public Trip22Fixture() {
        // 460 thùng bắt buộc xếp, không chịu hàng đè: 50 × 40 × 35 cm = 0,07 m³, 7 kg.
        add(460, "50", "40", "35", "7", true, true);
        // 356 thùng không bắt buộc, không chịu hàng đè: 50 × 50 × 40 cm = 0,1 m³, 8 kg.
        add(356, "50", "50", "40", "8", false, true);
        // 46 + 10 kiện không có hồ sơ: 0,15 m³ / 6 kg và 0,1 m³ / 8,8 kg.
        add(46, "60", "50", "50", "6", false, false);
        add(10, "50", "50", "40", "8.8", false, false);
    }

    private void add(int count, String length, String width, String height, String weight, boolean mustLoad,
                     boolean carton) {
        for (int i = 0; i < count; i++) {
            long id = packages.size() + 1L;
            CargoPackage cargoPackage = CargoPackage.builder().id(id).packageCode("PK-" + id).company(company)
                    .actualLength(new BigDecimal(length)).actualWidth(new BigDecimal(width))
                    .actualHeight(new BigDecimal(height)).actualWeightKg(new BigDecimal(weight)).build();
            packages.add(cargoPackage);
            if (carton) {
                profiles.add(CargoPackagePackingProfile.builder().id(id).cargoPackage(cargoPackage)
                        .stackable(false).topLoadCapacityKgM2(BigDecimal.ZERO).mustLoad(mustLoad).build());
            }
        }
    }

    public List<TripCapacityCheck.Item> items() {
        List<TripCapacityCheck.Item> items = new ArrayList<>();
        for (CargoPackage cargoPackage : packages) {
            CargoPackagePackingProfile profile = profiles.stream()
                    .filter(p -> p.getCargoPackage() == cargoPackage).findFirst().orElse(null);
            items.add(TripCapacityCheck.itemOf(cargoPackage, profile));
        }
        return items;
    }
}
