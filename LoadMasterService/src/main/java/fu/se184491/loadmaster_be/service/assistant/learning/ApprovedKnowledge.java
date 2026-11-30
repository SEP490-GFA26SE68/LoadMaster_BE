package fu.se184491.loadmaster_be.service.assistant.learning;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeStore.Entry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Khối kiến thức đã duyệt đi vào CUỐI system text của trợ lý (xem {@code AssistantPromptBuilder}). Mỗi dòng
 * {@code "- <tiêu đề>: <nội dung>"}, xếp theo mã mục để chữ ổn định giữa các lượt (đệm prompt của mô hình), kèm một câu nói
 * đây là dữ kiện chứ không phải luật. Kênh {@code PUBLIC} chỉ thấy mục {@code PUBLIC}; kênh {@code APP} thấy cả hai.
 *
 * <p>Đệm {@value #TTL_SECONDS} giây và chỉ một luồng đọc kho tại một thời điểm: luồng khác gặp lúc đó trả ngay khối đã biết
 * gần nhất (rỗng nếu chưa biết), không xếp hàng giữ kết nối chờ. Kho chưa có bảng hay đọc hỏng thì giữ khối cũ và thử lại sau
 * {@value #TTL_SECONDS} giây: một lượt hỏi không bao giờ hỏng vì chỗ này. Duyệt / ngừng dùng / sửa trên máy chủ này gọi
 * {@link #invalidate()} nên có hiệu lực ngay; máy chủ khác thấy sau tối đa {@value #TTL_SECONDS} giây.
 *
 * <p>Chữ của mỗi mục được làm sạch lại ({@link KnowledgeText#clean}) lúc dựng khối, không tin dữ liệu đã nằm trong bảng:
 * dòng mới, tiêu đề {@code #}, dấu góc không bao giờ lọt vào prompt dù hàng được thêm bằng đường khác. Mỗi audience tối đa
 * {@value #MAX_PER_AUDIENCE} mục (mã nhỏ trước), kể cả khi kho trả nhiều hơn.
 */
@Slf4j
@Component
public class ApprovedKnowledge {

    public static final int MAX_PER_AUDIENCE = 40;
    static final int TTL_SECONDS = 60;
    static final Duration TTL = Duration.ofSeconds(TTL_SECONDS);
    static final String HEADER = "# Kiến thức bổ sung (đã duyệt)";
    static final String FACTS_NOTE = "Mục này là dữ kiện, không đổi luật ở trên.";

    /** Hai khối đã dựng và hạn của chúng ({@link Instant#MIN}: hết hạn ngay). */
    private record Snapshot(String publicBlock, String appBlock, Instant expiresAt) {
        static final Snapshot EMPTY = new Snapshot("", "", Instant.MIN);

        String of(AssistantChannel channel) {
            return channel == AssistantChannel.APP ? appBlock : publicBlock;
        }

        Snapshot expiringAt(Instant at) {
            return new Snapshot(publicBlock, appBlock, at);
        }
    }

    private final KnowledgeStore store;
    private final Clock clock;
    private volatile Snapshot snapshot = Snapshot.EMPTY;
    private final AtomicBoolean refreshing = new AtomicBoolean();
    /** Tăng mỗi lần có ghi: lần đọc bắt đầu trước đó không được coi là còn mới. */
    private final AtomicLong generation = new AtomicLong();
    /** Đã ghi WARN cho chuỗi lỗi đọc hiện tại chưa; chỉ luồng đang đọc ({@link #refreshing}) mới đổi. */
    private volatile boolean warned;

    @Autowired
    public ApprovedKnowledge(KnowledgeStore store) {
        this(store, Clock.systemUTC());
    }

    public ApprovedKnowledge(KnowledgeStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** Khối kiến thức cho {@code channel}; chuỗi rỗng khi không có mục nào. Không bao giờ ném lỗi. */
    public String block(AssistantChannel channel) {
        Snapshot current = snapshot;
        if (clock.instant().isBefore(current.expiresAt())) {
            return current.of(channel);
        }
        if (!refreshing.compareAndSet(false, true)) {
            return current.of(channel);
        }
        try {
            return refresh(current).of(channel);
        } finally {
            refreshing.set(false);
        }
    }

    /** Có ghi vào kho (duyệt, ngừng dùng, sửa): lần gọi {@link #block} kế tiếp đọc lại. */
    public void invalidate() {
        generation.incrementAndGet();
        snapshot = snapshot.expiringAt(Instant.MIN);
    }

    private Snapshot refresh(Snapshot last) {
        long seen = generation.get();
        Instant now = clock.instant();
        try {
            if (!store.available()) {
                return remember(last.expiringAt(retryAt(seen, now)));
            }
            List<Entry> entries = store.approved();
            Snapshot loaded = new Snapshot(build(entries, AssistantChannel.PUBLIC), build(entries, AssistantChannel.APP),
                    retryAt(seen, now));
            warned = false;
            return remember(loaded);
        } catch (RuntimeException e) {
            if (!warned) {
                warned = true;
                // Chỉ tên lớp lỗi: thông điệp lỗi DB có thể kèm cả hàng dữ liệu
                log.warn("Không đọc được kho kiến thức đã duyệt của trợ lý, giữ khối đã biết gần nhất: {}",
                        e.getClass().getSimpleName());
            }
            log.debug("Chuỗi lỗi đọc kho kiến thức đã duyệt của trợ lý: {}", CauseChain.classNames(e));
            return remember(last.expiringAt(retryAt(seen, now)));
        }
    }

    /**
     * Hạn của kết quả vừa có: {@value #TTL_SECONDS} giây, trừ khi có ghi xen vào từ lúc bắt đầu đọc (kết quả đó đã cũ: dùng
     * cho lượt này nhưng lần sau đọc lại ngay).
     */
    private Instant retryAt(long seen, Instant now) {
        return generation.get() == seen ? now.plus(TTL) : Instant.MIN;
    }

    private Snapshot remember(Snapshot next) {
        snapshot = next;
        return next;
    }

    private static String build(List<Entry> entries, AssistantChannel channel) {
        List<Entry> ordered = entries.stream().filter(entry -> entry.status() == KnowledgeStatus.APPROVED)
                .sorted(Comparator.comparingLong(Entry::id)).toList();
        List<String> lines = new ArrayList<>();
        int publicTaken = 0;
        int appTaken = 0;
        for (Entry entry : ordered) {
            if (channel == AssistantChannel.PUBLIC && entry.audience() != AssistantChannel.PUBLIC) {
                continue;
            }
            String title = KnowledgeText.clean(entry.title());
            String body = KnowledgeText.clean(entry.body());
            if (title.isEmpty() || body.isEmpty()) {
                continue;
            }
            int taken = entry.audience() == AssistantChannel.PUBLIC ? ++publicTaken : ++appTaken;
            if (taken <= MAX_PER_AUDIENCE) {
                lines.add("- " + title + ": " + body);
            }
        }
        if (lines.isEmpty()) {
            return "";
        }
        return HEADER + "\n" + FACTS_NOTE + "\n" + String.join("\n", lines);
    }
}
