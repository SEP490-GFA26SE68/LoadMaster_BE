package fu.se184491.loadmaster_be.service.assistant.tool.action;

import com.fasterxml.jackson.annotation.JsonInclude;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.card.CardLabels;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.output.LinkCatalog;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Soạn thẻ đề xuất đưa yêu cầu giao vào chuyến ({@code propose_assign_requirements}). Công cụ chỉ đọc: không ghi gì, và
 * không bao giờ gọi {@code assignRequirementToTrip}. Thẻ đi trong câu trả lời tới ứng dụng của chính người hỏi; họ kiểm
 * rồi bấm Xác nhận, và ứng dụng gọi {@code POST /api/trips/{tripId}/delivery-requirements/{requirementId}} bằng token của họ,
 * nên quyền, khoá và mọi phép kiểm vẫn là của API đó.
 *
 * <p>Chỉ điều phối viên (như API gán) và chỉ khi ứng dụng khai vẽ được thẻ ({@link #needsProposal()}). Mô hình chỉ nói
 * ký hiệu {@code R1}, {@code R2}… do {@code list_delivery_requirements} cấp trong lượt này, hoặc ký hiệu của thẻ gần nhất
 * trong hội thoại ({@link AssistantTurn#seedRef}, ghi ở ngữ cảnh lượt); mã số của yêu cầu và chuyến
 * chỉ nằm trong thẻ, không bao giờ trong kết quả đưa lại cho mô hình; thẻ mang thêm tên chuyến ({@code Trip.tripName},
 * trống thì {@code null}) để người dùng nhận ra chuyến. Chuyến và từng yêu cầu được tra theo công ty của
 * người hỏi, nên của công ty khác thì như không có.
 */
@Component
@RequiredArgsConstructor
public class ProposeAssignTool implements AssistantTool {

    public static final String NAME = "propose_assign_requirements";

    /** Trạng thái trong {@link Result#status()}. */
    public static final String PROPOSED = "PROPOSED";
    public static final String NOTHING_TO_ASSIGN = "NOTHING_TO_ASSIGN";
    public static final String TRIP_NOT_FOUND = "TRIP_NOT_FOUND";
    public static final String TRIP_NOT_EDITABLE = "TRIP_NOT_EDITABLE";
    public static final String UNKNOWN_REF = "UNKNOWN_REF";
    public static final String TOO_MANY = "TOO_MANY";
    public static final String LIMIT_REACHED = "LIMIT_REACHED";

    /** Lý do một yêu cầu không vào thẻ, trong {@link Skipped#reason()}. */
    public static final String NOT_PENDING = "NOT_PENDING";
    public static final String PACKAGES_INCOMPLETE = "PACKAGES_INCOMPLETE";

    private final CurrentUserService currentUser;
    private final TripLookupHelper trips;
    private final DeliveryRequirementService requirements;

    /**
     * Kết quả đưa lại cho mô hình: trạng thái và các yêu cầu bị bỏ qua (ký hiệu và lý do). Không có mã số nào.
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Result(String status, List<Skipped> skipped) {
    }

    public record Skipped(String ref, String reason) {
    }

    @Override
    public Set<UserRole> roles() {
        return EnumSet.of(UserRole.DISPATCHER);
    }

    @Override
    public boolean needsProposal() {
        return true;
    }

    /** Mô tả công cụ: cùng một chữ cho cả hai bản của công cụ (xem {@link ProposeAssignWithStepsTool}). */
    static final String DESCRIPTION = """
            Soạn một thẻ đề xuất đưa yêu cầu giao vào chuyến; không ghi gì. Người dùng tự kiểm thẻ và bấm Xác nhận. \
            refs lấy từ list_delivery_requirements (status PENDING) trong lượt này, hoặc từ dòng "Yêu cầu trên thẻ" \
            của thẻ gần nhất trong ngữ cảnh, tối đa 5. Chuyến bỏ trống là chuyến đang xem. PROPOSED: thẻ đã soạn; \
            skipped là các yêu cầu không đưa vào được (NOT_PENDING không còn \
            chờ, PACKAGES_INCOMPLETE chưa nhận đủ kiện). TOO_MANY: quá 5, gọi lại với 5 yêu cầu có hạn gần nhất và \
            nói còn bao nhiêu yêu cầu chưa vào thẻ. NOTHING_TO_ASSIGN: không yêu cầu nào đưa vào được, lý do ở \
            skipped. TRIP_NOT_EDITABLE: chuyến không còn ở Nháp hay Đã lập kế hoạch. TRIP_NOT_FOUND, UNKNOWN_REF: \
            không có thẻ. LIMIT_REACHED: lượt này đã có một thẻ và thẻ đó vẫn còn; yêu cầu còn lại để lượt sau.""";

    static final String REFS_DESCRIPTION = """
            Ký hiệu (ref) của các yêu cầu giao cần đưa vào chuyến, đúng như list_delivery_requirements đã \
            trả trong lượt này hoặc như ghi ở dòng "Yêu cầu trên thẻ" của thẻ gần nhất trong ngữ cảnh; tối đa 5""";

    static final String TRIP_CODE_DESCRIPTION = """
            Mã chuyến dạng TRIP-…; bỏ trống là chuyến người dùng đang xem (dòng "Mã chuyến đang xem"); lấy \
            từ kết quả công cụ hoặc ngữ cảnh lượt, không tự đặt""";

    /**
     * Bản công cụ cho ứng dụng chỉ khai {@code proposal} (không {@code proposal_v2}): lược đồ và mô tả đúng như trước khi có
     * thẻ điều phối, không có {@code nextSteps}. Ứng dụng khai {@code proposal_v2} thấy {@link ProposeAssignWithStepsTool}
     * cùng tên thay cho bản này ({@code AssistantToolRegistry}).
     */
    @Tool(name = NAME, description = DESCRIPTION)
    public Result propose(
            @ToolParam(description = REFS_DESCRIPTION) List<String> refs,
            @ToolParam(required = false, description = TRIP_CODE_DESCRIPTION) String tripCode,
            ToolContext context) {
        return propose(refs, tripCode, null, context);
    }

    /**
     * Soạn thẻ kèm các bước còn lại của kế hoạch nhiều bước ({@code nextSteps}, chỉ tên loại thẻ). Không phải một công cụ
     * riêng: {@link ProposeAssignWithStepsTool} gọi vào đây. Bước tiếp chỉ đi theo thẻ khi ứng dụng vẽ được thẻ điều phối.
     */
    public Result propose(List<String> refs, String tripCode, List<String> nextSteps, ToolContext context) {
        AssistantTurn turn = AssistantTurn.of(context);
        if (turn.proposal() != null) {
            return new Result(LIMIT_REACHED, List.of());
        }
        // Đến hết bước kiểm ký hiệu thì chưa đọc gì từ cơ sở dữ liệu (kể cả người hỏi)
        Set<String> wanted = normalized(refs);
        if (wanted.size() > ActionProposal.MAX_ITEMS) {
            return new Result(TOO_MANY, List.of());
        }
        for (String ref : wanted) {
            if (turn.requirementOf(ref).isEmpty()) {
                return new Result(UNKNOWN_REF, List.of());
            }
        }
        // Mã chuyến mô hình nói phải đúng dạng TRIP-…: sai dạng là không có chuyến, không tra gì và không lùi về chuyến
        // đang xem (mô hình đã chủ ý chỉ một chuyến khác). Bỏ trống mới là chuyến đang xem.
        String named = StringUtils.hasText(tripCode) ? tripCode.strip().toUpperCase(Locale.ROOT) : null;
        if (named != null && !LinkCatalog.isTripCode(named)) {
            return new Result(TRIP_NOT_FOUND, List.of());
        }
        Long companyId = currentUser.getCurrentCompanyId();
        Trip trip;
        try {
            trip = trips.requireTrip(named != null ? named : turn.currentTripCode(), companyId);
        } catch (AppException e) {
            return new Result(TRIP_NOT_FOUND, List.of());
        }
        // Như bước 2 của assignRequirementToTrip: chỉ chuyến Nháp hay Đã lập kế hoạch nhận thêm điểm giao
        if (trip.getStatus() != TripStatus.DRAFT && trip.getStatus() != TripStatus.PLANNED) {
            return new Result(TRIP_NOT_EDITABLE, List.of());
        }
        List<ActionProposal.Item> items = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        for (String ref : wanted) {
            DeliveryRequirementResponse requirement = loadRequirement(companyId, turn.requirementOf(ref).orElseThrow());
            if (requirement == null || !isPending(requirement)) {
                skipped.add(new Skipped(ref, NOT_PENDING));
            } else if (!hasAllPackages(requirement)) {
                skipped.add(new Skipped(ref, PACKAGES_INCOMPLETE));
            } else {
                items.add(new ActionProposal.Item(requirement.getId(), requirement.getCustomerName(),
                        requirement.getDestination(), requirement.getDeadline(),
                        requirement.getReceivedPackageCount()));
            }
        }
        if (items.isEmpty()) {
            return new Result(NOTHING_TO_ASSIGN, List.copyOf(skipped));
        }
        // PLANNED về Nháp khi thêm điểm giao (invalidateRoute của assignRequirementToTrip); DRAFT giữ nguyên
        boolean backToDraft = trip.getStatus() == TripStatus.PLANNED;
        // Tên chuyến chỉ để người dùng nhận ra chuyến trên thẻ; chưa đặt tên (trống) thì null, không đưa cho mô hình
        String tripName = StringUtils.hasText(trip.getTripName()) ? trip.getTripName() : null;
        ActionProposal proposal = new ActionProposal(ActionProposal.newId(), ActionProposal.ASSIGN_REQUIREMENTS,
                trip.getId(), trip.getTripCode(), tripName, backToDraft, items);
        // Bước tiếp chỉ có nghĩa khi ứng dụng vẽ được thẻ điều phối: nó hiện chúng dưới thẻ
        if (turn.scope() != null && turn.scope().showsCards()) {
            proposal = proposal.withNextSteps(CardLabels.nextSteps(nextSteps, ActionProposal.ASSIGN_REQUIREMENTS));
        }
        if (!turn.propose(proposal)) {
            return new Result(LIMIT_REACHED, List.of());
        }
        return new Result(PROPOSED, List.copyOf(skipped));
    }

    /** Ký hiệu đã bỏ khoảng trắng đầu cuối và viết hoa, theo thứ tự đưa vào; ký hiệu trùng tính một lần. */
    private static Set<String> normalized(List<String> refs) {
        Set<String> out = new LinkedHashSet<>();
        if (refs != null) {
            for (String ref : refs) {
                out.add(ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT));
            }
        }
        return out;
    }

    /** Yêu cầu của công ty người hỏi; không còn hay của công ty khác ({@code AppException}) thì {@code null}. */
    private DeliveryRequirementResponse loadRequirement(Long companyId, Long requirementId) {
        try {
            return requirements.getById(companyId, requirementId);
        } catch (AppException e) {
            return null;
        }
    }

    /** Bước 4 của {@code assignRequirementToTrip}: còn chờ xếp chuyến và chưa thuộc chuyến nào. */
    private static boolean isPending(DeliveryRequirementResponse requirement) {
        return requirement.getStatus() == DeliveryRequirementStatus.PENDING && requirement.getTripId() == null;
    }

    /**
     * Bước 5 của {@code assignRequirementToTrip}: dự kiến ít nhất một kiện và đã nhận không ít hơn dự kiến. Hàm đó tính
     * ngay trong giao dịch ghi nên không có hàm dùng lại; đây tính từ cùng hai số mà màn yêu cầu giao hiển thị.
     */
    private static boolean hasAllPackages(DeliveryRequirementResponse requirement) {
        Integer expected = requirement.getExpectedPackageCount();
        Integer received = requirement.getReceivedPackageCount();
        return expected != null && expected >= 1 && received != null && received >= expected;
    }
}
