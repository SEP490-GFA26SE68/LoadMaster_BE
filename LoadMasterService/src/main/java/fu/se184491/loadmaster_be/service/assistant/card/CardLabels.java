package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.output.LinkCatalog;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Tên tiếng Việt của các loại thẻ, dùng ở hai nơi mô hình đọc: câu tóm tắt trong kết quả công cụ soạn thẻ và dòng "Thẻ
 * gần nhất" / "Các bước còn lại của kế hoạch" trong ngữ cảnh lượt sau. Hai nơi dùng cùng một câu để mô hình không thấy
 * cùng một thẻ được gọi bằng hai tên. Tên bước và mã bước ({@code nextSteps}) cũng chuẩn hoá ở đây.
 */
public final class CardLabels {

    /** Tên việc của từng loại thẻ, không kèm phương án hay chuyến. */
    private static final Map<String, String> STEP_NAMES = Map.of(
            ActionProposal.ASSIGN_REQUIREMENTS, "đưa yêu cầu giao vào chuyến",
            ActionProposal.OPTIMIZE_ROUTE, "tối ưu tuyến",
            ActionProposal.APPROVE_ROUTE, "duyệt phương án tuyến",
            ActionProposal.RUN_OPTIMIZATION, "chạy tối ưu xếp hàng 3D",
            ActionProposal.APPROVE_PLAN, "duyệt phương án xếp hàng",
            ActionProposal.APPROVE_CLAIM, "duyệt đơn nhận chuyến");

    private static final Pattern OPTION_LABEL = Pattern.compile("^[A-Z]$");
    private static final Pattern WHOLE = Pattern.compile("^[0-9]{1,9}$");
    private static final Pattern DECIMAL = Pattern.compile("^[0-9]{1,6}(\\.[0-9])?$");
    private static final DateTimeFormatter DEPARTURE_PARSE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final DateTimeFormatter DEPARTURE_SHOWN = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    private static final Map<String, String> OBJECTIVE_TEXTS = Map.of(
            "SHORTEST", "mục tiêu đường ngắn nhất",
            "AVOID_CONGESTION", "mục tiêu tránh kẹt xe",
            "DEADLINE_FIRST", "mục tiêu ưu tiên hạn giao");

    private static final Map<String, String> WARNING_TEXTS = Map.of(
            ActionProposal.STALES_PLANS, "cảnh báo: duyệt tuyến này làm các phương án xếp hàng của chuyến thành lỗi thời",
            ActionProposal.BACK_TO_DRAFT, "cảnh báo: xác nhận xong chuyến quay về Nháp",
            ActionProposal.NO_UNDO, "cảnh báo: duyệt xong không hoàn tác được");

    /**
     * Điều mô hình nên nói thêm với người dùng mà thẻ không nói được ({@link CardDraft#notes}): từ vựng cảnh báo của ứng dụng
     * là một tập đóng. Mã không có ở đây thì bị bỏ, không bao giờ vào chữ thô.
     */
    private static final Map<String, String> NOTE_TEXTS = Map.of(
            CardDraft.REPLACES_APPROVED_PLAN, "chuyến đang có một phương án xếp hàng đã duyệt, bấm Xác nhận sẽ thay nó bằng "
                    + "phương án này (kho và tài xế sẽ đọc phương án mới)");

    /**
     * Vì sao một thẻ không soạn được, đưa cho mô hình thay mã. Mô hình nói lại cho người dùng bằng lời của nó và đề nghị việc
     * có thể làm (ví dụ chạy tối ưu trước khi duyệt phương án); không câu nào ở đây hứa một việc đã được làm.
     */
    private static final Map<String, String> STATUS_TEXTS = Map.ofEntries(
            Map.entry(CardDraft.LIMIT_REACHED, "lượt này đã có một thẻ; việc còn lại để lượt sau"),
            Map.entry(CardDraft.TRIP_NOT_FOUND, "không tìm thấy chuyến này"),
            Map.entry(CardDraft.TRIP_NOT_EDITABLE, "chuyến không còn ở Nháp hay Đã lập kế hoạch nên không làm được việc này"),
            Map.entry(CardDraft.NO_STOPS, "chuyến chưa có điểm giao nào"),
            Map.entry(CardDraft.MISSING_COORDINATES, "có điểm giao chưa có toạ độ"),
            Map.entry(CardDraft.NO_OPTION, "không có phương án đó trong lần chạy mới nhất của chuyến"),
            Map.entry(CardDraft.ALREADY_APPROVED, "phương án này đã được duyệt rồi"),
            Map.entry(CardDraft.NOT_PLANNED, "chuyến chưa ở trạng thái Đã lập kế hoạch"),
            Map.entry(CardDraft.NO_PACKAGES, "chuyến chưa có kiện nào"),
            Map.entry(CardDraft.NO_VEHICLE, "chuyến chưa gắn xe"),
            Map.entry(CardDraft.RUNNING, "chuyến đang có một lần tối ưu chạy, chờ nó xong"),
            Map.entry(CardDraft.NO_CREDIT, "công ty không đủ credit để chạy tối ưu"),
            Map.entry(CardDraft.STALE, "phương án đã lỗi thời (hàng, xe hay điểm giao đã đổi sau khi tối ưu), cần tối ưu lại"),
            Map.entry(CardDraft.INCOMPLETE, "phương án còn kiện chưa xếp nên chưa duyệt được; chọn phương án xếp đủ, đổi xe "
                    + "lớn hơn hoặc bớt hàng rồi tối ưu lại"),
            Map.entry(CardDraft.UNKNOWN_REF, "ký hiệu đơn nhận chuyến này không còn đúng; đọc lại danh sách đơn nhận chuyến"),
            Map.entry(CardDraft.TRIP_HAS_DRIVER, "chuyến đã có tài xế"));

    private CardLabels() {
    }

    /** Tên việc của một loại thẻ; {@code null} khi không phải loại thẻ máy chủ biết. */
    public static String stepName(String type) {
        return type == null ? null : STEP_NAMES.get(type);
    }

    /**
     * Câu nói một thẻ một việc làm gì, ví dụ {@code duyệt phương án tuyến B cho chuyến TRIP-X}. {@code option} và
     * {@code driver} đã là chữ hiển thị được (phương án gọn, tên tài xế gộp một dòng và đặt trong nháy kép) hay
     * {@code null}; {@code tripCode} đã kiểm dạng hay {@code null} (khi đó là "một chuyến"). Loại không phải một trong năm
     * thẻ một việc thì {@code null}.
     */
    public static String describe(String type, String option, String driver, String tripCode) {
        String name = ActionProposal.ASSIGN_REQUIREMENTS.equals(type) ? null : stepName(type);
        if (name == null) {
            return null;
        }
        StringBuilder out = new StringBuilder(name);
        boolean choosesAnOption = ActionProposal.APPROVE_ROUTE.equals(type) || ActionProposal.APPROVE_PLAN.equals(type);
        if (choosesAnOption && option != null) {
            out.append(' ').append(option);
        }
        if (ActionProposal.APPROVE_CLAIM.equals(type) && driver != null) {
            out.append(" của tài xế ").append(driver);
        }
        return out.append(tripCode == null ? " cho một chuyến" : " cho chuyến " + tripCode).toString();
    }

    /**
     * Các bước tiếp mô hình đưa vào: chỉ tên loại thẻ máy chủ biết (bỏ khoảng trắng đầu cuối, viết hoa), bỏ giá trị lạ, bỏ loại
     * của chính thẻ ({@code ownType}) và giá trị lặp, giữ thứ tự, tối đa {@value ActionProposal#MAX_NEXT_STEPS}.
     */
    public static List<String> nextSteps(List<String> raw, String ownType) {
        Set<String> kept = new LinkedHashSet<>();
        if (raw != null) {
            for (String step : raw) {
                String type = step == null ? "" : step.strip().toUpperCase(java.util.Locale.ROOT);
                if (kept.size() < ActionProposal.MAX_NEXT_STEPS && ActionProposal.TYPES.contains(type)
                        && !type.equals(ownType)) {
                    kept.add(type);
                }
            }
        }
        return new ArrayList<>(kept);
    }

    // ---- Chữ đưa cho mô hình sau khi soạn thẻ: trạng thái, tóm tắt, và những gì người dùng thấy trên thẻ ----

    /** Lý do không soạn được thẻ, bằng chữ tiếng Việt; mã lạ (và {@code PROPOSED}) thì {@code null}. */
    public static String statusText(String status) {
        return status == null ? null : STATUS_TEXTS.get(status);
    }

    /**
     * Một câu cho mô hình biết kết quả của lần soạn: thẻ đã soạn (nói thẻ gì, cho chuyến nào, và người dùng còn phải bấm Xác
     * nhận, kèm lưu ý nếu thẻ có {@link CardDraft#notes}) hoặc lý do không soạn được. Không có mã số nội bộ nào; mã lạ thì
     * chuỗi rỗng.
     */
    public static String summary(CardDraft draft) {
        ActionProposal proposal = draft.proposal();
        if (proposal == null) {
            String text = statusText(draft.status());
            return text == null ? "" : text;
        }
        String trip = LinkCatalog.isTripCode(proposal.tripCode()) ? proposal.tripCode() : null;
        String option = proposal.detail(ActionProposal.Detail.OPTION);
        String what = describe(proposal.type(), option != null && OPTION_LABEL.matcher(option).matches() ? option : null,
                AssistantPromptBuilder.quoted(proposal.detail(ActionProposal.Detail.DRIVER)), trip);
        String notes = draft.notes().stream().map(NOTE_TEXTS::get).filter(Objects::nonNull)
                .collect(Collectors.joining("; "));
        return (what == null ? "đã soạn thẻ" : "đã soạn thẻ " + what) + ", chờ người dùng bấm Xác nhận"
                + (notes.isEmpty() ? "" : "; lưu ý: " + notes);
    }

    /**
     * Những gì người dùng thấy trên thẻ, từng dòng một bằng chữ tiếng Việt, để mô hình nói đúng với thẻ mà không lặp lại số
     * liệu bằng cách khác. Chỉ giá trị đúng dạng mới có dòng (một giá trị lạ không bao giờ vào chữ thô); tên xe và tên tài xế
     * gộp một dòng và đặt trong nháy kép. Không mã số nội bộ nào (mã chuyến, mã đích, mã thẻ).
     */
    public static List<String> onCard(ActionProposal proposal) {
        List<String> lines = new ArrayList<>();
        for (ActionProposal.Detail detail : proposal.details()) {
            String line = detailText(detail.code(), detail.value());
            if (line != null) {
                lines.add(line);
            }
        }
        if (proposal.creditCost() != null) {
            lines.add("tốn " + proposal.creditCost() + " credit"
                    + (proposal.creditBalance() == null ? "" : ", số dư " + proposal.creditBalance()));
        } else if (ActionProposal.USES_CREDIT.equals(proposal.warning())) {
            lines.add("tốn credit");
        }
        String warning = proposal.warning() == null ? null : WARNING_TEXTS.get(proposal.warning());
        if (warning != null) {
            lines.add(warning);
        }
        return lines;
    }

    private static String detailText(String code, String value) {
        if (code == null || value == null) {
            return null;
        }
        return switch (code) {
            case ActionProposal.Detail.OPTION -> OPTION_LABEL.matcher(value).matches() ? "phương án " + value : null;
            case ActionProposal.Detail.OBJECTIVE -> OBJECTIVE_TEXTS.get(value);
            case ActionProposal.Detail.DISTANCE_KM -> DECIMAL.matcher(value).matches() ? "quãng đường " + value + " km" : null;
            case ActionProposal.Detail.DURATION_MIN -> counted(value, "thời gian chạy xe ", " phút");
            case ActionProposal.Detail.LATE_STOPS -> counted(value, "", " điểm trễ hạn");
            case ActionProposal.Detail.STOPS -> counted(value, "", " điểm giao");
            case ActionProposal.Detail.PACKAGES -> counted(value, "", " kiện");
            case ActionProposal.Detail.VEHICLE -> named("xe ", value);
            case ActionProposal.Detail.VOLUME_PERCENT -> DECIMAL.matcher(value).matches()
                    ? "thể tích sử dụng " + value + "%" : null;
            case ActionProposal.Detail.PLACED -> counted(value, "", " kiện đã xếp");
            case ActionProposal.Detail.UNPLACED -> counted(value, "", " kiện chưa xếp");
            case ActionProposal.Detail.DRIVER -> named("tài xế ", value);
            case ActionProposal.Detail.DEPARTURE -> departureText(value);
            default -> null;
        };
    }

    private static String counted(String value, String before, String after) {
        return WHOLE.matcher(value).matches() ? before + value + after : null;
    }

    private static String named(String before, String value) {
        String quoted = AssistantPromptBuilder.quoted(value);
        return quoted == null ? null : before + quoted;
    }

    private static String departureText(String value) {
        try {
            return "xuất phát " + LocalDateTime.parse(value, DEPARTURE_PARSE).format(DEPARTURE_SHOWN);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
