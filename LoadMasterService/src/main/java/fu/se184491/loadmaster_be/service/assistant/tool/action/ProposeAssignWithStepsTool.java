package fu.se184491.loadmaster_be.service.assistant.tool.action;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Bản của {@code propose_assign_requirements} cho ứng dụng khai {@code proposal_v2} ({@link #needsCards()}): cùng tên, cùng mô
 * tả, cùng việc, thêm tham số tuỳ chọn {@code nextSteps} (các bước còn lại của kế hoạch nhiều bước). Ứng dụng chỉ khai
 * {@code proposal} không thấy bản này mà thấy bản của {@link ProposeAssignTool} với đúng lược đồ và mô tả như trước khi có thẻ
 * điều phối: {@code AssistantToolRegistry} cho hai bean cùng tên khi đúng một bên cần thẻ điều phối, và chọn bản cần thẻ khi cả
 * hai đều dùng được. Mọi việc nằm ở {@link ProposeAssignTool}; lớp này chỉ đổi lược đồ.
 */
@Component
@RequiredArgsConstructor
public class ProposeAssignWithStepsTool implements AssistantTool {

    private final ProposeAssignTool delegate;

    @Override
    public Set<UserRole> roles() {
        return EnumSet.of(UserRole.DISPATCHER);
    }

    @Override
    public boolean needsCards() {
        return true;
    }

    @Tool(name = ProposeAssignTool.NAME, description = ProposeAssignTool.DESCRIPTION)
    public ProposeAssignTool.Result propose(
            @ToolParam(description = ProposeAssignTool.REFS_DESCRIPTION) List<String> refs,
            @ToolParam(required = false, description = ProposeAssignTool.TRIP_CODE_DESCRIPTION) String tripCode,
            @ToolParam(required = false, description = """
                    Các việc còn lại của kế hoạch nhiều bước sau thẻ này, theo thứ tự, chỉ tên loại thẻ (OPTIMIZE_ROUTE, \
                    APPROVE_ROUTE, RUN_OPTIMIZATION, APPROVE_PLAN, APPROVE_CLAIM); tối đa 4; ứng dụng hiện chúng dưới thẻ""")
            List<String> nextSteps,
            ToolContext context) {
        return delegate.propose(refs, tripCode, nextSteps, context);
    }
}
