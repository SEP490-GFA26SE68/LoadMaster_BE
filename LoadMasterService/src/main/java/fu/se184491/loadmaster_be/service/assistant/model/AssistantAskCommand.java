package fu.se184491.loadmaster_be.service.assistant.model;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Một lượt hỏi. {@code caller} là {@code null} với khách; khi đó {@code guestKey} nhận diện hội thoại và
 * {@code clientIp} dùng để đếm lượt. {@code supports}: việc ứng dụng khách nói là làm được ({@code supports} trong yêu
 * cầu); giá trị lạ hay {@code null} bị bỏ, nên vắng nghĩa là không làm được gì thêm.
 */
public record AssistantAskCommand(
        String conversationId,
        String message,
        String locale,
        PageContext page,
        ViewerContext viewer,
        AssistantCaller caller,
        String guestKey,
        String clientIp,
        AssistantChannel channel,
        Set<String> supports) {

    /** Ứng dụng khách mở được màn khi nhận {@code navigate}. */
    public static final String OPEN_PAGE = "open_page";
    /** Ứng dụng vẽ được thẻ đề xuất thao tác (đưa yêu cầu giao vào chuyến) và để người dùng bấm xác nhận. */
    public static final String PROPOSAL = "proposal";

    private static final Set<String> KNOWN = Set.of(OPEN_PAGE, PROPOSAL);

    public AssistantAskCommand {
        supports = supports == null ? Set.of()
                : supports.stream().filter(Objects::nonNull).filter(KNOWN::contains)
                        .collect(Collectors.toUnmodifiableSet());
    }

    /** Lượt không khai {@code supports}. */
    public AssistantAskCommand(String conversationId, String message, String locale, PageContext page,
                               ViewerContext viewer, AssistantCaller caller, String guestKey, String clientIp,
                               AssistantChannel channel) {
        this(conversationId, message, locale, page, viewer, caller, guestKey, clientIp, channel, Set.of());
    }

    /** Cùng lượt với {@code supports} khác ({@code null}: không khai). */
    public AssistantAskCommand withSupports(String... values) {
        return new AssistantAskCommand(conversationId, message, locale, page, viewer, caller, guestKey, clientIp,
                channel, values == null ? null : new HashSet<>(Arrays.asList(values)));
    }

    public boolean supportsOpenPage() {
        return supports.contains(OPEN_PAGE);
    }

    public boolean supportsProposal() {
        return supports.contains(PROPOSAL);
    }
}
