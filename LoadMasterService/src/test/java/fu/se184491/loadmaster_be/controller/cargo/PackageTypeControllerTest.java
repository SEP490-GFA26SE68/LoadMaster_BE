package fu.se184491.loadmaster_be.controller.cargo;

import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.config.security.WebSecurityConfig;
import fu.se184491.loadmaster_be.dto.request.packagetype.PackageTypeRequest;
import fu.se184491.loadmaster_be.dto.response.packagetype.PackageTypeResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.cargo.PackageTypeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(PackageTypeController.class)
@Import(WebSecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
public class PackageTypeControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PackageTypeService packageTypeService;

    @MockitoBean
    private CurrentUserService currentUserService;

    @MockitoBean
    private JwtAuthenticationConverter jwtAuthenticationConverter;

    @MockitoBean
    private fu.se184491.loadmaster_be.config.security.RolePermissionMapping rolePermissionMapping;

    @MockitoBean
    private fu.se184491.loadmaster_be.config.security.RestAuthenticationEntryPoint authenticationEntryPoint;

    @MockitoBean
    private fu.se184491.loadmaster_be.config.security.RestAccessDeniedHandler accessDeniedHandler;

    private ObjectMapper objectMapper;
    private PackageTypeRequest request;
    private PackageTypeResponse response;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        // Controller lấy công ty từ người đang đăng nhập.
        when(currentUserService.getCurrentUser())
                .thenReturn(User.builder().id(7L).company(Company.builder().id(1L).build()).build());

        request = PackageTypeRequest.builder()
                .name("Thùng nhỏ")
                .length(400)
                .width(300)
                .height(300)
                .weightKg(BigDecimal.valueOf(12.50))
                .maxStackingWeightKg(BigDecimal.valueOf(50.00))
                .isFragile(false)
                .build();

        response = PackageTypeResponse.builder()
                .id(100L)
                .companyId(1L)
                .name("Thùng nhỏ")
                .length(400)
                .width(300)
                .height(300)
                .weightKg(BigDecimal.valueOf(12.50))
                .maxStackingWeightKg(BigDecimal.valueOf(50.00))
                .isFragile(false)
                .build();
    }

    @Test
    @DisplayName("POST /api/package-types should return 201 Created when request is valid")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void createPackageType_Success() throws Exception {
        when(packageTypeService.createPackageType(eq(1L), any(PackageTypeRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/package-types")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").value(100L))
                .andExpect(jsonPath("$.data.name").value("Thùng nhỏ"))
                .andExpect(jsonPath("$.data.length").value(400))
                .andExpect(jsonPath("$.data.width").value(300))
                .andExpect(jsonPath("$.data.height").value(300))
                .andExpect(jsonPath("$.data.weightKg").value(12.50))
                .andExpect(jsonPath("$.data.maxStackingWeightKg").value(50.00))
                .andExpect(jsonPath("$.data.isFragile").value(false));
    }

    @Test
    @DisplayName("POST /api/package-types should return 400 Bad Request when validation fails")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void createPackageType_ValidationError() throws Exception {
        PackageTypeRequest invalidRequest = PackageTypeRequest.builder()
                .name("") // blank name
                .length(-1) // negative length
                .width(0) // non-positive width
                .height(null) // null height
                .weightKg(BigDecimal.valueOf(-5)) // negative weight
                .maxStackingWeightKg(BigDecimal.valueOf(-1)) // negative max stack
                .build();

        mockMvc.perform(post("/api/package-types")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest());

        verify(packageTypeService, never()).createPackageType(any(), any());
    }

    @Test
    @DisplayName("σ âm hoặc ρ ngoài 0,5–1 bị từ chối 400 (spec ràng buộc vật lý 8.1)")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void createPackageType_rejectsBadPhysicsNumbers() throws Exception {
        for (PackageTypeRequest bad : new PackageTypeRequest[]{
                validRequestBuilder().topLoadCapacityKgM2(BigDecimal.valueOf(-1)).build(),
                validRequestBuilder().minSupportRatio(new BigDecimal("0.4")).build(),
                validRequestBuilder().minSupportRatio(new BigDecimal("1.1")).build()}) {
            mockMvc.perform(post("/api/package-types")
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(bad)))
                    .andExpect(status().isBadRequest());
        }
        verify(packageTypeService, never()).createPackageType(any(), any());
    }

    @Test
    @DisplayName("Tải trên tối đa để trống là không giới hạn: tạo được, không bắt buộc")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void createPackageType_acceptsMissingStackLimit() throws Exception {
        when(packageTypeService.createPackageType(eq(1L), any(PackageTypeRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/package-types")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Thùng\",\"length\":40,\"width\":30,\"height\":30,\"weightKg\":10}"))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("clearFields: chỉ nhận maxStackingWeightKg, và không kèm giá trị mới")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void updatePackageType_clearFieldsContract() throws Exception {
        when(packageTypeService.updatePackageType(eq(1L), eq(100L), any(PackageTypeRequest.class))).thenReturn(response);

        updateWith(validRequestBuilder().maxStackingWeightKg(null).clearFields(List.of("maxStackingWeightKg")), 200);
        updateWith(validRequestBuilder().maxStackingWeightKg(null).clearFields(List.of()), 200);
        verify(packageTypeService, times(2)).updatePackageType(any(), any(), any());

        updateWith(validRequestBuilder().clearFields(List.of("maxStackingWeightKg")), 400);
        updateWith(validRequestBuilder().maxStackingWeightKg(null).clearFields(List.of("weightKg")), 400);
        updateWith(validRequestBuilder().maxStackingWeightKg(null)
                .clearFields(List.of("maxStackingWeightKg", "maxStackingWeightKg")), 400);
        verify(packageTypeService, times(2)).updatePackageType(any(), any(), any());
    }

    private void updateWith(PackageTypeRequest.PackageTypeRequestBuilder body, int expected) throws Exception {
        mockMvc.perform(put("/api/package-types/100")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body.build())))
                .andExpect(status().is(expected));
    }

    private static PackageTypeRequest.PackageTypeRequestBuilder validRequestBuilder() {
        return PackageTypeRequest.builder().name("Thùng").length(40).width(30).height(30)
                .weightKg(BigDecimal.TEN).maxStackingWeightKg(BigDecimal.valueOf(50));
    }

    @Test
    @DisplayName("PUT /api/package-types/{id} should return 200 OK when request is valid")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void updatePackageType_Success() throws Exception {
        when(packageTypeService.updatePackageType(eq(1L), eq(100L), any(PackageTypeRequest.class))).thenReturn(response);

        mockMvc.perform(put("/api/package-types/100")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(100L))
                .andExpect(jsonPath("$.data.name").value("Thùng nhỏ"));
    }

    @Test
    @DisplayName("GET /api/package-types/{id} should return 200 OK")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void getPackageTypeById_Success() throws Exception {
        when(packageTypeService.getPackageTypeById(1L, 100L)).thenReturn(response);

        mockMvc.perform(get("/api/package-types/100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(100L))
                .andExpect(jsonPath("$.data.name").value("Thùng nhỏ"));
    }

    @Test
    @DisplayName("GET /api/package-types should return 200 OK with Page")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void getAllPackageTypes_Success() throws Exception {
        Page<PackageTypeResponse> page = new PageImpl<>(Collections.singletonList(response));
        when(packageTypeService.searchPackageTypes(eq(1L), isNull(), any(Pageable.class))).thenReturn(page);

        mockMvc.perform(get("/api/package-types"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(100L))
                .andExpect(jsonPath("$.data[0].name").value("Thùng nhỏ"));
    }

    @Test
    @DisplayName("DELETE /api/package-types/{id} should return 200 OK")
    @WithMockUser(authorities = "PACKAGE_TYPE_MANAGE")
    void deletePackageType_Success() throws Exception {
        doNothing().when(packageTypeService).deletePackageType(1L, 100L);

        mockMvc.perform(delete("/api/package-types/100")
                        .with(csrf()))
                .andExpect(status().isOk());

        verify(packageTypeService).deletePackageType(1L, 100L);
    }

    @Test
    @DisplayName("GET /api/package-types/{id}: điều phối viên và quản lý đọc được như danh sách")
    @WithMockUser(roles = "DISPATCHER")
    void getPackageTypeById_asDispatcher_isAllowed() throws Exception {
        when(packageTypeService.getPackageTypeById(1L, 100L)).thenReturn(response);

        mockMvc.perform(get("/api/package-types/100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(100L));
    }

    @Test
    @DisplayName("GET /api/package-types/{id}: quản lý công ty đọc được")
    @WithMockUser(roles = "MANAGER")
    void getPackageTypeById_asManager_isAllowed() throws Exception {
        when(packageTypeService.getPackageTypeById(1L, 100L)).thenReturn(response);

        mockMvc.perform(get("/api/package-types/100"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("GET /api/package-types/{id}: tài xế không đọc được")
    @WithMockUser(roles = "DRIVER")
    void getPackageTypeById_asDriver_isForbidden() throws Exception {
        mockMvc.perform(get("/api/package-types/100"))
                .andExpect(status().isForbidden());
    }
}
