package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;

/**
 * Kết quả một thẻ soạn: hoặc thẻ đã soạn ({@link #PROPOSED}, kèm {@link ActionProposal}) hoặc một trạng thái từ chối không có
 * thẻ. Trạng thái là mã mô hình đọc lại bằng chữ tiếng Việt ({@link CardLabels#statusText}); mã số nội bộ chỉ nằm trong thẻ.
 */
public record CardDraft(String status, ActionProposal proposal) {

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
    public static final String UNKNOWN_REF = "UNKNOWN_REF";
    public static final String TRIP_HAS_DRIVER = "TRIP_HAS_DRIVER";

    /** Từ chối: không có thẻ. */
    public static CardDraft of(String status) {
        return new CardDraft(status, null);
    }

    /** Thẻ đã soạn. */
    public static CardDraft proposed(ActionProposal proposal) {
        return new CardDraft(PROPOSED, proposal);
    }

    public boolean isProposed() {
        return proposal != null;
    }
}
