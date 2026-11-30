package fu.se184491.loadmaster_be.service.assistant.tool;

import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantLink;
import fu.se184491.loadmaster_be.service.assistant.model.UiAction;
import fu.se184491.loadmaster_be.service.assistant.output.UiActionValidator;
import fu.se184491.loadmaster_be.service.assistant.output.UiActionValidator.ViewerPlan;
import org.springframework.ai.chat.model.ToolContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Trạng thái của một lượt hỏi mà công cụ hành động đọc và ghi: phạm vi, ngôn ngữ, liên kết đã gắn, việc chuyển nhân
 * viên, màn sẽ mở, thẻ đề xuất đã soạn, lệnh cho khung 3D, phương án đang xem, chuyến và màn đang mở, ký hiệu yêu cầu
 * giao và đơn nhận chuyến đã đưa cho mô hình. Sổ công cụ đưa nó tới công cụ qua {@link ToolContext}
 * ({@link #CONTEXT_KEY}); dịch vụ đọc lại sau vòng gọi để dựng câu trả lời và lưu tin. Một lượt chạy trên một luồng nên
 * không cần đồng bộ.
 */
public final class AssistantTurn {

    public static final String CONTEXT_KEY = "assistantTurn";
    public static final int MAX_LINKS = 3;
    /** Ký hiệu được nạp từ trí nhớ: {@code R} và số từ 1 đến 9999 (không số 0 đứng đầu). */
    private static final Pattern SEEDED_REF = Pattern.compile("^R[1-9][0-9]{0,3}$");
    /** Tiền tố ký hiệu đơn nhận chuyến ("đơn nhận"); phải khớp {@code RefScrubber}. */
    static final String CLAIM_REF_PREFIX = "DN";

    private final ToolScope scope;
    private final String locale;
    private final Long conversationId;
    private final boolean handoffInvited;
    private final List<Line> recent;
    private final Map<String, AssistantLink> links = new LinkedHashMap<>();
    private final Long viewerPlanId;
    private final String currentTripCode;
    private final String currentPath;
    private final List<UiAction> uiActions = new ArrayList<>();
    /**
     * Ký hiệu yêu cầu giao trong lượt ({@code R1}, {@code R2}…) và mã yêu cầu của nó; chỉ sống hết lượt này, trừ ký hiệu của
     * thẻ gần nhất được nạp lại ở đầu lượt ({@link #seedRef}).
     */
    private final Map<String, Long> requirementsByRef = new LinkedHashMap<>();
    private final Map<Long, String> refsByRequirement = new HashMap<>();
    /** Số lớn nhất trong các ký hiệu đã cấp hay đã nạp: ký hiệu mới là số kế tiếp. */
    private int lastRefNumber;
    /**
     * Ký hiệu đơn nhận chuyến trong lượt ({@code DN1}, {@code DN2}…), đánh số riêng với {@code R}; chỉ sống hết lượt này,
     * không nạp lại từ trí nhớ: lượt sau đọc lại danh sách đơn. Tiền tố {@code DN} ("đơn nhận") cố ý khác chữ cái của mã cửa,
     * kệ, pallet ({@code C1}, {@code C2}…) để ký hiệu không bao giờ trùng một mã thật.
     */
    private final Map<String, ClaimRef> claimsByRef = new LinkedHashMap<>();
    private final Map<Long, String> refsByClaim = new HashMap<>();
    /**
     * Tên của từng ký hiệu đã cấp, cả {@code R} (tên khách) lẫn {@code DN} (tên tài xế); {@code null}: không có tên. Khoá của
     * nó cũng là tập mọi ký hiệu đã cấp trong lượt.
     */
    private final Map<String, String> customersByRef = new LinkedHashMap<>();
    private final Set<String> shownTexts = new LinkedHashSet<>();
    /** Màn lượt này mở ngay khi câu trả lời hiện ra; {@code null}: không mở. */
    private AssistantLink navigate;
    /** Thẻ đề xuất lượt này đã soạn; {@code null}: chưa có. */
    private ActionProposal proposal;
    /** {@code null}: chưa công cụ nào đọc phương án đang xem trong lượt này. */
    private Optional<ViewerPlan> viewerPlan;
    private String ticketCode;
    private boolean ticketReported;
    private boolean handoffOffered;

    /** Một tin của hội thoại, cũ trước; tin cuối là câu hỏi của lượt này. */
    public record Line(boolean fromUser, String text) {
    }

    /**
     * Đơn nhận chuyến mà một ký hiệu {@code DN…} chỉ tới: mã đơn nội bộ (không bao giờ đưa cho mô hình), mã chuyến và tên đầy
     * đủ của tài xế (công cụ có thể cắt ngắn tên đưa cho mô hình, thẻ thì hiện đủ), để dựng thẻ mà không đọc lại.
     */
    public record ClaimRef(Long claimId, String tripCode, String driverName) {
    }

    /**
     * @param conversationId hội thoại đã lưu, {@code null} khi lượt này mở hội thoại mới
     * @param handoffInvited tin trợ lý liền trước đã mời chuyển nhân viên ({@code handoff_offered})
     * @param ticketCode     yêu cầu hỗ trợ hội thoại đã có, hoặc {@code null}
     */
    public AssistantTurn(ToolScope scope, String locale, Long conversationId, boolean handoffInvited,
                         String ticketCode, List<Line> recent) {
        this(scope, locale, conversationId, handoffInvited, ticketCode, recent, null);
    }

    /** @param viewerPlanId phương án đang mở ở khung 3D (chỉ khi {@code scope.viewer()}), hoặc {@code null} */
    public AssistantTurn(ToolScope scope, String locale, Long conversationId, boolean handoffInvited,
                         String ticketCode, List<Line> recent, Long viewerPlanId) {
        this(scope, locale, conversationId, handoffInvited, ticketCode, recent, viewerPlanId, null, null);
    }

    /**
     * @param currentTripCode mã chuyến đang mở đã tra được trong công ty của người hỏi, hoặc {@code null}
     * @param currentPath     màn đang mở, mã chuyến thay cho số trong địa chỉ; {@code null} khi không có màn hợp lệ
     */
    public AssistantTurn(ToolScope scope, String locale, Long conversationId, boolean handoffInvited,
                         String ticketCode, List<Line> recent, Long viewerPlanId, String currentTripCode,
                         String currentPath) {
        this.scope = scope;
        this.locale = locale;
        this.conversationId = conversationId;
        this.handoffInvited = handoffInvited;
        this.ticketCode = ticketCode;
        this.recent = recent == null ? List.of() : List.copyOf(recent);
        this.viewerPlanId = scope != null && scope.viewer() ? viewerPlanId : null;
        this.currentTripCode = currentTripCode;
        this.currentPath = currentPath;
    }

    /** Lượt của một lần gọi công cụ; thiếu là lỗi lập trình (sổ công cụ luôn gắn lượt khi gọi qua {@link AssistantToolRegistry#toolsFor(AssistantTurn, ToolCallLog)}). */
    public static AssistantTurn of(ToolContext context) {
        Object turn = context == null ? null : context.getContext().get(CONTEXT_KEY);
        if (turn instanceof AssistantTurn found) {
            return found;
        }
        throw new IllegalStateException("Công cụ hành động được gọi ngoài một lượt hỏi");
    }

    public ToolScope scope() {
        return scope;
    }

    public String locale() {
        return locale;
    }

    public Long conversationId() {
        return conversationId;
    }

    public boolean handoffInvited() {
        return handoffInvited;
    }

    public List<Line> recent() {
        return recent;
    }

    /** Gắn một liên kết; trùng đích thì tính một lần. {@code false} khi đã đủ {@value #MAX_LINKS} liên kết khác. */
    public boolean addLink(AssistantLink link) {
        if (links.containsKey(link.to())) {
            return true;
        }
        if (links.size() >= MAX_LINKS) {
            return false;
        }
        links.put(link.to(), link);
        return true;
    }

    public List<AssistantLink> links() {
        return List.copyOf(links.values());
    }

    /**
     * Mở một màn khi câu trả lời hiện ra. Mỗi lượt mở một màn: gọi lại với đúng màn đó vẫn được, màn khác thì
     * {@code false} và màn đã mở giữ nguyên.
     */
    public boolean open(AssistantLink link) {
        if (navigate != null && !navigate.to().equals(link.to())) {
            return false;
        }
        navigate = link;
        return true;
    }

    /** Màn lượt này mở, hoặc {@code null} khi không mở màn nào. */
    public AssistantLink navigate() {
        return navigate;
    }

    /** Ghi thẻ đề xuất của lượt. Mỗi lượt một thẻ: đã có thẻ thì {@code false} và thẻ cũ giữ nguyên. */
    public boolean propose(ActionProposal proposal) {
        Objects.requireNonNull(proposal, "proposal");
        if (this.proposal != null) {
            return false;
        }
        this.proposal = proposal;
        return true;
    }

    /** Thẻ đề xuất lượt này đã soạn, hoặc {@code null} khi lượt không soạn thẻ nào. */
    public ActionProposal proposal() {
        return proposal;
    }

    /** Phương án đang mở ở khung 3D, hoặc {@code null} khi lượt không hỏi từ khung 3D. */
    public Long viewerPlanId() {
        return viewerPlanId;
    }

    /** Mã chuyến đang mở, hoặc {@code null} khi màn không phải của một chuyến hay chuyến không tra được. */
    public String currentTripCode() {
        return currentTripCode;
    }

    /** Màn đang mở sau khi làm sạch, mã chuyến thay cho số; {@code null} khi không có màn hợp lệ. */
    public String currentPath() {
        return currentPath;
    }

    /** Phương án đang xem, đọc một lần mỗi lượt qua {@code loader} (trống: không đọc được, ví dụ của công ty khác). */
    public Optional<ViewerPlan> viewerPlan(Supplier<Optional<ViewerPlan>> loader) {
        if (viewerPlan == null) {
            viewerPlan = viewerPlanId == null ? Optional.empty() : loader.get();
        }
        return viewerPlan;
    }

    /** Phương án đang xem nếu công cụ đã đọc trong lượt này; dịch vụ dùng để lọc lệnh lần cuối. */
    public Optional<ViewerPlan> loadedViewerPlan() {
        return viewerPlan == null ? Optional.empty() : viewerPlan;
    }

    /**
     * Thêm một lệnh cho khung 3D (đã kiểm ở công cụ). Lệnh trùng tính một lần. {@code false} khi đã đủ
     * {@value UiActionValidator#MAX_ACTIONS} lệnh.
     */
    public boolean addUiAction(UiAction action) {
        if (uiActions.contains(action)) {
            return true;
        }
        if (uiActions.size() >= UiActionValidator.MAX_ACTIONS) {
            return false;
        }
        uiActions.add(action);
        return true;
    }

    public List<UiAction> uiActions() {
        return List.copyOf(uiActions);
    }

    /**
     * Ký hiệu của một yêu cầu giao trong lượt này ({@code R1}, {@code R2}… theo thứ tự lần đầu được đưa ra). Mô hình
     * không bao giờ thấy mã số nội bộ: nó chỉ nói lại ký hiệu, và máy chủ đổi về mã bằng {@link #requirementOf}. Cùng
     * yêu cầu luôn cùng ký hiệu trong lượt, dù bộ lọc hay thứ tự gọi ra sao.
     */
    public String refFor(Long requirementId, String customerName) {
        return refFor(requirementId, customerName, null);
    }

    /**
     * Như {@link #refFor(Long, String)}, kèm điểm đến của yêu cầu. Tên khách để đổi ký hiệu mô hình lỡ viết về tên (trống
     * thì dùng chữ chung "yêu cầu giao"); tên khách và điểm đến còn được ghi như {@link #noteShown}.
     */
    public String refFor(Long requirementId, String customerName, String destination) {
        Objects.requireNonNull(requirementId, "requirementId");
        String ref = refsByRequirement.computeIfAbsent(requirementId, id -> {
            String issued = "R" + (++lastRefNumber);
            requirementsByRef.put(issued, id);
            return issued;
        });
        if (customerName != null && !customerName.isBlank()) {
            customersByRef.put(ref, customerName.strip());
        } else {
            customersByRef.putIfAbsent(ref, null);
        }
        noteShown(customerName, destination);
        return ref;
    }

    /**
     * Ghi tên khách và điểm đến của một dòng công cụ đã đưa cho mô hình, kể cả dòng không cấp ký hiệu: ký hiệu nằm sẵn trong
     * chữ thật đó ({@code Kho R2}) không bao giờ bị thay, dòng đó có ký hiệu hay không.
     */
    public void noteShown(String customerName, String destination) {
        if (customerName != null && !customerName.isBlank()) {
            shownTexts.add(customerName);
        }
        if (destination != null && !destination.isBlank()) {
            shownTexts.add(destination);
        }
    }

    /**
     * Nạp lại một dòng của thẻ gần nhất của hội thoại (máy chủ nhớ ở {@code ConversationMemory}) trước khi lượt chạy:
     * mô hình đã thấy ký hiệu đó ở khối ngữ cảnh nên có thể soạn lại thẻ mà không cần đọc lại danh sách. Ký hiệu mới cấp
     * tiếp số sau số lớn nhất đã nạp; ký hiệu không thuộc thẻ đó hay lượt này vẫn là lạ ({@link #requirementOf}). Tên khách
     * và điểm đến được ghi như {@link #refFor(Long, String, String)}, nên ký hiệu mô hình lỡ viết ra cũng bị bỏ.
     *
     * @return {@code false} khi bỏ qua dòng: ký hiệu sai dạng, ký hiệu hay yêu cầu đã có ký hiệu
     */
    public boolean seedRef(String ref, Long requirementId, String customerName, String destination) {
        if (ref == null || requirementId == null || !SEEDED_REF.matcher(ref).matches()
                || requirementsByRef.containsKey(ref) || refsByRequirement.containsKey(requirementId)) {
            return false;
        }
        requirementsByRef.put(ref, requirementId);
        refsByRequirement.put(requirementId, ref);
        lastRefNumber = Math.max(lastRefNumber, Integer.parseInt(ref.substring(1)));
        customersByRef.put(ref, customerName == null || customerName.isBlank() ? null : customerName.strip());
        noteShown(customerName, destination);
        return true;
    }

    /** Mã yêu cầu của một ký hiệu do lượt này đưa ra; trống với ký hiệu lạ, của lượt khác hay {@code null}. */
    public Optional<Long> requirementOf(String ref) {
        return Optional.ofNullable(ref == null ? null : requirementsByRef.get(ref));
    }

    /** Ký hiệu của một yêu cầu trong lượt này (đã cấp hay đã nạp); trống khi lượt chưa nhắc tới yêu cầu đó. */
    public Optional<String> refOf(Long requirementId) {
        return Optional.ofNullable(requirementId == null ? null : refsByRequirement.get(requirementId));
    }

    /**
     * Ký hiệu của một đơn nhận chuyến trong lượt này ({@code DN1}, {@code DN2}… theo thứ tự lần đầu được đưa ra, đánh số riêng
     * với {@code R}). Mô hình không bao giờ thấy mã đơn: nó chỉ nói lại ký hiệu, và máy chủ đổi về đơn bằng
     * {@link #claimOf}. Cùng đơn luôn cùng ký hiệu trong lượt. Tên tài xế (đầy đủ, không cắt) và mã chuyến được ghi như
     * {@link #noteShown}, và tên tài xế là chữ thay thế khi mô hình lỡ viết ký hiệu cho người dùng
     * ({@link #withoutIssuedRefs}). Chỉ gọi cho đơn thật sự đưa cho mô hình: ký hiệu của đơn không đưa ra là ký hiệu thừa.
     */
    public String claimRefFor(Long claimId, String tripCode, String driverName) {
        Objects.requireNonNull(claimId, "claimId");
        String ref = refsByClaim.computeIfAbsent(claimId, id -> {
            String issued = CLAIM_REF_PREFIX + (claimsByRef.size() + 1);
            claimsByRef.put(issued, new ClaimRef(id, tripCode, driverName));
            return issued;
        });
        if (driverName != null && !driverName.isBlank()) {
            customersByRef.put(ref, driverName.strip());
        } else {
            customersByRef.putIfAbsent(ref, null);
        }
        noteShown(driverName, tripCode);
        return ref;
    }

    /** Đơn của một ký hiệu do lượt này đưa ra; trống với ký hiệu lạ, của lượt khác, ký hiệu yêu cầu hay {@code null}. */
    public Optional<ClaimRef> claimOf(String ref) {
        return Optional.ofNullable(ref == null ? null : claimsByRef.get(ref));
    }

    /**
     * Câu trả lời đã bỏ các ký hiệu do chính lượt này đưa ra mà mô hình lỡ viết cho người dùng: ký hiệu yêu cầu giao
     * ({@code R1}…) và ký hiệu đơn nhận chuyến ({@code DN1}…), cùng một cách; ví dụ dưới đây viết bằng {@code R}, tên khách
     * của {@code DN} là tên tài xế và chữ chung là "đơn nhận chuyến" (chữ chung của mỗi loại riêng: "đơn" chỉ thuộc đơn nhận
     * chuyến). Chữ {@code C1}, {@code C2}… (cửa, kệ, pallet) không bao giờ là ký hiệu nên không bao giờ bị đụng. Bốn dạng đứng cạnh tên
     * khách hay trong ngoặc ({@code (R7)}, {@code (R1, khẩn)}, {@code R1 Siêu thị…}, {@code R1 (Siêu thị…)}) thì bỏ hẳn;
     * ký hiệu đã cấp còn sót ở chỗ khác ({@code R1 và R2 đã đủ kiện}, {@code ref R3}) được thay bằng tên khách của yêu
     * cầu đó (hay "yêu cầu giao" khi yêu cầu không có tên), hoặc chỉ bỏ khi tên khách đã đứng sát nó ({@code R1 **Siêu
     * thị**}). Ký hiệu chưa đưa ra trong lượt ({@code R9}, {@code QR1}, {@code PK-R1}, {@code /R1}) và ký hiệu đã nằm sẵn
     * trong tên khách hay điểm đến của bất kỳ dòng nào đã đưa ra ({@code Kho R1}) không bao giờ bị đụng. Lượt chưa
     * đưa ký hiệu nào thì trả đúng chuỗi đã nhận; bỏ xong mà không còn chữ hay số nào thì trả chuỗi rỗng.
     */
    public String withoutIssuedRefs(String text) {
        if (customersByRef.isEmpty()) {
            return text;
        }
        boolean english = "en".equals(locale);
        String fallback = english ? "the delivery requirement" : "yêu cầu giao";
        String claimFallback = english ? "the trip claim" : "đơn nhận chuyến";
        return RefScrubber.strip(text, customersByRef, shownTexts, fallback, claimFallback);
    }

    /** Lượt này hỏi người dùng có muốn chuyển cho nhân viên không. */
    public void offerHandoff() {
        handoffOffered = true;
    }

    public boolean handoffOffered() {
        return handoffOffered && !ticketReported;
    }

    /** Yêu cầu hỗ trợ của hội thoại (đã có từ trước hoặc vừa tạo). */
    public String ticketCode() {
        return ticketCode;
    }

    /** Công cụ đã báo mã yêu cầu hỗ trợ cho mô hình trong lượt này; câu trả lời mang mã đó. */
    public void reportTicket(String code) {
        ticketCode = code;
        ticketReported = code != null;
    }

    /** Mã yêu cầu hỗ trợ trả về cùng câu trả lời: chỉ khi lượt này tạo hoặc nhắc lại phiếu. */
    public String reportedTicketCode() {
        return ticketReported ? ticketCode : null;
    }
}
