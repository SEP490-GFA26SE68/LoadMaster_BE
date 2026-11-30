package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;

import java.util.Set;

/**
 * Một loại thẻ điều phối: mỗi loại là một bean, {@link ActionCards} gom chúng theo {@link #type()}. Thẻ chỉ đọc: kiểm đúng
 * các điều kiện mà API thật sẽ kiểm (để thẻ không mời người dùng bấm một việc chắc chắn bị từ chối) và dựng
 * {@link fu.se184491.loadmaster_be.service.assistant.model.ActionProposal}; việc thật do ứng dụng gọi API bằng token của
 * người dùng sau khi họ bấm Xác nhận. Chuyến và mọi bản ghi được tra theo công ty của người hỏi.
 */
public interface ActionCard {

    /** Tên loại thẻ, một trong {@code ActionProposal.TYPES}. */
    String type();

    /** Vai trò được soạn thẻ này. */
    Set<UserRole> roles();

    /** Soạn thẻ cho yêu cầu của mô hình, hoặc nói vì sao không soạn được. Không ghi gì. */
    CardDraft draft(CardRequest request, AssistantTurn turn);
}
