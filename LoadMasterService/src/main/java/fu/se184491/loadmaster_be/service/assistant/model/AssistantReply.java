package fu.se184491.loadmaster_be.service.assistant.model;

import java.util.List;

/**
 * Câu trả lời của một lượt. {@code navigate}: màn mà web mở ngay khi câu trả lời hiện ra ({@code open_page}); liên kết
 * của nó cũng nằm trong {@code links} nếu còn chỗ. {@code null} khi lượt không mở màn nào.
 */
public record AssistantReply(
        String conversationId,
        String reply,
        List<UiAction> uiActions,
        List<AssistantLink> links,
        AssistantLink navigate,
        Handoff handoff,
        TokenUsage usage) {
}
