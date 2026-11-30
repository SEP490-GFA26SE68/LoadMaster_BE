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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

    /** Nơi lưu giả: giữ chuỗi JSON như Redis, ghi nhớ TTL, có thể giả lỗi hay giả chậm (dời đồng hồ trong lúc được gọi). */
    static final class FakeStore implements ConversationMemoryStore {
        final Map<Long, String> data = new HashMap<>();
        final Map<Long, Duration> ttls = new HashMap<>();
        boolean down;
        boolean closed;
        int gets;
        int puts;
        /** Chạy ngay khi một lệnh bắt đầu: test dùng nó để dời đồng hồ, tức giả lệnh chạy chậm. */
        Runnable whileCalling = () -> { };

        @Override
        public Optional<String> get(long conversationId) {
            gets++;
            whileCalling.run();
            if (down) {
                throw new IllegalStateException("redis down");
            }
            return Optional.ofNullable(data.get(conversationId));
        }

        @Override
        public void put(long conversationId, String json, Duration ttl) {
            puts++;
            whileCalling.run();
            if (down) {
                throw new IllegalStateException("redis down");
            }
            data.put(conversationId, json);
            ttls.put(conversationId, ttl);
        }

        @Override
        public void close() {
            closed = true;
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

    // ---- Redis chậm (trả lời được nhưng chậm) ----

    /** Mỗi lệnh của nơi lưu giả "chạy" {@code millis} ms: đồng hồ test dời đúng chừng đó trong lúc lệnh chạy. */
    private void storeTakes(long millis) {
        store.whileCalling = () -> clock.set(clock.instant().plusMillis(millis));
    }

    @Test
    void aSlowReadStillAnswersButPausesTheStoreSoTheWriteOfTheSameTurnIsNotSlowedToo() {
        ConversationMemory memory = memory();
        CardState old = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        memory.remember(CONVERSATION, old);
        storeTakes(400);

        assertThat(memory.lastCard(CONVERSATION)).as("lệnh chậm vẫn trả lời đúng").contains(old);
        CardState next = card("k_BBBBBBBBBBBBBBBBBBBBBB");
        memory.remember(CONVERSATION, next);

        assertThat(store.gets).isEqualTo(1);
        assertThat(store.puts).as("lượt chỉ chịu chậm một lần: lần ghi sau đó không hỏi Redis").isEqualTo(1);
        assertThat(memory.lastCard(CONVERSATION)).as("bản mới nằm trong tiến trình").contains(next);
        assertThat(warnings()).isEqualTo(1);
    }

    @Test
    void aCallSlowerThanThreeHundredMillisecondsPausesTheStoreButExactlyThreeHundredDoesNot() {
        ConversationMemory memory = memory();
        storeTakes(300);
        memory.remember(CONVERSATION, card("k_AAAAAAAAAAAAAAAAAAAAAA"));
        memory.remember(CONVERSATION, card("k_BBBBBBBBBBBBBBBBBBBBBB"));
        assertThat(store.puts).as("300 ms chưa phải chậm").isEqualTo(2);
        assertThat(warnings()).isZero();

        storeTakes(301);
        memory.remember(CONVERSATION, card("k_CCCCCCCCCCCCCCCCCCCCCC"));
        memory.remember(CONVERSATION, card("k_DDDDDDDDDDDDDDDDDDDDDD"));

        assertThat(store.puts).as("301 ms thì nghỉ ngay sau lệnh đó").isEqualTo(3);
        assertThat(warnings()).isEqualTo(1);
    }

    @Test
    void aSlowWriteIsStoredButTheCardAlsoStaysInTheProcessSoTheNextTurnFindsItWhileTheStoreRests() {
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        storeTakes(400);

        memory.remember(CONVERSATION, card);
        store.whileCalling = () -> { };

        assertThat(store.data).as("lần ghi chậm vẫn vào Redis").containsKey(CONVERSATION);
        assertThat(memory.lastCard(CONVERSATION)).contains(card);
        assertThat(store.gets).as("đang nghỉ, không hỏi Redis").isZero();

        // Hết nghỉ, một lần ghi nhanh thành công thì bản trong tiến trình lại bỏ đi: chỉ còn Redis
        clock.set(clock.instant().plusSeconds(31));
        CardState newer = card("k_BBBBBBBBBBBBBBBBBBBBBB");
        memory.remember(CONVERSATION, newer);
        assertThat(new ConversationMemory(store, clock).lastCard(CONVERSATION)).contains(newer);
        assertThat(memory.lastCard(CONVERSATION)).contains(newer);
    }

    /**
     * Bản trong tiến trình sau lần ghi chậm CHỈ che Redis trong lúc nghỉ: hết nghỉ là hết hạn. Nếu nó sống 24 giờ, thẻ cũ
     * sẽ che thẻ mới do một máy chủ khác ghi vào Redis, và một kết cục báo cho thẻ cũ sẽ ghi đè thẻ mới.
     */
    @Test
    void theProcessCopyAfterASlowWriteEndsWithThePauseSoANewerCardFromAnotherServerWinsAndAStaleOutcomeIsRefused() {
        ConversationMemory serverA = memory();
        ConversationMemory serverB = new ConversationMemory(store, clock);
        CardState staleCard = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        CardState newerCard = card("k_BBBBBBBBBBBBBBBBBBBBBB");
        storeTakes(400);
        serverA.remember(CONVERSATION, staleCard);
        store.whileCalling = () -> { };
        serverB.remember(CONVERSATION, newerCard);

        // Trong lúc nghỉ, A không hỏi Redis nên vẫn thấy bản của mình
        assertThat(serverA.lastCard(CONVERSATION)).contains(staleCard);

        clock.set(clock.instant().plus(ConversationMemory.PAUSE));
        assertThat(serverA.lastCard(CONVERSATION)).as("hết nghỉ thì thấy thẻ mới trong Redis").contains(newerCard);
        int writes = store.puts;
        assertThat(serverA.decide(CONVERSATION, staleCard.cardId(), CardState.DONE, 2, List.of())).isFalse();
        assertThat(serverA.decide(CONVERSATION, staleCard.cardId(), CardState.DONE, 2, latest -> List.of())).isEmpty();
        assertThat(store.puts).as("kết cục của thẻ cũ không ghi gì").isEqualTo(writes);
        assertThat(serverB.lastCard(CONVERSATION)).contains(newerCard);
    }

    @Test
    void theProcessCopyAfterAFailedWriteKeepsItsFullDayAsBefore() {
        store.down = true;
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        memory.remember(CONVERSATION, card);
        store.down = false;

        clock.set(T0.plus(Duration.ofHours(23)));
        assertThat(memory.lastCard(CONVERSATION)).as("ghi hỏng thì bản trong tiến trình vẫn sống tới 24 giờ").contains(card);

        clock.set(T0.plus(Duration.ofHours(24)));
        assertThat(memory.lastCard(CONVERSATION)).isEmpty();
    }

    @Test
    void whenEveryRedisWorkerIsStuckTheTurnFallsBackToTheProcessAtOnceInsteadOfWaitingForTheTimeout() throws Exception {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(values);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch stuck = new CountDownLatch(4);
        when(values.get(anyString())).thenAnswer(call -> {
            stuck.countDown();
            release.await();
            return null;
        });
        RedisConversationMemoryStore redisStore = new RedisConversationMemoryStore(redis, Duration.ofSeconds(30));
        ConversationMemory memory = new ConversationMemory(redisStore, clock);
        ExecutorService callers = Executors.newFixedThreadPool(4);
        try {
            // Bốn lệnh đọc treo giữ hết bốn luồng của lớp Redis
            for (int i = 0; i < 4; i++) {
                long conversation = i;
                callers.submit(() -> redisStore.get(conversation));
            }
            assertThat(stuck.await(5, TimeUnit.SECONDS)).as("cả bốn lệnh đã vào Redis").isTrue();
            CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");
            long started = System.nanoTime();

            // Lệnh thứ năm bị từ chối ngay (không chờ hết 30 giây), thẻ rơi về bộ nhớ trong tiến trình
            memory.remember(CONVERSATION, card);

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            verify(values, never()).set(anyString(), anyString(), any(Duration.class));
            assertThat(memory.lastCard(CONVERSATION)).contains(card);
            assertThat(warnings()).isEqualTo(1);
        } finally {
            release.countDown();
            callers.shutdownNow();
            memory.shutdown();
        }
    }

    @Test
    void shuttingDownClosesTheStoreAndIsHarmlessWithoutOne() {
        memory().shutdown();

        assertThat(store.closed).isTrue();
        new ConversationMemory(null, clock).shutdown();
    }

    // ---- Ghi kết cục ----

    @Test
    void decideWithAFunctionReadsTheStoreOnceAndHandsTheLatestCardToIt() {
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        memory.remember(CONVERSATION, card);
        store.gets = 0;
        List<CardState.Failure> failures = List.of(new CardState.Failure("R2", "TRIP_NOT_EDITABLE"));
        List<CardState> seen = new ArrayList<>();

        Optional<CardState> before = memory.decide(CONVERSATION, card.cardId(), CardState.PARTIAL, 1, latest -> {
            seen.add(latest);
            return failures;
        });

        assertThat(before).as("thẻ như nó là trước khi ghi kết cục").contains(card);
        assertThat(seen).containsExactly(card);
        assertThat(store.gets).as("một lần đọc, không phải hai").isEqualTo(1);
        CardState decided = memory.lastCard(CONVERSATION).orElseThrow();
        assertThat(decided.status()).isEqualTo(CardState.PARTIAL);
        assertThat(decided.failures()).isEqualTo(failures);
        // Báo lại: thẻ đã có kết cục thì trả về đúng thẻ đó và không ghi thêm
        int writes = store.puts;
        assertThat(memory.decide(CONVERSATION, card.cardId(), CardState.DONE, 2, latest -> List.of()))
                .get().extracting(CardState::status).isEqualTo(CardState.PARTIAL);
        assertThat(store.puts).isEqualTo(writes);
    }

    @Test
    void decideWithAFunctionIsRefusedWithoutCallingItForAnotherCardAndWritesNothingWhenItThrows() {
        ConversationMemory memory = memory();
        CardState card = card("k_AAAAAAAAAAAAAAAAAAAAAA");
        memory.remember(CONVERSATION, card);
        int writes = store.puts;
        List<CardState> seen = new ArrayList<>();

        assertThat(memory.decide(CONVERSATION, "k_BBBBBBBBBBBBBBBBBBBBBB", CardState.DONE, 2, latest -> {
            seen.add(latest);
            return List.of();
        })).isEmpty();
        assertThat(memory.decide(CONVERSATION, card.cardId(), "WHATEVER", 0, latest -> {
            seen.add(latest);
            return List.of();
        })).isEmpty();
        assertThat(seen).isEmpty();

        IllegalArgumentException rejected = new IllegalArgumentException("okCount quá lớn");
        assertThatThrownBy(() -> memory.decide(CONVERSATION, card.cardId(), CardState.DONE, 9, latest -> {
            throw rejected;
        })).isSameAs(rejected);
        assertThat(store.puts).isEqualTo(writes);
        assertThat(memory.lastCard(CONVERSATION)).get().extracting(CardState::status).isEqualTo(CardState.OPEN);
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
