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
 * Thẻ chạy tối ưu xếp hàng 3D ({@code POST /api/trips/{tripId}/optimize-loading}), việc tốn credit. Kiểm trước điều API sẽ
 * từ chối: chuyến Đã lập kế hoạch, có kiện, có xe, chưa có lần tối ưu nào đang chạy (job chờ hay đang chạy), và đủ credit.
 * Chỉ đọc: không giữ chỗ job, không trừ credit. Giá một lần chạy lấy từ nơi định nghĩa giá ({@code getPricing}), số dư từ
 * {@code getBalance}; hạng không giới hạn thì thẻ không có số dư và số dư không bao giờ được đọc.
 */
@Component
public class RunOptimizationCard extends TripCard {

    /** Job chưa kết thúc: ứng dụng nào bấm chạy thêm lúc này sẽ đụng lần chạy đang có. */
    private static final Set<OptimizationJobStatus> UNFINISHED =
            EnumSet.of(OptimizationJobStatus.PENDING, OptimizationJobStatus.RUNNING);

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
        long stops = deliveryStops.countByTripId(trip.getId());
        int packageCount = packages.packagesOfTrip(trip.getId()).size();
        if (packageCount == 0) {
            return CardDraft.of(CardDraft.NO_PACKAGES);
        }
        Vehicle vehicle = trip.getVehicle();
        if (vehicle == null) {
            return CardDraft.of(CardDraft.NO_VEHICLE);
        }
        if (jobs.existsByTripIdAndStatusIn(trip.getId(), UNFINISHED)) {
            return CardDraft.of(CardDraft.RUNNING);
        }
        Long companyId = companyId();
        CreditPricingResponse pricing = credits.getPricing(companyId);
        int cost = pricing == null || pricing.getOptimizationCost() == null
                ? CreditServiceImpl.INITIAL_OPTIMIZATION_CREDIT_COST : pricing.getOptimizationCost();
        boolean unlimited = pricing != null && Boolean.TRUE.equals(pricing.getUnlimited());
        Integer balance = unlimited ? null : balanceOf(credits.getBalance(companyId));
        // Không biết số dư thì không chặn: lỗi thật (nếu có) là của API khi người dùng bấm
        if (balance != null && balance < cost) {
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

    /** Tên xe và biển số trên một dòng ({@code Hino 500 (51C-123.45)}); thiếu một trong hai thì chỉ có cái còn lại. */
    private static String vehicleOf(Vehicle vehicle) {
        String name = shown(vehicle.getName());
        String plate = shown(vehicle.getLicensePlate());
        if (name != null && plate != null) {
            return name + " (" + plate + ")";
        }
        return name != null ? name : plate;
    }
}
