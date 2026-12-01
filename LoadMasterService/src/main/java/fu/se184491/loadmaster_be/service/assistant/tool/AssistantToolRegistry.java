package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.entity.assistant.AssistantToolCall;
import fu.se184491.loadmaster_be.repository.assistant.AssistantToolCallRepository;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.ai.tool.method.MethodToolCallback;
import org.springframework.ai.tool.support.ToolDefinitions;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.ReflectionUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Sổ công cụ của trợ lý. Lúc khởi động đọc mọi {@code @Tool} của các bean {@link AssistantTool} (tên trùng, tên sai
 * dạng, phương thức không public, bean không ai dùng được là lỗi khởi động). Mỗi lượt, {@link #toolsFor} chỉ trả công cụ
 * trong phạm vi người hỏi, bọc lớp ghi lại từng lần gọi vào {@link ToolCallLog}; {@link #save} lưu nhật ký đó cùng tin
 * trợ lý. Không bao giờ lưu kết quả công cụ.
 *
 * <p>Tên công cụ là duy nhất, trừ một cặp có chủ ý: cùng tên giữa một bản {@code needsCards()} (cho ứng dụng khai
 * {@code proposal_v2}) và một bản không. Người hỏi dùng được cả hai thì chỉ thấy bản cần thẻ; không thì thấy bản dùng được.
 * Nhờ vậy một công cụ có thể thêm tham số cho ứng dụng mới mà ứng dụng cũ vẫn thấy đúng lược đồ cũ.
 */
@Component
public class AssistantToolRegistry {

    private static final Pattern TOOL_NAME = Pattern.compile("^[a-z][a-z0-9_]{0,59}$");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> ARGUMENTS = new TypeReference<>() {
    };

    private final List<Registered> tools;
    private final AssistantToolCallRepository calls;
    private final Clock clock;

    @Autowired
    public AssistantToolRegistry(ObjectProvider<AssistantTool> beans, AssistantToolCallRepository calls) {
        this(beans.orderedStream().toList(), calls, Clock.systemUTC());
    }

    public AssistantToolRegistry(List<AssistantTool> beans, AssistantToolCallRepository calls, Clock clock) {
        this.tools = register(beans);
        this.calls = calls;
        this.clock = clock;
    }

    /**
     * Công cụ người hỏi được dùng trong lượt này: khách chỉ có công cụ khai {@code guest()}; người đăng nhập có hợp các vai
     * trò. Công cụ khai {@code needsViewer()} chỉ có khi lượt hỏi từ khung 3D; công cụ khai {@code needsOpenPage()} chỉ có
     * khi ứng dụng khách khai mở được màn; công cụ khai {@code needsProposal()} chỉ có khi ứng dụng khách khai vẽ được thẻ
     * đề xuất; công cụ khai {@code needsCards()} chỉ có khi ứng dụng khách khai vẽ được thẻ điều phối.
     */
    public List<ToolCallback> toolsFor(ToolScope scope, ToolCallLog log) {
        return select(scope, log, null);
    }

    /** Như {@link #toolsFor(ToolScope, ToolCallLog)} với phạm vi của lượt; mỗi lần gọi mang lượt đó qua {@link ToolContext}. */
    public List<ToolCallback> toolsFor(AssistantTurn turn, ToolCallLog log) {
        return select(turn.scope(), log, new ToolContext(Map.of(AssistantTurn.CONTEXT_KEY, turn)));
    }

    private List<ToolCallback> select(ToolScope scope, ToolCallLog log, ToolContext context) {
        List<Registered> allowed = new ArrayList<>();
        for (Registered tool : tools) {
            boolean usable = (scope.guest() ? tool.guest() : !Collections.disjoint(tool.roles(), scope.roles()))
                    && (!tool.needsViewer() || scope.viewer())
                    && (!tool.needsOpenPage() || scope.opensPages())
                    && (!tool.needsProposal() || scope.showsProposals())
                    && (!tool.needsCards() || scope.showsCards());
            if (usable) {
                allowed.add(tool);
            }
        }
        // Hai bản cùng tên (bản cũ và bản cần thẻ điều phối): nơi dùng được cả hai thì chỉ bản cần thẻ, để một ứng dụng không
        // bao giờ thấy hai công cụ trùng tên; nơi chỉ dùng được bản cũ thì giữ bản cũ nguyên lược đồ.
        Set<String> withCards = new HashSet<>();
        for (Registered tool : allowed) {
            if (tool.needsCards()) {
                withCards.add(tool.name());
            }
        }
        List<ToolCallback> out = new ArrayList<>();
        for (Registered tool : allowed) {
            if (tool.needsCards() || !withCards.contains(tool.name())) {
                out.add(new Recording(tool.callback(), log, clock, context));
            }
        }
        return out;
    }

    /** Lưu các lần gọi của một lượt, gắn với tin trợ lý của lượt đó. Gọi trong giao dịch lưu tin. */
    public void save(ToolCallLog log, Long messageId) {
        if (log.entries().isEmpty()) {
            return;
        }
        calls.saveAll(log.entries().stream()
                .map(entry -> AssistantToolCall.builder()
                        .messageId(messageId).toolName(entry.toolName()).arguments(entry.arguments())
                        .ok(entry.ok()).durationMs(entry.durationMs()).createdAt(entry.at())
                        .build())
                .toList());
    }

    private static List<Registered> register(List<AssistantTool> beans) {
        List<Registered> out = new ArrayList<>();
        for (AssistantTool bean : beans) {
            Class<?> type = AopUtils.getTargetClass(bean);
            Set<UserRole> roles = bean.roles() == null ? Set.of() : Set.copyOf(bean.roles());
            if (roles.isEmpty() && !bean.guest()) {
                throw new IllegalStateException("Bean công cụ " + type.getSimpleName() + " không khai vai trò nào");
            }
            for (Method method : ReflectionUtils.getUniqueDeclaredMethods(type,
                    candidate -> candidate.isAnnotationPresent(Tool.class))) {
                if (!Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())) {
                    throw new IllegalStateException("Công cụ " + type.getSimpleName() + "." + method.getName()
                            + " phải là phương thức public, không static");
                }
                ToolDefinition definition = ToolDefinitions.from(method);
                String name = definition.name();
                if (!TOOL_NAME.matcher(name).matches()) {
                    throw new IllegalStateException("Tên công cụ phải là snake_case, tối đa 60 ký tự: " + name);
                }
                // Cùng tên chỉ được một lần, trừ một cặp: một bản cần thẻ điều phối và một bản không (bản cũ cho ứng dụng
                // chưa có thẻ đó); ba bản, hay hai bản cùng loại, vẫn là lỗi khởi động
                List<Registered> sameName = out.stream().filter(other -> other.name().equals(name)).toList();
                if (!sameName.isEmpty() && (sameName.size() > 1 || sameName.getFirst().needsCards() == bean.needsCards())) {
                    throw new IllegalStateException("Trùng tên công cụ: " + name);
                }
                ToolCallback callback = MethodToolCallback.builder()
                        .toolDefinition(definition)
                        .toolMethod(AopUtils.selectInvocableMethod(method, bean.getClass()))
                        .toolObject(bean)
                        .toolCallResultConverter(ToolResults.CONVERTER)
                        .build();
                out.add(new Registered(name, callback, roles, bean.guest(), bean.needsViewer(), bean.needsOpenPage(),
                        bean.needsProposal(), bean.needsCards()));
            }
        }
        return List.copyOf(out);
    }

    private record Registered(String name, ToolCallback callback, Set<UserRole> roles, boolean guest,
                              boolean needsViewer, boolean needsOpenPage, boolean needsProposal, boolean needsCards) {
    }

    /**
     * Ghi tên, tham số, đạt hay không, thời gian của mỗi lần gọi; ngoại lệ vẫn ném tiếp cho vòng gọi xử lý. Có lượt thì
     * mọi lần gọi mang nó qua {@code context} (công cụ không nhận {@link ToolContext} bỏ qua nó).
     */
    private record Recording(ToolCallback delegate, ToolCallLog log, Clock clock, ToolContext context)
            implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String input) {
            return context == null ? record(input, () -> delegate.call(input)) : call(input, context);
        }

        @Override
        public String call(String input, ToolContext given) {
            ToolContext used = context != null ? context : given;
            return record(input, () -> delegate.call(input, used));
        }

        private String record(String input, java.util.function.Supplier<String> run) {
            Instant at = clock.instant();
            long start = System.nanoTime();
            boolean ok = false;
            try {
                String out = run.get();
                ok = out == null || !out.startsWith("{\"error\":");
                return out;
            } finally {
                long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                log.add(new ToolCallLog.Entry(delegate.getToolDefinition().name(), arguments(input), ok,
                        (int) Math.min(Integer.MAX_VALUE, millis), at));
            }
        }

        private static Map<String, Object> arguments(String input) {
            if (input == null || input.isBlank()) {
                return Map.of();
            }
            try {
                return JSON.readValue(input, ARGUMENTS);
            } catch (JacksonException e) {
                return null;
            }
        }
    }
}
