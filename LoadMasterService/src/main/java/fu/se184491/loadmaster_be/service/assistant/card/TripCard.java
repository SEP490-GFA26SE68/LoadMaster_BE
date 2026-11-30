package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Phần chung của các thẻ điều phối: tra chuyến trong công ty của người hỏi, kiểm chuyến còn Nháp / Đã lập kế hoạch, và dựng
 * dòng chi tiết đúng dạng ứng dụng đọc (số nguyên không dấu phân cách, số thập phân dấu chấm một chữ số lẻ, giờ ISO tới
 * giây). Chỉ điều phối viên, như các API mà thẻ gọi.
 */
abstract class TripCard implements ActionCard {

    /** Giờ địa phương ISO tới giây, đúng dạng ứng dụng đọc; giây lẻ bị cắt. */
    private static final DateTimeFormatter DEPARTURE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    protected final CurrentUserService currentUser;
    protected final TripLookupHelper trips;

    TripCard(CurrentUserService currentUser, TripLookupHelper trips) {
        this.currentUser = currentUser;
        this.trips = trips;
    }

    @Override
    public Set<UserRole> roles() {
        return EnumSet.of(UserRole.DISPATCHER);
    }

    /**
     * Chuyến theo mã, trong công ty của người hỏi; {@code null} khi không có mã hay chuyến không tra được (của công ty khác
     * thì như không có).
     */
    protected final Trip findTrip(String tripCode) {
        if (!StringUtils.hasText(tripCode)) {
            return null;
        }
        try {
            return trips.requireTrip(tripCode, currentUser.getCurrentCompanyId());
        } catch (AppException e) {
            return null;
        }
    }

    /** Chuyến người dùng nói tới: mã mô hình nêu, không thì chuyến đang xem. */
    protected static String tripCodeOf(CardRequest request, String currentTripCode) {
        return StringUtils.hasText(request.tripCode()) ? request.tripCode() : currentTripCode;
    }

    /** Chuyến còn sửa được kế hoạch: Nháp hay Đã lập kế hoạch. */
    protected static boolean isOpen(Trip trip) {
        return trip.getStatus() == TripStatus.DRAFT || trip.getStatus() == TripStatus.PLANNED;
    }

    protected final Long companyId() {
        return currentUser.getCurrentCompanyId();
    }

    /** Thẻ của chuyến với các dòng chi tiết, cảnh báo và mã đích đã định; không có dòng thẻ (một việc). */
    protected static ActionProposal proposalOf(Trip trip, String type, List<ActionProposal.Detail> details,
                                               String warning, ActionProposal.Target target, Integer creditCost,
                                               Integer creditBalance) {
        String tripName = StringUtils.hasText(trip.getTripName()) ? trip.getTripName() : null;
        return new ActionProposal(ActionProposal.newId(), type, trip.getId(), trip.getTripCode(), tripName, false,
                List.of(), details, warning, target, creditCost, creditBalance, List.of());
    }

    /** Thêm một dòng chi tiết; giá trị {@code null} (hệ thống không có số đó) thì không có dòng. */
    protected static void add(List<ActionProposal.Detail> details, String code, String value) {
        if (value != null) {
            details.add(new ActionProposal.Detail(code, value));
        }
    }

    protected static String whole(long number) {
        return Long.toString(number);
    }

    /** Một chữ số lẻ, dấu chấm (không theo ngôn ngữ máy). */
    protected static String tenth(double number) {
        return String.format(Locale.ROOT, "%.1f", number);
    }

    /** Giờ xuất phát của chuyến theo dạng ứng dụng đọc; chưa đặt giờ thì {@code null}. */
    protected static String departureOf(Trip trip) {
        LocalDateTime departure = trip.getDepartureTime();
        return departure == null ? null : departure.truncatedTo(ChronoUnit.SECONDS).format(DEPARTURE_FORMAT);
    }

    /** Tên hiển thị một dòng, như prompt: nháy kép bỏ, ký tự điều khiển thành khoảng trắng; trống thì {@code null}. */
    protected static String shown(String name) {
        return AssistantPromptBuilder.shownName(name);
    }
}
