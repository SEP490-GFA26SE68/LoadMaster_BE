package fu.se184491.loadmaster_be.controller.assistant;

import fu.se184491.loadmaster_be.constant.assistant.KnowledgeStatus;
import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.request.assistant.KnowledgeDraftRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.KnowledgeRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.KnowledgeTryRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.KnowledgeVersionRequest;
import fu.se184491.loadmaster_be.dto.response.assistant.EvalCaseResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeDraftsResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeItemResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.KnowledgeTryResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.LearningSignalsResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeDraftService;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeService;
import fu.se184491.loadmaster_be.service.assistant.learning.KnowledgeTryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Màn học của trợ lý cho người duyệt: tín hiệu từ người dùng và kho kiến thức do người duyệt. Chỉ SYSTEM_SUPPORTER và
 * SYSTEM_ADMIN; chưa đăng nhập là 401 (đường dẫn này không nằm trong danh sách mở của {@code WebSecurityConfig}). Chưa chạy
 * V63 thì mọi endpoint trả {@code ASSISTANT_LEARNING_UNAVAILABLE} (503).
 *
 * <p>GET /api/assistant/learning/signals · GET, POST /api/assistant/learning/knowledge · PUT
 * /api/assistant/learning/knowledge/{id} · POST /api/assistant/learning/knowledge/{id}/{approve|reject|retire|try}
 * · POST /api/assistant/learning/drafts · GET /api/assistant/learning/eval-cases
 */
@RestController
@RequestMapping("/api/assistant/learning")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('SYSTEM_SUPPORTER', 'SYSTEM_ADMIN')")
public class AssistantLearningController {

    private static final String DEFAULT_DAYS = "14";

    private final KnowledgeService knowledgeService;
    private final KnowledgeDraftService draftService;
    private final KnowledgeTryService tryService;
    private final CurrentUserService currentUserService;

    // GET /api/assistant/learning/signals?days=14
    // days nhận chuỗi để chữ không phải số cũng là INVALID_INPUT (bộ xử lý lỗi chung trả 400 không mã cho sai kiểu), và để
    // chưa có bảng thì 503 đứng trước việc kiểm cửa sổ ngày: cả hai do service quyết định.
    @GetMapping("/signals")
    public ApiResponse<LearningSignalsResponse> signals(@RequestParam(defaultValue = DEFAULT_DAYS) String days) {
        return ApiResponse.success(knowledgeService.signals(days));
    }

    // GET /api/assistant/learning/knowledge?status=DRAFT
    @GetMapping("/knowledge")
    public ApiResponse<List<KnowledgeItemResponse>> list(@RequestParam(required = false) String status) {
        return ApiResponse.success(knowledgeService.list(statusOf(status)));
    }

    // POST /api/assistant/learning/knowledge
    @PostMapping("/knowledge")
    public ApiResponse<KnowledgeItemResponse> create(@Valid @RequestBody KnowledgeRequest request) {
        return ApiResponse.success(knowledgeService.create(request, currentUserId()));
    }

    // PUT /api/assistant/learning/knowledge/{id}  (thân như POST, thêm updatedAt của bản đã đọc)
    @PutMapping("/knowledge/{id}")
    public ApiResponse<KnowledgeItemResponse> update(@PathVariable String id, @Valid @RequestBody KnowledgeRequest request) {
        return ApiResponse.success(knowledgeService.update(idOf(id), request));
    }

    // POST /api/assistant/learning/knowledge/{id}/approve  { "updatedAt": "<chuỗi y nguyên của bản đã đọc>" }
    // Thân có thể vắng (required = false) để thiếu thân cũng là INVALID_INPUT như thiếu / sai updatedAt, không phải 400 không mã.
    @PostMapping("/knowledge/{id}/approve")
    public ApiResponse<KnowledgeItemResponse> approve(@PathVariable String id,
                                                      @RequestBody(required = false) KnowledgeVersionRequest request) {
        return ApiResponse.success(knowledgeService.approve(idOf(id), request == null ? null : request.updatedAt(),
                currentUserId()));
    }

    // POST /api/assistant/learning/knowledge/{id}/reject
    @PostMapping("/knowledge/{id}/reject")
    public ApiResponse<KnowledgeItemResponse> reject(@PathVariable String id) {
        return ApiResponse.success(knowledgeService.reject(idOf(id), currentUserId()));
    }

    // POST /api/assistant/learning/knowledge/{id}/retire
    @PostMapping("/knowledge/{id}/retire")
    public ApiResponse<KnowledgeItemResponse> retire(@PathVariable String id) {
        return ApiResponse.success(knowledgeService.retire(idOf(id), currentUserId()));
    }

    // POST /api/assistant/learning/drafts  { "days": 1..30 }
    // Lumo soạn nháp từ câu yếu của ngần ấy ngày gần nhất; lưu ở trạng thái DRAFT, không có mục nào tự duyệt. Thiếu thân cũng là
    // INVALID_INPUT (required = false), không phải 400 không mã.
    @PostMapping("/drafts")
    public ApiResponse<KnowledgeDraftsResponse> drafts(@RequestBody(required = false) KnowledgeDraftRequest request) {
        return ApiResponse.success(draftService.draft(request == null ? null : request.days(), currentUserId()));
    }

    // POST /api/assistant/learning/knowledge/{id}/try  { "question": "..." }
    // Hỏi thử Lumo khi có thêm mục này như thể đã duyệt; không lưu gì. Mục nháp hoặc đã duyệt mới hỏi thử được.
    @PostMapping("/knowledge/{id}/try")
    public ApiResponse<KnowledgeTryResponse> tryOut(@PathVariable String id,
                                                    @Valid @RequestBody(required = false) KnowledgeTryRequest request) {
        return ApiResponse.success(tryService.tryOut(idOf(id), request == null ? null : request.question(),
                currentUserId()));
    }

    // GET /api/assistant/learning/eval-cases
    // Các mục đã duyệt có câu hỏi kiểm, để người phát triển chép vào bộ ca đánh giá; chỉ đọc.
    @GetMapping("/eval-cases")
    public ApiResponse<List<EvalCaseResponse>> evalCases() {
        return ApiResponse.success(knowledgeService.evalCases());
    }

    private long currentUserId() {
        return currentUserService.getCurrentUser().getId();
    }

    /** Thiếu hoặc trống là mọi trạng thái; tên lạ là {@code INVALID_INPUT}. */
    private static KnowledgeStatus statusOf(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return KnowledgeStatus.valueOf(status.strip());
        } catch (IllegalArgumentException unknown) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
    }

    /** Mã không phải số thì không thể có mục nào: như không có (404), không phải lỗi định dạng. */
    private static long idOf(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException notANumber) {
            throw new AppException(ErrorCode.RESOURCE_NOT_FOUND);
        }
    }
}
