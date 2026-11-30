package fu.se184491.loadmaster_be.controller.assistant;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.service.assistant.prompt.AssistantPromptBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DB chưa chạy V63 (cùng DB với {@link AssistantLearningUnavailableControllerTest}, nên dùng chung ngữ cảnh Spring): mọi
 * endpoint của màn học trả {@code ASSISTANT_LEARNING_UNAVAILABLE} (503) chứ không phải 500, còn prompt của trợ lý vẫn y như cũ.
 */
@TestPropertySource(properties =
        "spring.datasource.url=jdbc:h2:mem:assistant-learning-missing;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class AssistantKnowledgeUnavailableControllerTest extends AssistantWebTestBase {

    private static final String BASE = "/api/assistant/learning";
    private static final String BODY = "{\"audience\":\"PUBLIC\",\"title\":\"Hotline\",\"body\":\"Gọi số trên trang Liên hệ.\"}";

    @Autowired private AssistantPromptBuilder promptBuilder;

    @BeforeEach
    void signIn() {
        signInAs(User.builder().id(31L).email("hotro@loadmaster.vn").status(UserStatus.ACTIVE)
                .userRoleType(UserRole.SYSTEM_SUPPORTER).build());
        companyPlan(SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor support() {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_SYSTEM_SUPPORTER"));
    }

    @Test
    void everyLearningEndpointAnswersServiceUnavailableNotAServerError() throws Exception {
        var unavailable = jsonPath("$.code").value("ASSISTANT_LEARNING_UNAVAILABLE");

        mockMvc.perform(get(BASE + "/signals").with(support())).andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        // 503 đứng trước việc kiểm cửa sổ ngày, như mọi endpoint còn lại
        for (String days : new String[] {"0", "-1", "91", "abc"}) {
            mockMvc.perform(get(BASE + "/signals").param("days", days).with(support()))
                    .andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        }
        mockMvc.perform(get(BASE + "/knowledge").with(support())).andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        mockMvc.perform(post(BASE + "/knowledge").with(support()).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        mockMvc.perform(put(BASE + "/knowledge/1").with(support()).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        for (String action : new String[] {"approve", "reject", "retire"}) {
            mockMvc.perform(post(BASE + "/knowledge/1/" + action).with(support()))
                    .andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        }
        // 503 đứng trước việc kiểm số ngày và câu hỏi, kể cả khi thiếu thân
        for (String content : new String[] {"{\"days\":7}", "{\"days\":0}", "{}"}) {
            mockMvc.perform(post(BASE + "/drafts").with(support()).contentType(MediaType.APPLICATION_JSON).content(content))
                    .andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        }
        for (String content : new String[] {"{\"question\":\"Hỏi?\"}", "{}"}) {
            mockMvc.perform(post(BASE + "/knowledge/1/try").with(support()).contentType(MediaType.APPLICATION_JSON)
                            .content(content))
                    .andExpect(status().isServiceUnavailable()).andExpect(unavailable);
        }
        mockMvc.perform(get(BASE + "/eval-cases").with(support())).andExpect(status().isServiceUnavailable()).andExpect(unavailable);
    }

    @Test
    void thePromptIsTheOldOneAndAskingStillWorks() throws Exception {
        signInAs(dispatcher(8L));

        mockMvc.perform(post("/api/assistant/messages").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Xin chào\",\"locale\":\"vi\"}"))
                .andExpect(status().isOk());

        String system = model.prompts().getLast().getInstructions().getFirst().getText();
        assertThat(system).isEqualTo(promptBuilder.systemText(AssistantChannel.APP)).doesNotContain("Kiến thức bổ sung");
    }
}
