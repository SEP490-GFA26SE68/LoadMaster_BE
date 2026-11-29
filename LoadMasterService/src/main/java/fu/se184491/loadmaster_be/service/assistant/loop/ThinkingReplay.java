package fu.se184491.loadmaster_be.service.assistant.loop;

import com.anthropic.errors.BadRequestException;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Gửi lại khối suy nghĩ của mô hình giữa các vòng gọi công cụ. Mỗi khối chỉ hợp lệ khi mọi thứ đứng trước nó còn
 * nguyên. Mô hình sinh suy nghĩ, chữ, rồi lời gọi công cụ; {@code AnthropicChatModel} (Spring AI 2.0.3) lại gửi về chữ,
 * suy nghĩ, lời gọi công cụ, nên API trả 400 khi một tin có cả suy nghĩ lẫn chữ. Tách tin đó thành hai tin liền nhau
 * của trợ lý (API coi là một lượt) thì suy nghĩ lại đứng đầu.
 */
final class ThinkingReplay {

    /** Khoá metadata mà {@code AnthropicChatModel} để các khối suy nghĩ của một tin (hằng của nó không công khai). */
    static final String THINKING = "anthropicThinkingContents";

    private static final int MAX_CAUSE_DEPTH = 8;

    private ThinkingReplay() {
    }

    /** Tin của mô hình theo đúng thứ tự đã sinh, để thêm vào lịch sử. */
    static List<Message> messages(AssistantMessage output) {
        if (!hasThinking(output) || !StringUtils.hasText(output.getText())) {
            return List.of(output);
        }
        AssistantMessage thinking = AssistantMessage.builder().content("")
                .properties(Map.of(THINKING, output.getMetadata().get(THINKING)))
                .build();
        return List.of(thinking, plain(output));
    }

    /** Tin chỉ có suy nghĩ: không chữ, không lời gọi công cụ. */
    static boolean only(AssistantMessage output) {
        return hasThinking(output) && !StringUtils.hasText(output.getText()) && !output.hasToolCalls();
    }

    /**
     * API từ chối yêu cầu (400) và trong lịch sử có khối suy nghĩ. Còn một trường hợp {@link #messages} không dựng lại
     * được: mô hình viết chữ xen giữa hai khối suy nghĩ, vì Spring AI không giữ thứ tự đó.
     */
    static boolean maybeRejected(RuntimeException error, List<Message> history) {
        if (history.stream().noneMatch(ThinkingReplay::hasThinking)) {
            return false;
        }
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof BadRequestException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /** Lịch sử không còn khối suy nghĩ nào; chữ và lời gọi công cụ giữ nguyên. */
    static List<Message> without(List<Message> history) {
        List<Message> kept = new ArrayList<>();
        for (Message message : history) {
            if (!hasThinking(message)) {
                kept.add(message);
            } else if (message instanceof AssistantMessage output && !only(output)) {
                kept.add(plain(output));
            }
        }
        return kept;
    }

    private static AssistantMessage plain(AssistantMessage output) {
        return AssistantMessage.builder().content(output.getText()).toolCalls(output.getToolCalls()).build();
    }

    private static boolean hasThinking(Message message) {
        return message instanceof AssistantMessage && message.getMetadata().get(THINKING) instanceof List<?> blocks
                && !blocks.isEmpty();
    }
}
