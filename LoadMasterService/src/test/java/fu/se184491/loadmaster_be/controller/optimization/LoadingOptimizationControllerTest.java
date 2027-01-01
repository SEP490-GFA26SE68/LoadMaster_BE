package fu.se184491.loadmaster_be.controller.optimization;

import fu.se184491.loadmaster_be.config.security.RestAccessDeniedHandler;
import fu.se184491.loadmaster_be.config.security.RestAuthenticationEntryPoint;
import fu.se184491.loadmaster_be.config.security.RolePermissionMapping;
import fu.se184491.loadmaster_be.config.security.WebSecurityConfig;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobLayoutResponse;
import fu.se184491.loadmaster_be.dto.response.optimization.OptimizationJobStatusResponse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import fu.se184491.loadmaster_be.service.optimization.LoadingOptimizationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LoadingOptimizationController.class)
@Import({WebSecurityConfig.class, fu.se184491.loadmaster_be.service.optimization.OptimizationAccess.class})
@AutoConfigureMockMvc(addFilters = false)
class LoadingOptimizationControllerTest {

    @MockitoBean private fu.se184491.loadmaster_be.service.optimization.OptimizationSubmissionService submission;
    @MockitoBean private fu.se184491.loadmaster_be.helpers.CurrentUserService principal;
    @MockitoBean private fu.se184491.loadmaster_be.repository.optimization.OptimizationJobRepository jobs;
    @MockitoBean private fu.se184491.loadmaster_be.repository.trip.TripRepository trips;
    @MockitoBean private fu.se184491.loadmaster_be.repository.optimization.PackagePlacementRepository placements;
    @MockitoBean private fu.se184491.loadmaster_be.repository.account.UserRepository users;

    @org.junit.jupiter.api.BeforeEach
    void tenantFixture() {
        var company = new fu.se184491.loadmaster_be.entity.company.Company(); company.setId(10L);
        var trip = new fu.se184491.loadmaster_be.entity.trip.Trip(); trip.setId(10L); trip.setCompany(company);
        var job = new fu.se184491.loadmaster_be.entity.optimization.OptimizationJob(); job.setTrip(trip); job.setJobUuid(JOB);
        when(principal.getCurrentCompanyId()).thenReturn(10L);
        when(jobs.findByJobUuid(JOB)).thenReturn(java.util.Optional.of(job));
    }

    private static final String JOB = "0f8c2b9e-1111-4222-8333-944455556666";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private LoadingOptimizationService loadingOptimizationService;

    @MockitoBean
    private LoadPlanQueryService loadPlanQueryService;

    @MockitoBean
    private JwtAuthenticationConverter jwtAuthenticationConverter;

    @MockitoBean
    private RolePermissionMapping rolePermissionMapping;

    @MockitoBean
    private RestAuthenticationEntryPoint authenticationEntryPoint;

    @MockitoBean
    private RestAccessDeniedHandler accessDeniedHandler;

    @Test
    @DisplayName("GET /api/trips/optimization-jobs/{jobId}: phong bì ApiResponse, trường camelCase")
    @WithMockUser(roles = "DISPATCHER")
    void jobStatusIsAnEnvelopeInCamelCase() throws Exception {
        when(loadingOptimizationService.getJobStatus(JOB)).thenReturn(OptimizationJobStatusResponse.builder()
                .id(42L)
                .jobId(JOB)
                .tripId(10L)
                .objective("MAX_VOLUME")
                .timeLimitSec(60)
                .status("PARTIAL")
                .computationMs(812L)
                .createdAt(Instant.parse("2026-11-05T03:15:00Z"))
                .packedPlanCount(3)
                .build());

        mockMvc.perform(get("/api/trips/optimization-jobs/" + JOB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(42))
                .andExpect(jsonPath("$.data.jobId").value(JOB))
                .andExpect(jsonPath("$.data.tripId").value(10))
                .andExpect(jsonPath("$.data.objective").value("MAX_VOLUME"))
                .andExpect(jsonPath("$.data.timeLimitSec").value(60))
                .andExpect(jsonPath("$.data.status").value("PARTIAL"))
                .andExpect(jsonPath("$.data.computationMs").value(812))
                .andExpect(jsonPath("$.data.createdAt").value("2026-11-05T03:15:00Z"))
                .andExpect(jsonPath("$.data.packedPlanCount").value(3))
                .andExpect(jsonPath("$.data.job_uuid").doesNotExist())
                .andExpect(jsonPath("$.data.time_limit_sec").doesNotExist());
    }

    @Test
    @DisplayName("GET job: trường rerun (job do Chạy lại tối ưu tạo) có mặt, mặc định false")
    @WithMockUser(roles = "DISPATCHER")
    void jobStatusCarriesRerunFlag() throws Exception {
        when(loadingOptimizationService.getJobStatus(JOB)).thenReturn(OptimizationJobStatusResponse.builder()
                .jobId(JOB).status("RUNNING").rerun(true).build());
        mockMvc.perform(get("/api/trips/optimization-jobs/" + JOB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rerun").value(true));

        when(loadingOptimizationService.getJobStatus(JOB)).thenReturn(OptimizationJobStatusResponse.builder()
                .jobId(JOB).status("RUNNING").build());
        mockMvc.perform(get("/api/trips/optimization-jobs/" + JOB))
                .andExpect(jsonPath("$.data.rerun").value(false));
    }

    @Test
    @DisplayName("GET job/best-layout: số thứ tự và bảy số nguyên mỗi kiện, giữ đúng thứ tự kiện")
    @WithMockUser(roles = "DISPATCHER")
    void bestLayoutIsSevenIntegersPerBox() throws Exception {
        when(loadPlanQueryService.getJobBestLayout(JOB)).thenReturn(new OptimizationJobLayoutResponse(1,
                List.of(List.of(0, 0, 0, 600, 470, 400, 4), List.of(0, 470, 0, 600, 470, 400, 3))));

        mockMvc.perform(get("/api/trips/optimization-jobs/" + JOB + "/best-layout"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "\"data\":{\"layoutSeq\":1,\"boxes\":[[0,0,0,600,470,400,4],[0,470,0,600,470,400,3]]}")));
    }

    @Test
    @DisplayName("GET job/best-layout: chưa có gói (hay công tắc tắt) là 200 không kèm data, không phải lỗi")
    @WithMockUser(roles = "DISPATCHER")
    void withoutALayoutTheAnswerHasNoData() throws Exception {
        when(loadPlanQueryService.getJobBestLayout(JOB)).thenReturn(null);

        mockMvc.perform(get("/api/trips/optimization-jobs/" + JOB + "/best-layout"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    private static fu.se184491.loadmaster_be.dto.ApiResponse<java.util.Map<String, String>> reserved(String jobId) {
        return fu.se184491.loadmaster_be.dto.ApiResponse.success("Optimization action reserved",
                java.util.Map.of("job_id", jobId, "dispatch_status", "ACCEPTED"));
    }

    @Test
    @DisplayName("POST optimize-loading {rerun:true}: đi lối chạy lại, phản hồi rerun=true")
    @WithMockUser(roles = "DISPATCHER")
    void rerunBodyUsesRerunAdmission() throws Exception {
        when(submission.submitRerun(10L, "k-1")).thenReturn(reserved(JOB));
        mockMvc.perform(post("/api/trips/10/optimize-loading").header("Idempotency-Key", "k-1")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"rerun\":true}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.jobId").value(JOB))
                .andExpect(jsonPath("$.data.rerun").value(true));
        verify(submission, never()).submitInitial(anyLong(), anyString());
    }

    @Test
    @DisplayName("POST optimize-loading không thân hay rerun:false: lần chạy thường")
    @WithMockUser(roles = "DISPATCHER")
    void withoutRerunUsesInitialAdmission() throws Exception {
        when(submission.submitInitial(10L, "k-2")).thenReturn(reserved(JOB));
        mockMvc.perform(post("/api/trips/10/optimize-loading").header("Idempotency-Key", "k-2")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"rerun\":false}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.rerun").value(false));
        mockMvc.perform(post("/api/trips/10/optimize-loading").header("Idempotency-Key", "k-2"))
                .andExpect(status().isAccepted());
        verify(submission, never()).submitRerun(anyLong(), anyString());
    }

    @Test
    @DisplayName("POST optimize-loading có cả rerun và keepPinsFromPlanId: 400 INVALID_INPUT, không tạo job")
    @WithMockUser(roles = "DISPATCHER")
    void rerunWithPinsIsRejected() throws Exception {
        mockMvc.perform(post("/api/trips/10/optimize-loading").header("Idempotency-Key", "k-3")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"rerun\":true,\"keepPinsFromPlanId\":5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        verifyNoInteractions(submission);
    }

    @Test
    @DisplayName("Chạy lại khi chưa có lần chạy thành công: 409 OPTIMIZATION_RERUN_NOT_AVAILABLE")
    @WithMockUser(roles = "DISPATCHER")
    void rerunNotAvailableIsConflict() throws Exception {
        when(submission.submitRerun(10L, "k-4"))
                .thenThrow(new AppException(ErrorCode.OPTIMIZATION_RERUN_NOT_AVAILABLE));
        mockMvc.perform(post("/api/trips/10/optimize-loading").header("Idempotency-Key", "k-4")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"rerun\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OPTIMIZATION_RERUN_NOT_AVAILABLE"));
    }

    @Test
    @DisplayName("Job của công ty khác: 404 có mã OPTIMIZATION_JOB_NOT_FOUND")
    @WithMockUser(roles = "MANAGER")
    void jobOfAnotherCompanyIsNotFoundWithCode() throws Exception {
        when(loadingOptimizationService.getJobStatus(JOB))
                .thenThrow(new AppException(ErrorCode.OPTIMIZATION_JOB_NOT_FOUND));

        mockMvc.perform(get("/api/trips/optimization-jobs/" + JOB))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("OPTIMIZATION_JOB_NOT_FOUND"));
    }
}
