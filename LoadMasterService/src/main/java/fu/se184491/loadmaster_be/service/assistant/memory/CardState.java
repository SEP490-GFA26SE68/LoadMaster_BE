package fu.se184491.loadmaster_be.service.assistant.memory;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Thẻ gần nhất của một hội thoại và kết cục người dùng báo về: thứ duy nhất trợ lý nhớ giữa các lượt. Máy chủ dựng từ
 * thẻ đã gửi ({@link #opened}) và từ lời báo của ứng dụng ({@link #decided}); chữ đưa vào ngữ cảnh của lượt sau chỉ do máy
 * chủ dựng từ đây, không chép chữ nào từ trình duyệt.
 *
 * <p>Đọc từ JSON phải chịu được mục cũ (thiếu trường) lẫn mục của bản mới hơn (thừa trường): {@code type} giữ là chuỗi
 * thường để thêm loại thẻ sau này không làm hỏng mục đang lưu.
 *
 * <p>Thẻ một việc (tối ưu tuyến, duyệt phương án, chạy tối ưu 3D, duyệt đơn nhận chuyến) không có dòng: {@code items} rỗng,
 * và kết cục của cả thẻ là một "dòng" duy nhất ({@link #total()}): {@code okCount} 1 là xong, 0 là không; lỗi (nếu có) nằm ở
 * {@link Failure} không có {@code ref}.
 *
 * @param cardId    mã thẻ ({@link ActionProposal#id()})
 * @param type      loại thẻ ({@link ActionProposal#type()}); {@code null} ở mục cũ
 * @param tripCode  mã chuyến của thẻ
 * @param status    {@link #OPEN}, {@link #DONE}, {@link #PARTIAL}, {@link #FAILED} hay {@link #DISMISSED}; thiếu là {@link #OPEN}
 * @param okCount   số yêu cầu thành công theo lời ứng dụng; {@code null} khi thẻ chưa quyết
 * @param failures  yêu cầu lỗi và mã lỗi ứng dụng báo
 * @param preparedAt lúc thẻ được gửi cho người dùng
 * @param decidedAt  lúc ứng dụng báo kết cục
 * @param option    nhãn phương án (một chữ in hoa) của thẻ duyệt phương án; {@code null} ở loại thẻ khác và ở mục cũ
 * @param driver    tên tài xế của thẻ duyệt đơn nhận chuyến; {@code null} ở loại thẻ khác và ở mục cũ
 * @param nextSteps tên các loại thẻ máy chủ định dẫn tiếp sau thẻ này; rỗng ở mục cũ
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CardState(String cardId, String type, String tripCode, List<CardItem> items, String status,
                        Integer okCount, List<Failure> failures, Instant preparedAt, Instant decidedAt,
                        String option, String driver, List<String> nextSteps) {

    public static final String OPEN = "OPEN";
    public static final String DONE = "DONE";
    public static final String PARTIAL = "PARTIAL";
    public static final String FAILED = "FAILED";
    public static final String DISMISSED = "DISMISSED";
    /** Các kết cục ứng dụng được báo về ({@link #OPEN} không phải kết cục). */
    public static final Set<String> OUTCOMES = Set.of(DONE, PARTIAL, FAILED, DISMISSED);

    /**
     * Một dòng của thẻ. {@code ref} là ký hiệu ({@code R1}…) mô hình đã nói tới dòng đó; mã yêu cầu chỉ để máy chủ soạn
     * lại thẻ, không bao giờ đưa cho mô hình.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CardItem(String ref, Long requirementId, String customerName, String destination) {
    }

    /**
     * Một dòng lỗi: ký hiệu của yêu cầu và mã lỗi (đã kiểm dạng {@code ^[A-Z0-9_]{1,64}$} ở cửa vào). Thẻ một việc không có
     * dòng nên lỗi của nó có {@code ref} {@code null}.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Failure(String ref, String code) {
    }

    public CardState {
        items = items == null ? List.of() : List.copyOf(items);
        failures = failures == null ? List.of() : List.copyOf(failures);
        status = status == null ? OPEN : status;
        nextSteps = nextSteps == null ? List.of() : List.copyOf(nextSteps);
    }

    /** Mục ở dạng trước khi thẻ một việc ra đời: không phương án, tài xế hay bước tiếp. */
    public CardState(String cardId, String type, String tripCode, List<CardItem> items, String status, Integer okCount,
                     List<Failure> failures, Instant preparedAt, Instant decidedAt) {
        this(cardId, type, tripCode, items, status, okCount, failures, preparedAt, decidedAt, null, null, List.of());
    }

    /**
     * Thẻ vừa gửi cho người dùng, chưa ai bấm. {@code refOf} cho ký hiệu mô hình đã dùng cho một yêu cầu trong lượt này.
     */
    public static CardState opened(ActionProposal proposal, Function<Long, Optional<String>> refOf, Instant now) {
        List<CardItem> items = proposal.items().stream()
                .map(item -> new CardItem(refOf.apply(item.requirementId()).orElse(null), item.requirementId(),
                        item.customerName(), item.destination()))
                .toList();
        return new CardState(proposal.id(), proposal.type(), proposal.tripCode(), items, OPEN, null, List.of(), now,
                null, proposal.detail(ActionProposal.Detail.OPTION), proposal.detail(ActionProposal.Detail.DRIVER),
                proposal.nextSteps());
    }

    /** Cùng thẻ sau khi ứng dụng báo kết cục. */
    public CardState decided(String outcome, int ok, List<Failure> failed, Instant now) {
        return new CardState(cardId, type, tripCode, items, outcome, ok, failed, preparedAt, now, option, driver,
                nextSteps);
    }

    /** Thẻ đã có kết cục (kể cả "người dùng bỏ qua"). Không đặt tên {@code isX}: Jackson sẽ coi là một trường. */
    public boolean hasOutcome() {
        return !OPEN.equals(status);
    }

    /** Số "dòng" để đếm kết cục: số yêu cầu trên thẻ đưa yêu cầu vào chuyến, một với thẻ một việc ({@link ActionProposal#totalOf}). */
    public int total() {
        return ActionProposal.totalOf(type, items.size());
    }
}
