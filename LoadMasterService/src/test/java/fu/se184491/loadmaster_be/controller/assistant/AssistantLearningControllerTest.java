package fu.se184491.loadmaster_be.controller.assistant;

import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.service.assistant.learning.ApprovedKnowledge;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore;
import fu.se184491.loadmaster_be.service.assistant.support.AssistantSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Màn học của trợ lý qua chuỗi bảo mật thật (JWT, {@code @PreAuthorize}) với bảng của V63 có sẵn trên H2: quyền, tín hiệu,
 * vòng đời mục kiến thức, và việc mục đã duyệt đi vào prompt của đúng kênh ngay lúc duyệt.
 */
@TestPropertySource(properties =
        "spring.datasource.url=jdbc:h2:mem:assistant-learning-web;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class AssistantLearningControllerTest extends AssistantWebTestBase {

    private static final String BASE = "/api/assistant/learning";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long SUPPORTER_ID = 31L;

    @Autowired private DataSource dataSource;
    @Autowired private LearningStore learning;
    @Autowired private ApprovedKnowledge approvedKnowledge;
    @Autowired private AssistantProperties assistantProperties;

    private JdbcTemplate jdbc;

    @BeforeEach
    void createTheTablesAndSignInAsSupport() {
        AssistantSchema.runV63(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        for (String table : List.of("assistant_feedback", "assistant_cards", "assistant_turn_failures",
                "assistant_knowledge")) {
            jdbc.execute("delete from " + table);
        }
        approvedKnowledge.invalidate();
        signInAs(supporter());
        companyPlan(SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
    }

    private static User supporter() {
        return User.builder().id(SUPPORTER_ID).email("hotro@loadmaster.vn").status(UserStatus.ACTIVE)
                .userRoleType(UserRole.SYSTEM_SUPPORTER).build();
    }

    private static RequestPostProcessor role(String role) {
        return jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static String json(String audience, String title, String body) throws Exception {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("audience", audience);
        map.put("title", title);
        map.put("body", body);
        return JSON.writeValueAsString(map);
    }

    private ResultActions create(String audience, String title, String body) throws Exception {
        return mockMvc.perform(post(BASE + "/knowledge").with(role("SYSTEM_SUPPORTER"))
                .contentType(MediaType.APPLICATION_JSON).content(json(audience, title, body)));
    }

    private long created(String audience, String title, String body) throws Exception {
        MvcResult result = create(audience, title, body).andExpect(status().isOk()).andReturn();
        return ((Number) AssistantWebTestBase.<Integer>read(result, "$.data.id")).longValue();
    }

    private ResultActions act(long id, String action, String role) throws Exception {
        return mockMvc.perform(post(BASE + "/knowledge/" + id + "/" + action).with(role(role)));
    }

    private long approvedItem(String audience, String title, String body) throws Exception {
        long id = created(audience, title, body);
        act(id, "approve", "SYSTEM_SUPPORTER").andExpect(status().isOk());
        return id;
    }

    // ---- Quyền ----

    @Test
    void everyEndpointNeedsAToken() throws Exception {
        mockMvc.perform(get(BASE + "/signals")).andExpect(status().isUnauthorized());
        mockMvc.perform(get(BASE + "/knowledge")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(BASE + "/knowledge").contentType(MediaType.APPLICATION_JSON).content(json("PUBLIC", "a", "b")))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put(BASE + "/knowledge/1").contentType(MediaType.APPLICATION_JSON).content(json("PUBLIC", "a", "b")))
                .andExpect(status().isUnauthorized());
        for (String action : new String[] {"approve", "reject", "retire"}) {
            mockMvc.perform(post(BASE + "/knowledge/1/" + action)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void onlySupportAndAdminOfThePlatformGetIn() throws Exception {
        for (String other : new String[] {"DISPATCHER", "MANAGER", "ADMIN", "DRIVER", "WAREHOUSE_WORKER", "SYSTEM_MANAGER"}) {
            mockMvc.perform(get(BASE + "/signals").with(role(other))).andExpect(status().isForbidden());
            mockMvc.perform(get(BASE + "/knowledge").with(role(other))).andExpect(status().isForbidden());
            mockMvc.perform(post(BASE + "/knowledge").with(role(other)).contentType(MediaType.APPLICATION_JSON)
                    .content(json("PUBLIC", "a", "b"))).andExpect(status().isForbidden());
            mockMvc.perform(post(BASE + "/knowledge/1/approve").with(role(other))).andExpect(status().isForbidden());
        }
        for (String allowed : new String[] {"SYSTEM_SUPPORTER", "SYSTEM_ADMIN"}) {
            mockMvc.perform(get(BASE + "/signals").with(role(allowed))).andExpect(status().isOk());
            mockMvc.perform(get(BASE + "/knowledge").with(role(allowed))).andExpect(status().isOk());
        }
        assertThat(jdbc.queryForObject("select count(*) from assistant_knowledge", Integer.class)).isZero();
    }

    // ---- Tín hiệu ----

    @Test
    void signalsDefaultToFourteenDaysAndRejectABadWindow() throws Exception {
        mockMvc.perform(get(BASE + "/signals").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.days").value(14));
        mockMvc.perform(get(BASE + "/signals").param("days", "90").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.days").value(90));

        for (String bad : new String[] {"0", "91", "-3", "abc", "1.5"}) {
            mockMvc.perform(get(BASE + "/signals").param("days", bad).with(role("SYSTEM_SUPPORTER")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    @Test
    void signalsCarryMaskedWeakQuestionsAndNoIdentity() throws Exception {
        learning.failure(new LearningStore.TurnFailure(4242L, 8888L, 7777L, AssistantChannel.APP,
                "Gọi 0912 345 678 hoặc mail an@lb.vn giúp", "ASSISTANT_UNAVAILABLE", 12, 0, Instant.now().minusSeconds(60)));

        MvcResult result = mockMvc.perform(get(BASE + "/signals").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.failures").value(1))
                .andExpect(jsonPath("$.data.turns").value(1))
                .andExpect(jsonPath("$.data.weak.length()").value(1))
                .andExpect(jsonPath("$.data.weak[0].question").value("Gọi <sdt> hoặc mail <email> giúp"))
                .andExpect(jsonPath("$.data.weak[0].kind").value("FAILURE"))
                .andExpect(jsonPath("$.data.weak[0].channel").value("APP"))
                .andExpect(jsonPath("$.data.weak[0].at").value(matchesPattern("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z")))
                .andReturn();

        Map<String, Object> data = AssistantWebTestBase.read(result, "$.data");
        assertThat(data.keySet()).containsExactlyInAnyOrder("days", "turns", "up", "down", "failures", "handoffs",
                "cardsConfirmed", "cardsDismissed", "weak");
        Map<String, Object> weak = AssistantWebTestBase.read(result, "$.data.weak[0]");
        assertThat(weak).containsKeys("reply", "reason").containsEntry("reply", null).containsEntry("reason", null);
        assertThat(weak.keySet()).containsExactlyInAnyOrder("question", "reply", "kind", "reason", "at", "channel");
        assertThat(body(result)).doesNotContain("8888").doesNotContain("7777").doesNotContain("4242");
    }

    // ---- Vòng đời mục kiến thức ----

    @Test
    void anItemGoesDraftApprovedRetiredAndEditingBringsItBackToDraft() throws Exception {
        MvcResult made = create("PUBLIC", "  ## Giờ làm việc ", "8 giờ đến 17 giờ\nThứ Hai đến thứ Sáu")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.audience").value("PUBLIC"))
                .andExpect(jsonPath("$.data.title").value("Giờ làm việc"))
                .andExpect(jsonPath("$.data.body").value("8 giờ đến 17 giờ Thứ Hai đến thứ Sáu"))
                .andExpect(jsonPath("$.data.sourceCount").value(0))
                .andExpect(jsonPath("$.data.createdAt").value(matchesPattern("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z")))
                .andExpect(jsonPath("$.data.decidedAt").doesNotExist())
                .andReturn();
        Map<String, Object> item = AssistantWebTestBase.read(made, "$.data");
        assertThat(item.keySet()).containsExactlyInAnyOrder("id", "status", "audience", "title", "body", "evalQuestion",
                "evalExpect", "sourceCount", "createdAt", "decidedAt", "updatedAt");
        assertThat(item).containsEntry("evalQuestion", null).containsEntry("decidedAt", null);
        long id = ((Number) item.get("id")).longValue();
        assertThat(jdbc.queryForObject("select created_by from assistant_knowledge where id = ?", Long.class, id))
                .isEqualTo(SUPPORTER_ID);

        act(id, "approve", "SYSTEM_ADMIN").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.decidedAt").value(matchesPattern("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z")));
        assertThat(jdbc.queryForObject("select decided_by from assistant_knowledge where id = ?", Long.class, id))
                .isEqualTo(SUPPORTER_ID);

        mockMvc.perform(put(BASE + "/knowledge/" + id).with(role("SYSTEM_SUPPORTER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"audience\":\"APP\",\"title\":\"Giờ mở cửa\",\"body\":\"Từ 7 giờ\","
                                + "\"evalQuestion\":\"Mấy giờ mở cửa?\",\"evalExpect\":\"7 giờ\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.audience").value("APP"))
                .andExpect(jsonPath("$.data.evalQuestion").value("Mấy giờ mở cửa?"))
                .andExpect(jsonPath("$.data.decidedAt").doesNotExist());

        act(id, "approve", "SYSTEM_SUPPORTER").andExpect(status().isOk());
        act(id, "retire", "SYSTEM_SUPPORTER").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RETIRED"));
        long other = created("APP", "Bị bỏ", "Nội dung");
        act(other, "reject", "SYSTEM_SUPPORTER").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
    }

    @Test
    void listFiltersByStatusAndRejectsAnUnknownOne() throws Exception {
        long draft = created("PUBLIC", "Nháp", "Nội dung");
        long approved = approvedItem("APP", "Đã duyệt", "Nội dung");

        mockMvc.perform(get(BASE + "/knowledge").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        mockMvc.perform(get(BASE + "/knowledge").param("status", "DRAFT").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(draft));
        mockMvc.perform(get(BASE + "/knowledge").param("status", "APPROVED").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(approved));
        mockMvc.perform(get(BASE + "/knowledge").param("status", "DELETED").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void wrongStatusIsAConflictAndAMissingItemIsNotFound() throws Exception {
        long id = approvedItem("PUBLIC", "Đã duyệt", "Nội dung");

        act(id, "approve", "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));
        act(id, "reject", "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));
        long draft = created("PUBLIC", "Nháp", "Nội dung");
        act(draft, "retire", "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));

        for (String action : new String[] {"approve", "reject", "retire"}) {
            act(999_999L, action, "SYSTEM_SUPPORTER").andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        }
        mockMvc.perform(put(BASE + "/knowledge/999999").with(role("SYSTEM_SUPPORTER")).contentType(MediaType.APPLICATION_JSON)
                        .content(json("PUBLIC", "a", "b")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void theFortyFirstApprovedItemIsAConflict() throws Exception {
        for (int i = 0; i < 40; i++) {
            jdbc.update("insert into assistant_knowledge (status, audience, title, body, created_at, updated_at)"
                            + " values ('APPROVED', 'PUBLIC', ?, 'nội dung', ?, ?)", "Mục " + i,
                    OffsetDateTime.parse("2026-11-01T00:00:00Z"), OffsetDateTime.parse("2026-11-01T00:00:00Z"));
        }
        long extra = created("PUBLIC", "Mục thứ 41", "Nội dung");

        act(extra, "approve", "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_FULL"));
        long app = created("APP", "Mục của ứng dụng", "Nội dung");
        act(app, "approve", "SYSTEM_SUPPORTER").andExpect(status().isOk());
    }

    @Test
    void aBodyThatStillSaysAHumanMustWriteItCannotBeApproved() throws Exception {
        long id = created("PUBLIC", "Giá gói Pro", "CẦN NGƯỜI VIẾT: giá và số kiện mỗi tháng");

        act(id, "approve", "SYSTEM_SUPPORTER").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void invalidBodiesAreRejectedWithInvalidInput() throws Exception {
        String[] bad = {
                json("EVERYONE", "a", "b"), json(null, "a", "b"), json("PUBLIC", null, "b"), json("PUBLIC", "a", null),
                json("PUBLIC", "x".repeat(121), "b"), json("PUBLIC", "a", "y".repeat(601)), json("PUBLIC", " # ", "b"),
                json("PUBLIC", "a", " \n "),
                "{\"audience\":\"PUBLIC\",\"title\":\"a\",\"body\":\"b\",\"evalQuestion\":\"" + "q".repeat(501) + "\"}",
                "{\"audience\":\"PUBLIC\",\"title\":\"a\",\"body\":\"b\",\"evalExpect\":\"" + "e".repeat(501) + "\"}"};
        for (String body : bad) {
            mockMvc.perform(post(BASE + "/knowledge").with(role("SYSTEM_SUPPORTER")).contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(jdbc.queryForObject("select count(*) from assistant_knowledge", Integer.class)).isZero();
    }

    // ---- Vào prompt ----

    private String systemTextOfLastPrompt() {
        List<Message> sent = model.prompts().getLast().getInstructions();
        Message system = sent.getFirst();
        assertThat(system.getMessageType()).isEqualTo(MessageType.SYSTEM);
        return system.getText();
    }

    private void askInApp() throws Exception {
        signInAs(dispatcher(8L));
        mockMvc.perform(post("/api/assistant/messages").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Xin chào\",\"locale\":\"vi\"}"))
                .andExpect(status().isOk());
        signInAs(supporter());
    }

    private void askAsGuest(String ip) throws Exception {
        mockMvc.perform(post("/api/assistant/public/messages").with(from(ip)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Xin chào\",\"locale\":\"vi\",\"guestKey\":\"knowledge-guest-" + ip.replace('.', '_') + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void approvedKnowledgeReachesThePromptOfItsChannelAtOnceAndLeavesAtOnce() throws Exception {
        askInApp();
        assertThat(systemTextOfLastPrompt()).doesNotContain("Kiến thức bổ sung");

        long publicEntry = approvedItem("PUBLIC", "Hotline", "Gọi số trên trang Liên hệ.");
        long appEntry = approvedItem("APP", "Nhập kho", "Quét mã QR của kiện.");

        askInApp();
        assertThat(systemTextOfLastPrompt())
                .contains("# Kiến thức bổ sung (đã duyệt)", "- Hotline: Gọi số trên trang Liên hệ.",
                        "- Nhập kho: Quét mã QR của kiện.");
        askAsGuest("203.0.113.71");
        assertThat(systemTextOfLastPrompt()).contains("- Hotline: Gọi số trên trang Liên hệ.").doesNotContain("Nhập kho");

        act(publicEntry, "retire", "SYSTEM_SUPPORTER").andExpect(status().isOk());
        askAsGuest("203.0.113.72");
        assertThat(systemTextOfLastPrompt()).doesNotContain("Kiến thức bổ sung").doesNotContain("Hotline");
        askInApp();
        assertThat(systemTextOfLastPrompt()).contains("- Nhập kho: Quét mã QR của kiện.").doesNotContain("Hotline");

        // Sửa mục đã duyệt đưa nó về nháp: ra khỏi prompt ngay
        mockMvc.perform(put(BASE + "/knowledge/" + appEntry).with(role("SYSTEM_SUPPORTER"))
                .contentType(MediaType.APPLICATION_JSON).content(json("APP", "Nhập kho", "Nội dung mới"))).andExpect(status().isOk());
        askInApp();
        assertThat(systemTextOfLastPrompt()).doesNotContain("Kiến thức bổ sung");
    }
}
