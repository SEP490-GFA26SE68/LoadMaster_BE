package fu.se184491.loadmaster_be.service.assistant.model;

import java.util.List;

/**
 * Câu trả lời của một lượt. {@code navigate}: màn mà web mở ngay khi câu trả lời hiện ra ({@code open_page}); liên kết
 * của nó cũng nằm trong {@code links} nếu còn chỗ. {@code null} khi lượt không mở màn nào. {@code proposal}: thẻ đề xuất
 * thao tác mà ứng dụng vẽ cho người dùng kiểm và bấm Xác nhận; {@code null} khi lượt không soạn thẻ, và luôn {@code null}
 * với câu trả lời phát lại từ đệm hay câu từ chối.
 */
public record AssistantReply(
        String conversationId,
        String reply,
        List<UiAction> uiActions,
        List<AssistantLink> links,
        AssistantLink navigate,
        ActionProposal proposal,
        Handoff handoff,
        TokenUsage usage) {
}
