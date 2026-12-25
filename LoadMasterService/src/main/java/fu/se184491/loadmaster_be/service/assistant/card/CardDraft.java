package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;

import java.util.List;

/**
 * Kết quả một thẻ soạn: hoặc thẻ đã soạn ({@link #PROPOSED}, kèm {@link ActionProposal}) hoặc một trạng thái từ chối không có
 * thẻ. Trạng thái là mã mô hình đọc lại bằng chữ tiếng Việt ({@link CardLabels#statusText}); mã số nội bộ chỉ nằm trong thẻ.
 *
 * <p>{@code notes}: điều mô hình nên nói với người dùng mà thẻ không nói được (từ vựng cảnh báo của ứng dụng là một tập đóng,
 * mã lạ bị ứng dụng bỏ). Ghi chú chỉ vào câu tóm tắt cho mô hình ({@link CardLabels#summary}); không vào thẻ gửi ứng dụng.
 */
public record CardDraft(String status, ActionProposal proposal, List<String> notes) {

    /** Ghi chú: xác nhận sẽ thay phương án xếp hàng đang được duyệt khác của chuyến (engine gỡ duyệt phương án đó). */
    public static final String REPLACES_APPROVED_PLAN = "REPLACES_APPROVED_PLAN";

    public static final String PROPOSED = "PROPOSED";
    public static final String TRIP_NOT_FOUND = "TRIP_NOT_FOUND";
    public static final String TRIP_NOT_EDITABLE = "TRIP_NOT_EDITABLE";
    public static final String LIMIT_REACHED = "LIMIT_REACHED";
    public static final String NO_STOPS = "NO_STOPS";
    public static final String MISSING_COORDINATES = "MISSING_COORDINATES";
    public static final String NO_OPTION = "NO_OPTION";
    public static final String ALREADY_APPROVED = "ALREADY_APPROVED";
    public static final String NOT_PLANNED = "NOT_PLANNED";
    public static final String NO_PACKAGES = "NO_PACKAGES";
    public static final String NO_VEHICLE = "NO_VEHICLE";
    public static final String RUNNING = "RUNNING";
    public static final String NO_CREDIT = "NO_CREDIT";
    public static final String STALE = "STALE";
    /** Phương án xếp hàng còn kiện chưa xếp: API duyệt từ chối {@code PLAN_INCOMPLETE}. */
    public static final String INCOMPLETE = "INCOMPLETE";
    public static final String UNKNOWN_REF = "UNKNOWN_REF";
    public static final String TRIP_HAS_DRIVER = "TRIP_HAS_DRIVER";

    public CardDraft {
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    public CardDraft(String status, ActionProposal proposal) {
        this(status, proposal, List.of());
    }

    /** Từ chối: không có thẻ. */
    public static CardDraft of(String status) {
        return new CardDraft(status, null);
    }

    /** Thẻ đã soạn. */
    public static CardDraft proposed(ActionProposal proposal) {
        return new CardDraft(PROPOSED, proposal);
    }

    /** Thẻ đã soạn kèm ghi chú cho mô hình ({@link #notes}). */
    public static CardDraft proposed(ActionProposal proposal, List<String> notes) {
        return new CardDraft(PROPOSED, proposal, notes);
    }

    public boolean isProposed() {
        return proposal != null;
    }
}
