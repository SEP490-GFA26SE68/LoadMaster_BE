package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.credit.CreditBalanceResponse;
import fu.se184491.loadmaster_be.dto.response.credit.CreditPricingResponse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.optimization.OptimizationJobRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import fu.se184491.loadmaster_be.service.credit.Impl.CreditServiceImpl;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Thẻ chạy tối ưu xếp hàng 3D ({@code POST /api/trips/{tripId}/optimize-loading}), việc tốn credit. Kiểm trước khi bấm:
 * chuyến Đã lập kế hoạch, có xe, chưa có lần tối ưu nào đang chạy (job chờ hay đang chạy), có kiện, và đủ credit, theo thứ tự
 * đó (phép rẻ trước, nạp kiện sau, đọc số dư cuối cùng). Các phép kiểm này là chính sách của thẻ, chặt hơn đường nhận lệnh thật
 * ({@code OptimizationAdmissionService.reserve} chỉ từ chối chuyến Nháp, không kiểm kiện hay job đang chạy); quyền gói, hạng thuật
 * toán, mã {@code Idempotency-Key} và công ty còn hoạt động chỉ được kiểm lúc bấm Xác nhận, không ở thẻ. Job chờ hay đang chạy
 * không có hạn tuổi: một job treo vẫn chặn thẻ.
 *
 * <p><b>Không hoàn toàn chỉ đọc:</b> không giữ chỗ job, không trừ credit, nhưng {@code getBalance} (giao dịch riêng) có thể tạo
 * dòng tài khoản credit của công ty và cấp credit tháng nếu đến hạn, đúng như {@code GET /api/credits/balance} và
 * {@code BriefingFactsCollector}. Vì vậy số dư chỉ được đọc khi mọi phép kiểm rẻ hơn đã qua.
 *
 * <p>Giá một lần chạy lấy từ nơi định nghĩa giá ({@code getPricing}), số dư từ {@code getBalance}. Số dư trống tính là không
 * đủ credit, như {@code deductCredit} (trống tính là 0). Nhánh "không giới hạn" là phòng thủ: dịch vụ hiện không bao giờ
 * báo {@code unlimited}, nhưng nếu một ngày báo thì thẻ không có số dư và số dư không được đọc.
 */
@Component
public class RunOptimizationCard extends TripCard {

    /** Job chưa kết thúc: ứng dụng nào bấm chạy thêm lúc này sẽ đụng lần chạy đang có. */
    private static final Set<OptimizationJobStatus> UNFINISHED =
            EnumSet.of(OptimizationJobStatus.PENDING, OptimizationJobStatus.RUNNING);

    /** Độ dài tối đa của cả dòng xe (tên và biển số cùng nhau): bằng giới hạn của một tên một dòng trong prompt. */
    private static final int MAX_VEHICLE_LENGTH = 120;

    private final DeliveryStopRepository deliveryStops;
    private final TripPackageResolver packages;
    private final OptimizationJobRepository jobs;
    private final CreditService credits;

    public RunOptimizationCard(CurrentUserService currentUser, TripLookupHelper trips,
                               DeliveryStopRepository deliveryStops, TripPackageResolver packages,
                               OptimizationJobRepository jobs, CreditService credits) {
        super(currentUser, trips);
        this.deliveryStops = deliveryStops;
        this.packages = packages;
        this.jobs = jobs;
        this.credits = credits;
    }

    @Override
    public String type() {
        return ActionProposal.RUN_OPTIMIZATION;
    }

    @Override
    public CardDraft draft(CardRequest request, AssistantTurn turn) {
        Trip trip = findTrip(tripCodeOf(request, turn.currentTripCode()));
        if (trip == null) {
            return CardDraft.of(CardDraft.TRIP_NOT_FOUND);
        }
        if (trip.getStatus() != TripStatus.PLANNED) {
            return CardDraft.of(CardDraft.NOT_PLANNED);
        }
        // Phép kiểm rẻ trước (một trường của chuyến, một truy vấn tồn tại), rồi mới nạp kiện, rồi mới đọc credit
        Vehicle vehicle = trip.getVehicle();
        if (vehicle == null) {
            return CardDraft.of(CardDraft.NO_VEHICLE);
        }
        if (jobs.existsByTripIdAndStatusIn(trip.getId(), UNFINISHED)) {
            return CardDraft.of(CardDraft.RUNNING);
        }
        long stops = deliveryStops.countByTripId(trip.getId());
        int packageCount = packages.packagesOfTrip(trip.getId()).size();
        if (packageCount == 0) {
            return CardDraft.of(CardDraft.NO_PACKAGES);
        }
        Long companyId = companyId();
        CreditPricingResponse pricing = credits.getPricing(companyId);
        int cost = pricing == null || pricing.getOptimizationCost() == null
                ? CreditServiceImpl.INITIAL_OPTIMIZATION_CREDIT_COST : pricing.getOptimizationCost();
        // Phòng thủ: dịch vụ hiện không bao giờ báo "không giới hạn" (mọi gói đều trừ credit)
        boolean unlimited = pricing != null && Boolean.TRUE.equals(pricing.getUnlimited());
        Integer balance = unlimited ? null : balanceOf(credits.getBalance(companyId));
        // Số dư trống là 0, như lúc nhận lệnh thật (deductCredit): không đủ credit
        if (!unlimited && (balance == null || balance < cost)) {
            return CardDraft.of(CardDraft.NO_CREDIT);
        }
        List<ActionProposal.Detail> details = new ArrayList<>();
        add(details, ActionProposal.Detail.STOPS, whole(stops));
        add(details, ActionProposal.Detail.PACKAGES, whole(packageCount));
        add(details, ActionProposal.Detail.VEHICLE, vehicleOf(vehicle));
        add(details, ActionProposal.Detail.DEPARTURE, departureOf(trip));
        return CardDraft.proposed(proposalOf(trip, type(), details, ActionProposal.USES_CREDIT, null, cost, balance));
    }

    private static Integer balanceOf(CreditBalanceResponse balance) {
        return balance == null ? null : balance.getBalance();
    }

    /**
     * Tên xe và biển số trên một dòng ({@code Hino 500 (51C-123.45)}); thiếu một trong hai thì chỉ có cái còn lại. Cả dòng có
     * một giới hạn độ dài ({@link #MAX_VEHICLE_LENGTH}): quá thì tên nhường chỗ (biển số giữ nguyên), không phải mỗi nửa một
     * giới hạn.
     */
    private static String vehicleOf(Vehicle vehicle) {
        String name = shown(vehicle.getName());
        String plate = shown(vehicle.getLicensePlate());
        if (name == null || plate == null) {
            return cut(name != null ? name : plate, MAX_VEHICLE_LENGTH);
        }
        int roomForName = MAX_VEHICLE_LENGTH - plate.length() - " ()".length();
        if (roomForName < 1) {
            return cut(plate, MAX_VEHICLE_LENGTH);
        }
        return cut(name, roomForName) + " (" + plate + ")";
    }

    /** Cắt còn tối đa {@code max} ký tự (không để lại nửa cặp thay thế UTF-16, không để khoảng trắng cuối); {@code null} giữ nguyên. */
    private static String cut(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end).stripTrailing();
    }
}
