package fu.se184491.loadmaster_be.service.assistant.memory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import fu.se184491.loadmaster_be.service.assistant.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Trí nhớ thẻ của hội thoại: lưu ở nơi lưu bền (Redis), dự phòng trong bộ nhớ khi nơi đó vắng hay lỗi, và không bao giờ
 * ném lỗi ra ngoài lượt hỏi.
 */
class ConversationMemoryTest {

    private static final Instant T0 = Instant.parse("2026-11-30T03:00:00Z");
    private static final long CONVERSATION = 42L;

    private final MutableClock clock = new MutableClock(T0);
    private final FakeStore store = new FakeStore();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(ConversationMemory.class);

    /** Nơi lưu giả: giữ chuỗi JSON như Redis, ghi nhớ TTL, có thể giả lỗi. */
    static final class FakeStore implements ConversationMemoryStore {
        final Map<Long, String> data = new HashMap<>();
        final Map<Long, Duration> ttls = new HashMap<>();
        boolean down;
        int gets;
        int puts;

        @Override
        public Optional<String> get(long conversationId) {
            gets++;
            if (down) {
                throw new IllegalStateException("redis down");
            }
            return Optional.ofNullable(data.get(conversationId));
        }

        @Override
        public void put(long conversationId, String json, Duration ttl) {
            puts++;
            if (down) {
                throw new IllegalStateException("redis down");
            }
            data.put(conversationId, json);
            ttls.put(conversationId, ttl);
        }
    }

    /** Bắt dòng WARN để đếm, không cho nó chảy ra console của lần chạy test. */
    @BeforeEach
    void captureLogs() {
        logs.start();
        logger.addAppender(logs);
        logger.setAdditive(false);
    }

    @AfterEach
    void releaseLogs() {
        logger.setAdditive(true);
        logger.detachAppender(logs);
        logs.stop();
    }

    private ConversationMemory memory() {
        return new ConversationMemory(store, clock);
    }

    private static CardState.CardItem item(String ref, long requirementId, String customer) {
        return new CardState.CardItem(ref, requirementId, customer, "Kho " + customer);
    }

    private CardState card(String cardId) {
        return new CardState(cardId, "ASSIGN_REQUIREMENTS", "TRIP-1A2B3C", List.of(item("R1", 90417L, "Siêu thị A"),
                item("R2", 90418L, "Kho B")), CardState.OPEN, null, List.of(), clock.instant(), null);
    }

    private long warnings() {
        return logs.list.stream().filter(event -> event.getLevel() == Level.WARN).count();
    }

    @Test
    void aRememberedCardReadsBackFromTheStoreWithAnHoursTtl() {
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");

        memory.remember(CONVERSATION, card);

        assertThat(memory.lastCard(CONVERSATION)).contains(card);
        assertThat(store.data).containsOnlyKeys(CONVERSATION);
        assertThat(store.ttls.get(CONVERSATION)).isEqualTo(Duration.ofHours(24));
        // Đã vào nơi lưu bền thì không còn bản dự phòng nào trong bộ nhớ
        assertThat(new ConversationMemory(store, clock).lastCard(CONVERSATION)).contains(card);
    }

    @Test
    void aNewCardReplacesTheOldOneAndConversationsDoNotMix() {
        ConversationMemory memory = memory();

        memory.remember(CONVERSATION, card("k_AAAAAAAAAAAAAAAAAAAAAA"));
        memory.remember(CONVERSATION + 1, card("k_CCCCCCCCCCCCCCCCCCCCCC"));
        memory.remember(CONVERSATION, card("k_BBBBBBBBBBBBBBBBBBBBBB"));

        assertThat(memory.lastCard(CONVERSATION)).get().extracting(CardState::cardId)
                .isEqualTo("k_BBBBBBBBBBBBBBBBBBBBBB");
        assertThat(memory.lastCard(CONVERSATION + 1)).get().extracting(CardState::cardId)
                .isEqualTo("k_CCCCCCCCCCCCCCCCCCCCCC");
        assertThat(memory.lastCard(999L)).isEmpty();
        assertThat(memory.lastCard(null)).isEmpty();
    }

    @Test
    void withoutAStoreTheCardLivesInTheProcessAndExpiresAfterADay() {
        ConversationMemory memory = new ConversationMemory(null, clock);
        memory.remember(CONVERSATION, card("k_AAAAAAAAAAAAAAAAAAAAAA"));

        clock.set(T0.plus(Duration.ofHours(23)));
        assertThat(memory.lastCard(CONVERSATION)).isPresent();

        clock.set(T0.plus(Duration.ofHours(24)));
        assertThat(memory.lastCard(CONVERSATION)).isEmpty();
        assertThat(warnings()).isZero();
    }

    @Test
    void aStoreThatThrowsFallsBackToTheProcessAndNothingEscapes() {
        store.down = true;
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");

        memory.remember(CONVERSATION, card);

        assertThat(memory.lastCard(CONVERSATION)).contains(card);
        assertThat(memory.decide(CONVERSATION, card.cardId(), CardState.DONE, 2, List.of())).isTrue();
        assertThat(memory.lastCard(CONVERSATION)).get().extracting(CardState::status).isEqualTo(CardState.DONE);
    }

    @Test
    void aCardWrittenWhileTheStoreWasDownIsStillFoundAfterItRecoversUntilANewerCardReplacesIt() {
        store.down = true;
        ConversationMemory memory = memory();
        memory.remember(CONVERSATION, card("k_AAAAAAAAAAAAAAAAAAAAAA"));
        store.down = false;
        clock.set(T0.plus(Duration.ofMinutes(5)));

        assertThat(memory.lastCard(CONVERSATION)).get().extracting(CardState::cardId)
                .isEqualTo("k_AAAAAAAAAAAAAAAAAAAAAA");

        memory.remember(CONVERSATION, card("k_BBBBBBBBBBBBBBBBBBBBBB"));

        assertThat(store.data).containsOnlyKeys(CONVERSATION);
        // Bản dự phòng cũ đã bị bỏ: đọc lại ra thẻ mới ở nơi lưu bền, không phải thẻ cũ trong bộ nhớ
        assertThat(memory.lastCard(CONVERSATION)).get().extracting(CardState::cardId)
                .isEqualTo("k_BBBBBBBBBBBBBBBBBBBBBB");
    }

    @Test
    void theProcessKeepsAtMost500ConversationsAndDropsTheOldestFirst() {
        ConversationMemory memory = new ConversationMemory(null, clock);

        for (long id = 1; id <= 501; id++) {
            memory.remember(id, card("k_AAAAAAAAAAAAAAAAAAAAAA"));
        }

        assertThat(memory.lastCard(1L)).isEmpty();
        assertThat(memory.lastCard(2L)).isPresent();
        assertThat(memory.lastCard(501L)).isPresent();
    }

    @Test
    void aFailingStoreIsSkippedForThirtySecondsSoTheTurnIsNotSlowedEveryTime() {
        store.down = true;
        ConversationMemory memory = memory();

        memory.lastCard(CONVERSATION);
        int afterFirstFailure = store.gets;
        memory.lastCard(CONVERSATION);
        memory.remember(CONVERSATION, card("k_AAAAAAAAAAAAAAAAAAAAAA"));
        assertThat(store.gets).as("không hỏi lại nơi lưu trong lúc nghỉ").isEqualTo(afterFirstFailure);
        assertThat(store.puts).isZero();

        store.down = false;
        clock.set(T0.plusSeconds(31));
        memory.lastCard(999L);

        assertThat(store.gets).as("hết nghỉ thì thử lại").isGreaterThan(afterFirstFailure);
    }

    @Test
    void failuresWarnOnlyOncePerTenMinutes() {
        store.down = true;
        ConversationMemory memory = memory();

        for (int i = 0; i < 4; i++) {
            memory.lastCard(CONVERSATION);
            clock.set(clock.instant().plusSeconds(31));
        }
        assertThat(warnings()).isEqualTo(1);

        clock.set(T0.plus(Duration.ofMinutes(11)));
        memory.lastCard(CONVERSATION);

        assertThat(warnings()).isEqualTo(2);
    }

    @Test
    void decideRecordsTheOutcomeOnTheLastCardAndTheFirstOutcomeWins() {
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        memory.remember(CONVERSATION, card);
        clock.set(T0.plusSeconds(90));
        List<CardState.Failure> failures = List.of(new CardState.Failure("R2", "TRIP_NOT_EDITABLE"));

        boolean first = memory.decide(CONVERSATION, card.cardId(), CardState.PARTIAL, 1, failures);
        clock.set(T0.plusSeconds(200));
        boolean again = memory.decide(CONVERSATION, card.cardId(), CardState.FAILED, 0, List.of());

        assertThat(first).isTrue();
        assertThat(again).as("gọi lại vẫn thành công").isTrue();
        CardState decided = memory.lastCard(CONVERSATION).orElseThrow();
        assertThat(decided.status()).as("giữ kết cục đầu tiên").isEqualTo(CardState.PARTIAL);
        assertThat(decided.okCount()).isEqualTo(1);
        assertThat(decided.failures()).isEqualTo(failures);
        assertThat(decided.decidedAt()).isEqualTo(T0.plusSeconds(90));
        assertThat(decided.items()).isEqualTo(card.items());
        assertThat(decided.preparedAt()).isEqualTo(T0);
    }

    @Test
    void decideIsRefusedForAnotherCardAnUnknownConversationOrAStatusThatIsNotAnOutcome() {
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        memory.remember(CONVERSATION, card);

        assertThat(memory.decide(CONVERSATION, "k_BBBBBBBBBBBBBBBBBBBBBB", CardState.DONE, 2, List.of())).isFalse();
        assertThat(memory.decide(999L, card.cardId(), CardState.DONE, 2, List.of())).isFalse();
        assertThat(memory.decide(CONVERSATION, card.cardId(), CardState.OPEN, 0, List.of())).isFalse();
        assertThat(memory.decide(CONVERSATION, card.cardId(), "WHATEVER", 0, List.of())).isFalse();
        assertThat(memory.decide(null, card.cardId(), CardState.DONE, 2, List.of())).isFalse();
        assertThat(memory.decide(CONVERSATION, null, CardState.DONE, 2, List.of())).isFalse();
        assertThat(memory.lastCard(CONVERSATION)).get().extracting(CardState::status).isEqualTo(CardState.OPEN);
    }

    @Test
    void anOutcomeForACardThatWasReplacedMeanwhileIsRefused() {
        ConversationMemory memory = memory();
        memory.remember(CONVERSATION, card("k_AAAAAAAAAAAAAAAAAAAAAA"));
        memory.remember(CONVERSATION, card("k_BBBBBBBBBBBBBBBBBBBBBB"));

        assertThat(memory.decide(CONVERSATION, "k_AAAAAAAAAAAAAAAAAAAAAA", CardState.DONE, 2, List.of())).isFalse();
        assertThat(memory.lastCard(CONVERSATION)).get().extracting(CardState::status).isEqualTo(CardState.OPEN);
    }

    /** Mục cũ sau một lần triển khai: thiếu trường mới, hay thừa trường mà bản này chưa biết (B6 sẽ thêm loại thẻ). */
    @Test
    void anOlderOrNewerEntryWithMissingOrUnknownFieldsStillReads() {
        store.data.put(CONVERSATION, """
                {"cardId":"k_AAAAAAAAAAAAAAAAAAAAAA","nextSteps":["OPTIMIZE"],"futureField":{"a":1},
                 "items":[{"ref":"R1","requirementId":5,"customerName":"Siêu thị A","extra":true}]}""");

        CardState read = memory().lastCard(CONVERSATION).orElseThrow();

        assertThat(read.cardId()).isEqualTo("k_AAAAAAAAAAAAAAAAAAAAAA");
        assertThat(read.status()).as("thiếu status là chưa quyết").isEqualTo(CardState.OPEN);
        assertThat(read.type()).isNull();
        assertThat(read.failures()).isEmpty();
        assertThat(read.okCount()).isNull();
        assertThat(read.preparedAt()).isNull();
        assertThat(read.items()).containsExactly(new CardState.CardItem("R1", 5L, "Siêu thị A", null));
    }

    /** Mục hỏng là không có trí nhớ chứ không phải lỗi của lượt; một dòng WARN (chung bộ giới hạn 10 phút), nơi lưu vẫn dùng tiếp. */
    @Test
    void aGarbledEntryIsNoMemoryNotAnError() {
        ConversationMemory memory = memory();
        for (String garbage : List.of("not json", "[]", "{}", "{\"cardId\":")) {
            store.data.put(CONVERSATION, garbage);

            assertThat(memory.lastCard(CONVERSATION)).as(garbage).isEmpty();
        }

        assertThat(warnings()).isEqualTo(1);
        memory.remember(CONVERSATION, card("k_AAAAAAAAAAAAAAAAAAAAAA"));
        assertThat(memory.lastCard(CONVERSATION)).isPresent();
    }
}
