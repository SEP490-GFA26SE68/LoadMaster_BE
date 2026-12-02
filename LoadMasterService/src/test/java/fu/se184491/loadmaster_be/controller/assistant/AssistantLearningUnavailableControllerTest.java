package fu.se184491.loadmaster_be.controller.assistant;

import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.repository.assistant.AssistantConversationRepository;
import fu.se184491.loadmaster_be.service.assistant.memory.CardState;
import fu.se184491.loadmaster_be.service.assistant.memory.ConversationMemory;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DB chưa chạy V63 (không có bảng học nào): mọi endpoint cũ của trợ lý vẫn chạy như trước, lượt hỏng vẫn báo lỗi cũ,
 * và hai endpoint đánh giá mới trả {@code ASSISTANT_LEARNING_UNAVAILABLE} (503), không phải 500.
 */
@TestPropertySource(properties =
        "spring.datasource.url=jdbc:h2:mem:assistant-learning-missing;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class AssistantLearningUnavailableControllerTest extends AssistantWebTestBase {

    private static final String GUEST_KEY = "guest-key_0123456789";
    private static final String CARD = "k_AAAAAAAAAAAAAAAAAAAAAA";

    @Autowired private ConversationMemory memory;
    @Autowired private AssistantConversationRepository conversations;

    @BeforeEach
    void signIn() {
        signInAs(dispatcher(8L));
        companyPlan(SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
    }

    private MvcResult ask() throws Exception {
        return mockMvc.perform(post("/api/assistant/messages").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Xin chào\",\"locale\":\"vi\"}"))
                .andExpect(status().isOk()).andReturn();
    }

    @Test
    void theTwoFeedbackEndpointsAnswerLearningUnavailableAndAskingStillWorks() throws Exception {
        MvcResult app = ask();
        MvcResult guest = mockMvc.perform(post("/api/assistant/public/messages").with(from("203.0.113.60"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Xin chào\",\"locale\":\"vi\",\"guestKey\":\"" + GUEST_KEY + "\"}"))
                .andExpect(status().isOk()).andReturn();
        assertThat(AssistantWebTestBase.<String>read(app, "$.data.replyId")).isNotBlank();

        mockMvc.perform(post("/api/assistant/feedback").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + AssistantWebTestBase.<String>read(app, "$.data.conversationId")
                                + "\",\"replyId\":\"" + AssistantWebTestBase.<String>read(app, "$.data.replyId")
                                + "\",\"rating\":\"UP\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("ASSISTANT_LEARNING_UNAVAILABLE"));
        mockMvc.perform(post("/api/assistant/public/feedback").with(from("203.0.113.60"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + AssistantWebTestBase.<String>read(guest, "$.data.conversationId")
                                + "\",\"guestKey\":\"" + GUEST_KEY + "\",\"replyId\":\""
                                + AssistantWebTestBase.<String>read(guest, "$.data.replyId") + "\",\"rating\":\"DOWN\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ASSISTANT_LEARNING_UNAVAILABLE"));
    }

    @Test
    void aFailedTurnStillAnswersTheOldErrorAndTheOutcomeEndpointStillWorks() throws Exception {
        model.fail(new RuntimeException("mô hình hỏng"));
        mockMvc.perform(post("/api/assistant/messages").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Xin chào\",\"locale\":\"vi\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ASSISTANT_UNAVAILABLE"));

        String conversationId = AssistantWebTestBase.<String>read(ask(), "$.data.conversationId");
        memory.remember(conversations.findByPublicId(conversationId).orElseThrow().getId(),
                new CardState(CARD, ActionProposal.ASSIGN_REQUIREMENTS, "TRIP-1A2B3C4D5E6F",
                        List.of(new CardState.CardItem("R1", 90417L, "Siêu thị A", "Biên Hoà")),
                        CardState.OPEN, null, List.of(), Instant.now(), null));

        mockMvc.perform(post("/api/assistant/conversations/" + conversationId + "/cards/" + CARD + "/outcome")
                        .with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DONE\",\"okCount\":1}"))
                .andExpect(status().isOk());
    }
}
