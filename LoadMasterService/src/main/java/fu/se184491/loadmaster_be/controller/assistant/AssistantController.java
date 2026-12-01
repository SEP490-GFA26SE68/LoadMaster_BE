package fu.se184491.loadmaster_be.controller.assistant;

import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.request.assistant.AssistantFeedbackRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.AssistantMessageRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.CardOutcomeRequest;
import fu.se184491.loadmaster_be.dto.request.assistant.RequirementDraftRequest;
import fu.se184491.loadmaster_be.dto.response.assistant.AssistantBriefingResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.AssistantConversationResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.AssistantRouteStatsResponse;
import fu.se184491.loadmaster_be.dto.response.assistant.RequirementDraftResponse;
import fu.se184491.loadmaster_be.service.assistant.AssistantCallerResolver;
import fu.se184491.loadmaster_be.service.assistant.AssistantService;
import fu.se184491.loadmaster_be.service.assistant.briefing.BriefingService;
import fu.se184491.loadmaster_be.service.assistant.extract.RequirementDraftService;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantAskCommand;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantReply;
import fu.se184491.loadmaster_be.service.assistant.model.PageContext;
import fu.se184491.loadmaster_be.service.assistant.model.ViewerContext;
import fu.se184491.loadmaster_be.service.assistant.stats.RouteStatsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.HashSet;

/**
 * Trợ lý trong ứng dụng, mọi vai trò đã đăng nhập. Người hỏi luôn đọc từ token; công ty bị khoá gói thì bộ lọc chặn
 * trước khi tới đây.
 *
 * <p>POST /api/assistant/messages · GET /api/assistant/conversations/{id}
 * · POST /api/assistant/conversations/{id}/cards/{cardId}/outcome · POST /api/assistant/feedback
 * · POST /api/assistant/requirement-draft
 * · GET /api/assistant/briefing · GET /api/assistant/route-stats
 */
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
public class AssistantController {

    private final AssistantService assistantService;
    private final AssistantCallerResolver callerResolver;
    private final RequirementDraftService requirementDraftService;
    private final BriefingService briefingService;
    private final RouteStatsService routeStatsService;

    // POST /api/assistant/messages
    @PostMapping("/messages")
    public ApiResponse<AssistantReply> ask(@Valid @RequestBody AssistantMessageRequest request) {
        AssistantMessageRequest.Page page = request.page();
        AssistantMessageRequest.Viewer viewer = request.viewer();
        AssistantAskCommand command = new AssistantAskCommand(request.conversationId(), request.message(),
                request.locale(),
                page == null ? null : new PageContext(page.path(), page.title()),
                viewer == null ? null : new ViewerContext(viewer.tripCode(),
                        viewer.loadPlanId() == null ? null : String.valueOf(viewer.loadPlanId()),
                        viewer.selectedPackageCode()),
                callerResolver.current(), null, null, AssistantChannel.APP,
                request.supports() == null ? null : new HashSet<>(request.supports()));
        return ApiResponse.success(assistantService.ask(command));
    }

    // GET /api/assistant/conversations/{id}
    @GetMapping("/conversations/{id}")
    public ApiResponse<AssistantConversationResponse> conversation(@PathVariable String id) {
        return ApiResponse.success(assistantService.conversation(id, callerResolver.current()));
    }

    // POST /api/assistant/conversations/{conversationId}/cards/{cardId}/outcome
    // Ứng dụng báo kết cục của thẻ sau khi người dùng bấm. Chỉ chủ hội thoại, và chỉ thẻ gần nhất; còn lại 404.
    @PostMapping("/conversations/{conversationId}/cards/{cardId}/outcome")
    public ApiResponse<Void> cardOutcome(@PathVariable String conversationId, @PathVariable String cardId,
                                         @Valid @RequestBody CardOutcomeRequest request) {
        assistantService.recordCardOutcome(conversationId, cardId, request, callerResolver.current());
        return ApiResponse.success((Void) null);
    }

    // POST /api/assistant/feedback
    // Người dùng chấm một câu trả lời của chính mình (UP / DOWN kèm lý do); chấm lại thì ghi đè. Chưa chạy V63 thì 503.
    @PostMapping("/feedback")
    public ApiResponse<Void> feedback(@Valid @RequestBody AssistantFeedbackRequest request) {
        assistantService.recordFeedback(callerResolver.current(), request);
        return ApiResponse.success((Void) null);
    }

    // POST /api/assistant/requirement-draft
    // Chỉ người lập yêu cầu giao (điều phối viên); đọc nội dung dán vào thành bản nháp, không tạo bản ghi nào.
    @PostMapping("/requirement-draft")
    @PreAuthorize("hasAuthority('DELIVERY_DEMAND_MANAGE')")
    public ApiResponse<RequirementDraftResponse> requirementDraft(@Valid @RequestBody RequirementDraftRequest request) {
        return ApiResponse.success(requirementDraftService.draft(request.text(), callerResolver.current()).data());
    }

    // GET /api/assistant/briefing
    @GetMapping("/briefing")
    @PreAuthorize("hasAnyRole('DISPATCHER', 'MANAGER')")
    public ApiResponse<AssistantBriefingResponse> briefing(@RequestParam(required = false) String locale) {
        return ApiResponse.success(briefingService.briefing(callerResolver.current(), locale));
    }

    // GET /api/assistant/route-stats?from=&to=
    // Bộ đếm xu hướng của trợ lý trang công khai, cho hai vai trò nền tảng. Mặc định 30 ngày tới hôm nay; tối đa 90 ngày.
    @GetMapping("/route-stats")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN', 'SYSTEM_MANAGER')")
    public ApiResponse<AssistantRouteStatsResponse> routeStats(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate end = to != null ? to : routeStatsService.today();
        LocalDate start = from != null ? from : end.minusDays(29);
        return ApiResponse.success(routeStatsService.stats(start, end));
    }
}
