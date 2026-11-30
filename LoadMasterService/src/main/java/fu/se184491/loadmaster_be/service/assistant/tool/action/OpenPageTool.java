package fu.se184491.loadmaster_be.service.assistant.tool.action;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.output.LinkTarget;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import static fu.se184491.loadmaster_be.service.assistant.tool.action.LinkTool.ALREADY_OPEN;
import static fu.se184491.loadmaster_be.service.assistant.tool.action.LinkTool.LIMIT_REACHED;
import static fu.se184491.loadmaster_be.service.assistant.tool.action.LinkTool.NOT_AVAILABLE;
import static fu.se184491.loadmaster_be.service.assistant.tool.action.LinkTool.OPENING;

/**
 * Mở một màn ngay khi câu trả lời hiện ra ({@code open_page}), kèm liên kết dưới câu trả lời. Chỉ có khi ứng dụng khách
 * khai mở được màn ({@link #needsOpenPage()}): app di động và web bản cũ bỏ qua {@code navigate}, nên với chúng mô hình
 * chỉ có {@link LinkTool}. Đích, quyền và phép kiểm "đang ở màn đó" là của {@link LinkTool}; mỗi lượt mở một màn.
 */
@Component
@RequiredArgsConstructor
public class OpenPageTool implements AssistantTool {

    public static final String NAME = "open_page";

    /** Cùng bộ dựng liên kết với {@code suggest_link}: một quy tắc về mã chuyến cho cả hai công cụ. */
    private final LinkTool links;

    @Override
    public Set<UserRole> roles() {
        return EnumSet.allOf(UserRole.class);
    }

    @Override
    public boolean guest() {
        return true;
    }

    @Override
    public boolean needsOpenPage() {
        return true;
    }

    @Tool(name = NAME, description = """
            Đưa người dùng tới một màn ngay khi câu trả lời hiện ra (kèm liên kết dưới câu trả lời). Chỉ gọi khi \
            người dùng bảo mở, đưa tới, chuyển tới hay đồng ý mở một màn, hoặc nhờ làm giúp một việc phải tự bấm \
            ở màn đó; người dùng chỉ hỏi màn đó để làm gì thì dùng suggest_link. Gọi trước khi viết câu trả lời. \
            Mỗi câu trả lời mở một màn, đúng màn người dùng đòi; không mở màn gần giống thay cho màn họ không có \
            quyền (phiếu lương không thay cho bảng lương). OPENING: màn sẽ mở, nói đang mở màn nào. ALREADY_OPEN: \
            họ đang ở đúng màn đó, nói vậy. NOT_AVAILABLE: không mở được màn đó (thiếu mã chuyến, hoặc không có \
            chuyến mang mã đó), đừng nói đã mở và đừng đoán lý do. LIMIT_REACHED: lượt này đã mở một màn khác.""")
    public LinkTool.Result openPage(
            @ToolParam(description = LinkTool.TARGET_PARAM) LinkTarget target,
            @ToolParam(required = false, description = LinkTool.TRIP_CODE_PARAM) String tripCode,
            ToolContext context) {
        AssistantTurn turn = AssistantTurn.of(context);
        Optional<AssistantLink> link = links.resolve(target, tripCode, turn);
        if (link.isEmpty()) {
            return new LinkTool.Result(NOT_AVAILABLE, null);
        }
        if (LinkTool.isOnScreen(target, link.get(), turn)) {
            return new LinkTool.Result(ALREADY_OPEN, link.get().label());
        }
        if (!turn.open(link.get())) {
            return new LinkTool.Result(LIMIT_REACHED, null);
        }
        // Liên kết dưới câu trả lời là phần phụ: hết chỗ liên kết thì màn vẫn mở
        turn.addLink(link.get());
        return new LinkTool.Result(OPENING, link.get().label());
    }
}
