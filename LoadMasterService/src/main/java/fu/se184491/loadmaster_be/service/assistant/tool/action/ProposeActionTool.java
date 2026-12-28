package fu.se184491.loadmaster_be.service.assistant.tool.action;

import com.fasterxml.jackson.annotation.JsonInclude;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.card.ActionCard;
import fu.se184491.loadmaster_be.service.assistant.card.ActionCards;
import fu.se184491.loadmaster_be.service.assistant.card.CardDraft;
import fu.se184491.loadmaster_be.service.assistant.card.CardLabels;
import fu.se184491.loadmaster_be.service.assistant.card.CardRequest;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.output.LinkCatalog;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Soạn thẻ điều phối ({@code propose_action}): một công cụ cho năm việc (tối ưu tuyến, duyệt phương án tuyến, chạy tối ưu 3D,
 * duyệt phương án xếp hàng, duyệt đơn nhận chuyến), chuyển cho {@link ActionCard} của loại đó. Công cụ chỉ đọc: không ghi
 * gì và không gọi API thao tác nào; thẻ đi trong câu trả lời tới ứng dụng của chính người hỏi, họ kiểm rồi bấm Xác nhận và
 * ứng dụng gọi API bằng token của họ, nên quyền, khoá và mọi phép kiểm vẫn là của API đó.
 *
 * <p>Chỉ điều phối viên và chỉ khi ứng dụng khai vẽ được thẻ điều phối ({@link #needsCards()}, {@code proposal_v2}). Mỗi lượt
 * một thẻ, chung với {@code propose_assign_requirements}; thẻ bị từ chối không dùng hết một thẻ của lượt. Mô hình chỉ nhận
 * trạng thái và chữ tiếng Việt (tóm tắt, và những gì người dùng thấy trên thẻ): mã số nội bộ của chuyến, bản tuyến, phương
 * án, đơn chỉ nằm trong thẻ gửi ứng dụng. {@code nextSteps} là các bước còn lại của một kế hoạch nhiều bước (chỉ tên loại
 * thẻ), đi theo thẻ để ứng dụng hiện và để lượt sau mô hình biết còn gì.
 */
@Component
@RequiredArgsConstructor
public class ProposeActionTool implements AssistantTool {

    public static final String NAME = "propose_action";

    private final ActionCards cards;

    /**
     * Kết quả đưa lại cho mô hình: trạng thái, một câu tóm tắt và các dòng người dùng thấy trên thẻ. Không có mã số nào; trường
     * trống thì vắng.
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Result(String status, String summary, List<String> onCard) {
    }

    @Override
    public Set<UserRole> roles() {
        return EnumSet.of(UserRole.DISPATCHER);
    }

    @Override
    public boolean needsCards() {
        return true;
    }

    @Tool(name = NAME, description = """
            Soạn một thẻ để người dùng xác nhận một việc điều phối; không ghi gì: người dùng tự kiểm thẻ rồi bấm Xác nhận, \
            và ứng dụng làm việc đó bằng quyền của họ. action: OPTIMIZE_ROUTE tối ưu tuyến của chuyến; APPROVE_ROUTE duyệt \
            phương án tuyến A/B/C của lần tối ưu tuyến mới nhất (cần option; duyệt xong các phương án xếp hàng của chuyến \
            thành lỗi thời); RUN_OPTIMIZATION chạy tối ưu xếp hàng 3D (tốn credit; chuyến phải Đã lập kế hoạch, có kiện và \
            xe); APPROVE_PLAN duyệt phương án xếp hàng A/B/C của lần chạy mới nhất (cần option; phương án phải xếp đủ kiện; \
            duyệt xong không hoàn tác được); APPROVE_CLAIM duyệt đơn nhận chuyến của tài xế (cần claimRef, ký hiệu DN… do công cụ đọc đơn nhận \
            chuyến cấp trong lượt này; chuyến lấy từ ký hiệu DN, tripCode bị bỏ qua). Chuyến bỏ trống là chuyến đang xem. Mỗi lượt chỉ một thẻ: việc tiếp theo của một \
            kế hoạch nhiều bước để lượt sau, và ghi các việc đó vào nextSteps. PROPOSED: thẻ đã soạn, summary nói thẻ gì \
            và onCard là những gì người dùng thấy trên thẻ; hãy nói đúng với đó và nhắc người dùng bấm Xác nhận, đừng nói \
            việc đã xong. Trạng thái khác: không có thẻ, summary nói lý do (NO_STOPS chuyến chưa có điểm giao, \
            MISSING_COORDINATES điểm giao thiếu toạ độ, NO_OPTION không có phương án đó, ALREADY_APPROVED đã duyệt, \
            NOT_PLANNED chuyến chưa Đã lập kế hoạch, NO_PACKAGES chưa có kiện, NO_VEHICLE chưa có xe, RUNNING đang có lần \
            tối ưu chạy, NO_CREDIT thiếu credit, STALE phương án lỗi thời, INCOMPLETE phương án còn kiện chưa xếp, UNKNOWN_REF ký hiệu đơn không đúng, \
            TRIP_HAS_DRIVER chuyến đã có tài xế, TRIP_NOT_EDITABLE chuyến không còn sửa được, TRIP_NOT_FOUND, \
            LIMIT_REACHED lượt này đã có một thẻ).""")
    public Result propose(
            @ToolParam(description = """
                    Việc cần soạn thẻ: OPTIMIZE_ROUTE, APPROVE_ROUTE, RUN_OPTIMIZATION, APPROVE_PLAN hoặc APPROVE_CLAIM""")
            String action,
            @ToolParam(required = false, description = """
                    Mã chuyến dạng TRIP-…; bỏ trống là chuyến người dùng đang xem (dòng "Mã chuyến đang xem"); lấy từ \
                    kết quả công cụ hoặc ngữ cảnh lượt, không tự đặt. Với APPROVE_CLAIM bị bỏ qua: chuyến là chuyến của đơn \
                    ghi ở claimRef""")
            String tripCode,
            @ToolParam(required = false, description = """
                    Phương án A, B hoặc C, cho APPROVE_ROUTE và APPROVE_PLAN; lấy từ get_route_options hoặc compare_plans \
                    trong lượt này""")
            String option,
            @ToolParam(required = false, description = """
                    Ký hiệu đơn nhận chuyến (DN1, DN2…) cho APPROVE_CLAIM, đúng như công cụ đọc đơn nhận chuyến đã trả \
                    trong lượt này""")
            String claimRef,
            @ToolParam(required = false, description = """
                    Các việc còn lại của kế hoạch nhiều bước sau thẻ này, theo thứ tự, chỉ tên loại thẻ (OPTIMIZE_ROUTE, \
                    APPROVE_ROUTE, RUN_OPTIMIZATION, APPROVE_PLAN, APPROVE_CLAIM, ASSIGN_REQUIREMENTS); tối đa 4, không \
                    ghi loại của chính thẻ này""")
            List<String> nextSteps,
            ToolContext context) {
        AssistantTurn turn = AssistantTurn.of(context);
        String type = StringUtils.hasText(action) ? action.strip().toUpperCase(Locale.ROOT) : null;
        ActionCard card = cards.find(type).orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT));
        if (turn.scope().roles().stream().noneMatch(card.roles()::contains)) {
            throw new AppException(ErrorCode.UNAUTHORIZED);
        }
        if (turn.proposal() != null) {
            return refused(CardDraft.LIMIT_REACHED);
        }
        // Mã chuyến mô hình nói phải đúng dạng TRIP-…: sai dạng là không có chuyến, không tra gì và không lùi về chuyến đang
        // xem (mô hình đã chủ ý chỉ một chuyến khác). Bỏ trống mới là chuyến đang xem. Riêng APPROVE_CLAIM bỏ qua tripCode
        // (chuyến là chuyến của đơn ở claimRef, như mô tả công cụ nói), kể cả khi nó sai dạng.
        boolean ignoresTripCode = ActionProposal.APPROVE_CLAIM.equals(card.type());
        String named = !ignoresTripCode && StringUtils.hasText(tripCode)
                ? tripCode.strip().toUpperCase(Locale.ROOT) : null;
        if (named != null && !LinkCatalog.isTripCode(named)) {
            return refused(CardDraft.TRIP_NOT_FOUND);
        }
        CardDraft draft = card.draft(new CardRequest(named, blankToNull(option), blankToNull(claimRef)), turn);
        if (draft.proposal() == null) {
            return refused(draft.status());
        }
        // Bước tiếp chỉ có nghĩa khi ứng dụng vẽ được thẻ điều phối: nó hiện chúng dưới thẻ
        List<String> steps = turn.scope().showsCards() ? CardLabels.nextSteps(nextSteps, card.type()) : List.of();
        ActionProposal proposal = draft.proposal().withNextSteps(steps);
        if (!turn.propose(proposal)) {
            return refused(CardDraft.LIMIT_REACHED);
        }
        return new Result(CardDraft.PROPOSED, CardLabels.summary(draft), CardLabels.onCard(proposal));
    }

    private static Result refused(String status) {
        return new Result(status, CardLabels.summary(CardDraft.of(status)), List.of());
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }
}
