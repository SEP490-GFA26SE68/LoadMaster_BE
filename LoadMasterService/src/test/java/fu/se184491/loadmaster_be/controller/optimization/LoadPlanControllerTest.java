package fu.se184491.loadmaster_be.controller.optimization;

import fu.se184491.loadmaster_be.config.security.RestAccessDeniedHandler;
import fu.se184491.loadmaster_be.config.security.RestAuthenticationEntryPoint;
import fu.se184491.loadmaster_be.config.security.RolePermissionMapping;
import fu.se184491.loadmaster_be.config.security.WebSecurityConfig;
import fu.se184491.loadmaster_be.dto.request.optimization.ApproveEditsRequest;
import fu.se184491.loadmaster_be.dto.response.optimization.LoadPlanDetailResponse;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanQueryService;
import fu.se184491.loadmaster_be.service.optimization.LoadPlanService;
import fu.se184491.loadmaster_be.service.optimization.manual.ManualPlanApprovalService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Duyệt bản chỉnh tay của Planner: endpoint từng rơi mất khi gộp nhánh dù service và web vẫn dùng. */
@WebMvcTest(LoadPlanController.class)
@Import(WebSecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
class LoadPlanControllerTest {

    private static final String BODY = """
            {"placements":[{"placementId":7,"posX":120.5,"posY":0,"posZ":40,"rotationType":1}],"pinnedPlacementIds":[7]}
            """;

    @Autowired private MockMvc mockMvc;
    @MockitoBean private LoadPlanService loadPlanService;
    @MockitoBean private LoadPlanQueryService loadPlanQueryService;
    @MockitoBean private ManualPlanApprovalService manualPlanApprovalService;
    @MockitoBean private JwtAuthenticationConverter jwtAuthenticationConverter;
    @MockitoBean private RolePermissionMapping rolePermissionMapping;
    @MockitoBean private RestAuthenticationEntryPoint authenticationEntryPoint;
    @MockitoBean private RestAccessDeniedHandler accessDeniedHandler;

    @Test
    @DisplayName("POST /api/load-plans/{id}/approve-edits: điều phối viên lưu bản chỉnh tay thành phương án đã duyệt")
    @WithMockUser(roles = "DISPATCHER")
    void dispatcherApprovesManualEdits() throws Exception {
        when(manualPlanApprovalService.approveEdits(eq(5L), any()))
                .thenReturn(LoadPlanDetailResponse.builder().id(9L).build());

        mockMvc.perform(post("/api/load-plans/5/approve-edits").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(9));

        ArgumentCaptor<ApproveEditsRequest> sent = ArgumentCaptor.forClass(ApproveEditsRequest.class);
        verify(manualPlanApprovalService).approveEdits(eq(5L), sent.capture());
        assertThat(sent.getValue().getPinnedPlacementIds()).containsExactly(7L);
        assertThat(sent.getValue().getPlacements()).singleElement().satisfies(edit -> {
            assertThat(edit.getPlacementId()).isEqualTo(7L);
            assertThat(edit.getPosX()).isEqualByComparingTo("120.5");
            assertThat(edit.getRotationType()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("POST /api/load-plans/{id}/approve-edits: quản lý công ty không duyệt được")
    @WithMockUser(roles = "MANAGER")
    void managerCannotApproveManualEdits() throws Exception {
        mockMvc.perform(post("/api/load-plans/5/approve-edits").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(manualPlanApprovalService);
    }
}
