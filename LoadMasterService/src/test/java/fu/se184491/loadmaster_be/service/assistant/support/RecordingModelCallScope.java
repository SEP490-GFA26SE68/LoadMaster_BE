package fu.se184491.loadmaster_be.service.assistant.support;

import fu.se184491.loadmaster_be.service.assistant.loop.ModelCallScope;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.function.Supplier;

/**
 * Khung gọi mô hình giả cho test dựng tay: không đụng EntityManager nào, chỉ ghi lại số lần vào và cho biết một lần gọi
 * mô hình (của {@link #guard}) có xảy ra bên trong khung hay không.
 */
public final class RecordingModelCallScope extends ModelCallScope {

    private int entered;
    private int callsOutside;
    private boolean inside;

    public RecordingModelCallScope() {
        super(null);
    }

    @Override
    public <T> T call(Supplier<T> modelCall) {
        entered++;
        inside = true;
        try {
            return modelCall.get();
        } finally {
            inside = false;
        }
    }

    /** Số lần khung được vào. */
    public int entered() {
        return entered;
    }

    /** Số lần mô hình bọc bởi {@link #guard} bị gọi khi khung không mở. */
    public int callsOutside() {
        return callsOutside;
    }

    /** Bọc {@code delegate}: mỗi lần được gọi mà khung chưa mở thì đếm vào {@link #callsOutside()}. */
    public ChatModel guard(ChatModel delegate) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                if (!inside) {
                    callsOutside++;
                }
                return delegate.call(prompt);
            }

            @Override
            public ChatOptions getOptions() {
                return delegate.getOptions();
            }
        };
    }
}
