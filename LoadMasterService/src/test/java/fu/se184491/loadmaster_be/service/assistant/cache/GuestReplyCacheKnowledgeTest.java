package fu.se184491.loadmaster_be.service.assistant.cache;

import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.repository.billing.SubscriptionPlanRepository;
import fu.se184491.loadmaster_be.service.assistant.learning.ApprovedKnowledge;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantAskCommand;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Khoá đệm câu trả lời của khách đổi khi khối kiến thức CÔNG KHAI đổi (câu đã đệm không sống lâu hơn kiến thức đã gỡ). */
class GuestReplyCacheKnowledgeTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");

    private final KnowledgeStore store = mock(KnowledgeStore.class);
    private final MutableClock clock = new MutableClock(T0);
    private ApprovedKnowledge knowledge;
    private GuestReplyCache cache;

    @BeforeEach
    void setUp() {
        SubscriptionPlanRepository plans = mock(SubscriptionPlanRepository.class);
        when(plans.findByActiveTrue()).thenReturn(List.of());
        when(store.available()).thenReturn(true);
        when(store.approved()).thenReturn(List.of());
        knowledge = new ApprovedKnowledge(store, clock);
        cache = new GuestReplyCache(new AssistantProperties(), plans, new AssistantPromptBuilder(knowledge), clock);
    }

    private static Entry entry(long id, AssistantChannel audience, String body) {
        return new Entry(id, KnowledgeStatus.APPROVED, audience, "Mục " + id, body, null, null, 0, 7L, T0, 7L, T0, T0);
    }

    private String key() {
        String question = "Giờ làm việc của LoadMaster?";
        AssistantAskCommand command = new AssistantAskCommand(null, question, "vi", null, null, null, "guest-key-0123456789",
                "203.0.113.7", AssistantChannel.PUBLIC);
        return cache.keyFor(command, question, "vi").orElseThrow();
    }

    private void approve(Entry... entries) {
        when(store.approved()).thenReturn(List.of(entries));
        knowledge.invalidate();
    }

    @Test
    void theKeyChangesWhenAPublicEntryIsApprovedEditedOrRetired() {
        String empty = key();

        approve(entry(1, AssistantChannel.PUBLIC, "Tám giờ đến mười bảy giờ."));
        String approved = key();
        assertThat(approved).isNotEqualTo(empty);

        approve(entry(1, AssistantChannel.PUBLIC, "Tám giờ đến mười sáu giờ."));
        String edited = key();
        assertThat(edited).isNotEqualTo(approved);

        approve();
        assertThat(key()).as("gỡ hết kiến thức thì về đúng khoá cũ").isEqualTo(empty);
    }

    @Test
    void theKeyIsStableWhileTheBlockIsUnchanged() {
        approve(entry(1, AssistantChannel.PUBLIC, "Tám giờ đến mười bảy giờ."));

        assertThat(key()).isEqualTo(key());
    }

    @Test
    void theKeyIsDerivedFromTheSystemTextTheCallerHoldsNotFromWhateverTheBlockIsNow() {
        String question = "Giờ làm việc của LoadMaster?";
        AssistantAskCommand command = new AssistantAskCommand(null, question, "vi", null, null, null, "guest-key-0123456789",
                "203.0.113.7", AssistantChannel.PUBLIC);

        String forV1 = cache.keyFor(command, question, "vi", () -> "prompt bản 1").orElseThrow();
        approve(entry(1, AssistantChannel.PUBLIC, "Bản kiến thức đổi sau đó."));

        assertThat(cache.keyFor(command, question, "vi", () -> "prompt bản 1").orElseThrow())
                .as("cùng chữ nơi gọi giữ thì cùng khoá, dù khối kiến thức của kho đã đổi").isEqualTo(forV1);
        assertThat(cache.keyFor(command, question, "vi", () -> "prompt bản 2").orElseThrow()).isNotEqualTo(forV1);
    }

    @Test
    void aTurnThatCannotUseTheCacheNeverAsksForTheSystemText() {
        String question = "Giờ làm việc của LoadMaster?";
        AssistantAskCommand withConversation = new AssistantAskCommand("c_abcdefgh12", question, "vi", null, null, null,
                "guest-key-0123456789", "203.0.113.7", AssistantChannel.PUBLIC);
        AssistantAskCommand appChannel = new AssistantAskCommand(null, question, "vi", null, null, null,
                "guest-key-0123456789", "203.0.113.7", AssistantChannel.APP);

        for (AssistantAskCommand command : List.of(withConversation, appChannel)) {
            assertThat(cache.keyFor(command, question, "vi", () -> {
                throw new AssertionError("lượt không dùng đệm không được đụng tới chữ system");
            })).isEmpty();
        }
        // Câu hỏi chỉ có dấu câu cũng không có khoá và không cần chữ system
        AssistantAskCommand punctuation = new AssistantAskCommand(null, "?!", "vi", null, null, null, "guest-key-0123456789",
                "203.0.113.7", AssistantChannel.PUBLIC);
        assertThat(cache.keyFor(punctuation, "?!", "vi", () -> {
            throw new AssertionError("không có khoá thì không cần chữ system");
        })).isEmpty();
    }

    @Test
    void anEntryOnlyForTheAppDoesNotChangeTheGuestKey() {
        String before = key();

        approve(entry(1, AssistantChannel.APP, "Chỉ người đăng nhập thấy."));

        assertThat(key()).isEqualTo(before);
    }
}
