package fu.se184491.loadmaster_be.controller.assistant;

import fu.se184491.loadmaster_be.config.assistant.AssistantProperties;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.learning.ApprovedKnowledge;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore;
import fu.se184491.loadmaster_be.service.assistant.learning.LearningStore.TurnFailure;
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
import java.text.Normalizer;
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
                "assistant_knowledge", "assistant_messages", "assistant_conversations")) {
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

    /** Thân PUT: cùng chữ như khi soạn, thêm {@code updatedAt} của bản người duyệt đã đọc. */
    private static String json(String audience, String title, String body, String updatedAt) throws Exception {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("audience", audience);
        map.put("title", title);
        map.put("body", body);
        map.put("updatedAt", updatedAt);
        return JSON.writeValueAsString(map);
    }

    private static String version(String updatedAt) {
        return "{\"updatedAt\":\"" + updatedAt + "\"}";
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

    /** Chuỗi {@code updatedAt} y nguyên mà màn danh sách đang cho người duyệt thấy cho mục này. */
    private String versionOf(long id) throws Exception {
        MvcResult result = mockMvc.perform(get(BASE + "/knowledge").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isOk()).andReturn();
        List<String> versions = AssistantWebTestBase.read(result, "$.data[?(@.id == " + id + ")].updatedAt");
        return versions.getFirst();
    }

    /** Duyệt đúng bản người duyệt đang thấy (đọc từ danh sách). */
    private ResultActions approve(long id, String role) throws Exception {
        return approveWith(id, role, versionOf(id));
    }

    private ResultActions approveWith(long id, String role, String updatedAt) throws Exception {
        return mockMvc.perform(post(BASE + "/knowledge/" + id + "/approve").with(role(role))
                .contentType(MediaType.APPLICATION_JSON).content(version(updatedAt)));
    }

    private ResultActions edit(long id, String role, String content) throws Exception {
        return mockMvc.perform(put(BASE + "/knowledge/" + id).with(role(role)).contentType(MediaType.APPLICATION_JSON)
                .content(content));
    }

    private long approvedItem(String audience, String title, String body) throws Exception {
        long id = created(audience, title, body);
        approve(id, "SYSTEM_SUPPORTER").andExpect(status().isOk());
        return id;
    }

    private String statusOf(long id) {
        return jdbc.queryForObject("select status from assistant_knowledge where id = ?", String.class, id);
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
        for (String action : new String[] {"approve", "reject", "retire", "try"}) {
            mockMvc.perform(post(BASE + "/knowledge/1/" + action)).andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post(BASE + "/drafts").contentType(MediaType.APPLICATION_JSON).content("{\"days\":7}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(BASE + "/eval-cases")).andExpect(status().isUnauthorized());
    }

    @Test
    void onlySupportAndAdminOfThePlatformGetIn() throws Exception {
        for (String other : new String[] {"DISPATCHER", "MANAGER", "ADMIN", "DRIVER", "WAREHOUSE_WORKER", "SYSTEM_MANAGER"}) {
            mockMvc.perform(get(BASE + "/signals").with(role(other))).andExpect(status().isForbidden());
            mockMvc.perform(get(BASE + "/knowledge").with(role(other))).andExpect(status().isForbidden());
            mockMvc.perform(post(BASE + "/knowledge").with(role(other)).contentType(MediaType.APPLICATION_JSON)
                    .content(json("PUBLIC", "a", "b"))).andExpect(status().isForbidden());
            mockMvc.perform(post(BASE + "/knowledge/1/approve").with(role(other))).andExpect(status().isForbidden());
            drafts("{\"days\":7}", other).andExpect(status().isForbidden());
            tryOut("1", "{\"question\":\"Hỏi?\"}", other).andExpect(status().isForbidden());
            mockMvc.perform(get(BASE + "/eval-cases").with(role(other))).andExpect(status().isForbidden());
        }
        for (String allowed : new String[] {"SYSTEM_SUPPORTER", "SYSTEM_ADMIN"}) {
            mockMvc.perform(get(BASE + "/signals").with(role(allowed))).andExpect(status().isOk());
            mockMvc.perform(get(BASE + "/knowledge").with(role(allowed))).andExpect(status().isOk());
            mockMvc.perform(get(BASE + "/eval-cases").with(role(allowed))).andExpect(status().isOk());
            drafts("{\"days\":7}", allowed).andExpect(status().isOk());
        }
        assertThat(jdbc.queryForObject("select count(*) from assistant_knowledge", Integer.class)).isZero();
    }

    @Test
    void otherRolesCannotEditRejectRetireOrApproveAndTheItemStaysAsItWas() throws Exception {
        long draft = created("PUBLIC", "Nháp", "Bản gốc.");
        long approved = approvedItem("PUBLIC", "Đã duyệt", "Bản gốc.");
        String draftVersion = versionOf(draft);
        String approvedVersion = versionOf(approved);

        for (String other : new String[] {"DISPATCHER", "MANAGER", "ADMIN", "DRIVER", "WAREHOUSE_WORKER", "SYSTEM_MANAGER"}) {
            edit(draft, other, json("PUBLIC", "Nháp", "Bị sửa.", draftVersion)).andExpect(status().isForbidden());
            edit(approved, other, json("PUBLIC", "Đã duyệt", "Bị sửa.", approvedVersion)).andExpect(status().isForbidden());
            act(draft, "reject", other).andExpect(status().isForbidden());
            act(approved, "retire", other).andExpect(status().isForbidden());
            approveWith(draft, other, draftVersion).andExpect(status().isForbidden());
        }
        assertThat(statusOf(draft)).isEqualTo("DRAFT");
        assertThat(statusOf(approved)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForList("select body from assistant_knowledge", String.class)).containsOnly("Bản gốc.");
        assertThat(versionOf(draft)).isEqualTo(draftVersion);
        assertThat(versionOf(approved)).isEqualTo(approvedVersion);

        for (String allowed : new String[] {"SYSTEM_SUPPORTER", "SYSTEM_ADMIN"}) {
            long own = created("APP", "Của " + allowed, "Nội dung");
            edit(own, allowed, json("APP", "Của " + allowed, "Đã sửa.", versionOf(own))).andExpect(status().isOk());
            act(own, "reject", allowed).andExpect(status().isOk());
            long other = approvedItem("APP", "Duyệt bởi " + allowed, "Nội dung");
            act(other, "retire", allowed).andExpect(status().isOk());
        }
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

        approve(id, "SYSTEM_ADMIN").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.decidedAt").value(matchesPattern("\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z")));
        assertThat(jdbc.queryForObject("select decided_by from assistant_knowledge where id = ?", Long.class, id))
                .isEqualTo(SUPPORTER_ID);

        edit(id, "SYSTEM_SUPPORTER", "{\"audience\":\"APP\",\"title\":\"Giờ mở cửa\",\"body\":\"Từ 7 giờ\","
                + "\"evalQuestion\":\"Mấy giờ mở cửa?\",\"evalExpect\":\"7 giờ\",\"updatedAt\":\"" + versionOf(id) + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.audience").value("APP"))
                .andExpect(jsonPath("$.data.evalQuestion").value("Mấy giờ mở cửa?"))
                .andExpect(jsonPath("$.data.decidedAt").doesNotExist());

        approve(id, "SYSTEM_SUPPORTER").andExpect(status().isOk());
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

        approve(id, "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));
        act(id, "reject", "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));
        long draft = created("PUBLIC", "Nháp", "Nội dung");
        act(draft, "retire", "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));

        String anyVersion = "2026-11-30T03:00:00Z";
        approveWith(999_999L, "SYSTEM_SUPPORTER", anyVersion).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        for (String action : new String[] {"reject", "retire"}) {
            act(999_999L, action, "SYSTEM_SUPPORTER").andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        }
        edit(999_999L, "SYSTEM_SUPPORTER", json("PUBLIC", "a", "b", anyVersion))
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

        approve(extra, "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_FULL"));
        long app = created("APP", "Mục của ứng dụng", "Nội dung");
        approve(app, "SYSTEM_SUPPORTER").andExpect(status().isOk());
    }

    @Test
    void theSizeOfTheWholeBlockIsCappedPerAudienceAtSixThousandCharacters() throws Exception {
        // Chín mục đã duyệt, mỗi dòng "- Mục i: " + 600 chữ = 609 ký tự: 5.481 ký tự, còn đúng 519 chỗ
        for (int i = 1; i <= 9; i++) {
            jdbc.update("insert into assistant_knowledge (status, audience, title, body, created_at, updated_at, decided_at)"
                            + " values ('APPROVED', 'PUBLIC', ?, ?, ?, ?, ?)", "Mục " + i, "n".repeat(600),
                    OffsetDateTime.parse("2026-11-01T00:00:00Z"), OffsetDateTime.parse("2026-11-01T00:00:00Z"),
                    OffsetDateTime.parse("2026-11-01T00:00:00Z"));
        }
        approvedKnowledge.invalidate();
        long exact = created("PUBLIC", "Mới", "b".repeat(512));
        long over = created("PUBLIC", "Hết", "c");
        long app = created("APP", "Ứng dụng", "d".repeat(600));

        // "- Mới: " + 512 = 519 ký tự: vừa khít 6.000 thì được
        approve(exact, "SYSTEM_SUPPORTER").andExpect(status().isOk());
        // Thêm một dòng nữa (8 ký tự) là quá 6.000
        approve(over, "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_FULL"));
        assertThat(statusOf(over)).isEqualTo("DRAFT");
        // Mỗi audience có hạn riêng: mục của ứng dụng không bị tính vào
        approve(app, "SYSTEM_SUPPORTER").andExpect(status().isOk());
        // Gỡ một mục thì có chỗ cho mục kia
        long oldest = jdbc.queryForObject("select min(id) from assistant_knowledge", Long.class);
        act(oldest, "retire", "SYSTEM_SUPPORTER").andExpect(status().isOk());
        approve(over, "SYSTEM_SUPPORTER").andExpect(status().isOk());
    }

    @Test
    void theFullErrorMessageDoesNotHardCodeTheNumberOfEntries() {
        assertThat(ErrorCode.ASSISTANT_KNOWLEDGE_FULL.getMessage()).doesNotContain("40").contains("ngừng dùng");
    }

    @Test
    void aBodyThatStillSaysAHumanMustWriteItCannotBeApproved() throws Exception {
        long id = created("PUBLIC", "Giá gói Pro", "CẦN NGƯỜI VIẾT: giá và số kiện mỗi tháng");

        approve(id, "SYSTEM_SUPPORTER").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void thePlaceholderIsRecognisedEvenWhenTypedInDecomposedUnicodeOrHiddenBehindMarkers() throws Exception {
        String decomposed = Normalizer.normalize("CẦN NGƯỜI VIẾT: giá và số kiện", Normalizer.Form.NFD);
        long typed = created("PUBLIC", "Giá gói Pro", decomposed);
        long marked = created("PUBLIC", "Giá gói Max", "## ​CẦN NGƯỜI VIẾT: giá");
        // Hàng nằm sẵn trong bảng (không qua bước làm sạch khi soạn) mà chữ chưa gộp dấu
        jdbc.update("insert into assistant_knowledge (status, audience, title, body, created_at, updated_at)"
                        + " values ('DRAFT', 'PUBLIC', 'Giá gói Basic', ?, ?, ?)", decomposed,
                OffsetDateTime.parse("2026-11-01T00:00:00Z"), OffsetDateTime.parse("2026-11-01T00:00:00Z"));
        long stored = jdbc.queryForObject("select max(id) from assistant_knowledge", Long.class);

        for (long id : new long[] {typed, marked, stored}) {
            approve(id, "SYSTEM_SUPPORTER").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
            assertThat(statusOf(id)).isEqualTo("DRAFT");
        }
    }

    // ---- Duyệt đúng bản đã đọc ----

    @Test
    void approveNeedsTheVersionTheReviewerSawAndAMissingOrBrokenOneIsInvalidInput() throws Exception {
        long id = created("PUBLIC", "Hotline", "Gọi số trên trang Liên hệ.");

        mockMvc.perform(post(BASE + "/knowledge/" + id + "/approve").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        for (String bad : new String[] {"{}", "{\"updatedAt\":null}", "{\"updatedAt\":\"\"}", "{\"updatedAt\":\"  \"}",
                "{\"updatedAt\":\"hôm qua\"}", "{\"updatedAt\":\"2026-11-30\"}",
                "{\"updatedAt\":\"" + "9".repeat(5_000) + "\"}"}) {
            mockMvc.perform(post(BASE + "/knowledge/" + id + "/approve").with(role("SYSTEM_SUPPORTER"))
                            .contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(statusOf(id)).isEqualTo("DRAFT");
    }

    @Test
    void theVersionStringOfAnyResponseWorksUnchangedWithoutReformatting() throws Exception {
        MvcResult made = create("PUBLIC", "Hotline", "Gọi số trên trang Liên hệ.").andExpect(status().isOk()).andReturn();
        String fromCreate = AssistantWebTestBase.read(made, "$.data.updatedAt");
        long id = ((Number) AssistantWebTestBase.<Integer>read(made, "$.data.id")).longValue();

        // Chuỗi của phản hồi tạo, của danh sách và của phản hồi sửa đều dùng y nguyên để duyệt / sửa tiếp
        assertThat(versionOf(id)).isEqualTo(fromCreate);
        MvcResult edited = edit(id, "SYSTEM_SUPPORTER", json("PUBLIC", "Hotline", "Gọi 1900.", fromCreate))
                .andExpect(status().isOk()).andReturn();
        String fromEdit = AssistantWebTestBase.read(edited, "$.data.updatedAt");
        assertThat(fromEdit).isNotEqualTo(fromCreate);
        approveWith(id, "SYSTEM_SUPPORTER", fromEdit).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
    }

    @Test
    void editingAfterTheReviewerLoadedThePageMakesApprovingThatPageAConflictAndApprovesNothing() throws Exception {
        long id = created("PUBLIC", "Hotline", "Gọi số trên trang Liên hệ.");
        String seen = versionOf(id);

        // Người khác sửa chữ khi người duyệt đang đọc bản cũ
        edit(id, "SYSTEM_ADMIN", json("PUBLIC", "Hotline", "Gọi 1900 6868.", seen)).andExpect(status().isOk());

        approveWith(id, "SYSTEM_SUPPORTER", seen).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));
        assertThat(statusOf(id)).isEqualTo("DRAFT");
        assertThat(approvedKnowledge.block(AssistantChannel.PUBLIC)).isEmpty();
        // Đọc lại thì duyệt được, và duyệt đúng chữ mới
        approve(id, "SYSTEM_SUPPORTER").andExpect(status().isOk()).andExpect(jsonPath("$.data.body").value("Gọi 1900 6868."));
    }

    @Test
    void anAudienceChangedAfterTheReviewerLoadedThePageIsAConflictToo() throws Exception {
        long id = created("PUBLIC", "Hotline", "Gọi số trên trang Liên hệ.");
        String seen = versionOf(id);
        edit(id, "SYSTEM_SUPPORTER", json("APP", "Hotline", "Gọi số trên trang Liên hệ.", seen)).andExpect(status().isOk());

        approveWith(id, "SYSTEM_SUPPORTER", seen).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));

        assertThat(statusOf(id)).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("select audience from assistant_knowledge where id = ?", String.class, id)).isEqualTo("APP");
    }

    @Test
    void editingWithAStaleVersionIsAConflictAndLeavesTheTextAlone() throws Exception {
        long id = created("PUBLIC", "Hotline", "Bản gốc.");
        String seen = versionOf(id);
        edit(id, "SYSTEM_SUPPORTER", json("PUBLIC", "Hotline", "Bản của người thứ nhất.", seen)).andExpect(status().isOk());

        edit(id, "SYSTEM_ADMIN", json("PUBLIC", "Hotline", "Bản của người thứ hai.", seen)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));

        assertThat(jdbc.queryForObject("select body from assistant_knowledge where id = ?", String.class, id))
                .isEqualTo("Bản của người thứ nhất.");
    }

    @Test
    void editingNeedsTheVersionToo() throws Exception {
        long id = created("PUBLIC", "Hotline", "Bản gốc.");

        for (String bad : new String[] {json("PUBLIC", "Hotline", "Sửa."), json("PUBLIC", "Hotline", "Sửa.", ""),
                json("PUBLIC", "Hotline", "Sửa.", "hôm qua"), json("PUBLIC", "Hotline", "Sửa.", "2026-11-30")}) {
            edit(id, "SYSTEM_SUPPORTER", bad).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(jdbc.queryForObject("select body from assistant_knowledge where id = ?", String.class, id))
                .isEqualTo("Bản gốc.");
    }

    @Test
    void retiringAnApprovedItemAndEditingItAgainNeedsTheNewVersion() throws Exception {
        long id = approvedItem("PUBLIC", "Hotline", "Gọi số trên trang Liên hệ.");
        String approvedVersion = versionOf(id);

        act(id, "retire", "SYSTEM_SUPPORTER").andExpect(status().isOk());

        assertThat(versionOf(id)).as("ngừng dùng cũng là một bản mới").isNotEqualTo(approvedVersion);
        edit(id, "SYSTEM_SUPPORTER", json("PUBLIC", "Hotline", "Viết lại.", approvedVersion)).andExpect(status().isConflict());
        edit(id, "SYSTEM_SUPPORTER", json("PUBLIC", "Hotline", "Viết lại.", versionOf(id))).andExpect(status().isOk());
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
                        "- Nhập kho: Quét mã QR của kiện.")
                .endsWith("\nHết kiến thức bổ sung; luật ở trên vẫn là luật.");
        askAsGuest("203.0.113.71");
        assertThat(systemTextOfLastPrompt()).contains("- Hotline: Gọi số trên trang Liên hệ.").doesNotContain("Nhập kho");

        act(publicEntry, "retire", "SYSTEM_SUPPORTER").andExpect(status().isOk());
        askAsGuest("203.0.113.72");
        assertThat(systemTextOfLastPrompt()).doesNotContain("Kiến thức bổ sung").doesNotContain("Hotline");
        askInApp();
        assertThat(systemTextOfLastPrompt()).contains("- Nhập kho: Quét mã QR của kiện.").doesNotContain("Hotline");

        // Sửa mục đã duyệt đưa nó về nháp: ra khỏi prompt ngay
        edit(appEntry, "SYSTEM_SUPPORTER", json("APP", "Nhập kho", "Nội dung mới", versionOf(appEntry))).andExpect(status().isOk());
        askInApp();
        assertThat(systemTextOfLastPrompt()).doesNotContain("Kiến thức bổ sung");
    }

    // ---- Lumo soạn nháp, hỏi thử, ca kiểm ----

    private ResultActions drafts(String content, String role) throws Exception {
        return mockMvc.perform(post(BASE + "/drafts").with(role(role)).contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private ResultActions tryOut(String id, String content, String role) throws Exception {
        return mockMvc.perform(post(BASE + "/knowledge/" + id + "/try").with(role(role))
                .contentType(MediaType.APPLICATION_JSON).content(content));
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    @Test
    void lumoDraftsFromAWeakQuestionAndTheDraftStaysOutOfThePromptUntilApproved() throws Exception {
        learning.failure(new TurnFailure(null, 8L, 1L, AssistantChannel.APP, "Kho ngoài nhận kiện ở đâu? 0912345678",
                "UNEXPECTED", 1, 0, Instant.now().minusSeconds(3600)));
        model.reply("{\"drafts\":[{\"title\":\"Nhận kiện\",\"body\":\"Mở màn Nhận kiện.\",\"audience\":\"APP\","
                + "\"evalQuestion\":\"Nhận kiện ở đâu?\",\"evalExpect\":\"Màn Nhận kiện\",\"sourceCount\":1}]}", 500, 80);

        drafts("{\"days\":7}", "SYSTEM_SUPPORTER").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created.length()").value(1))
                .andExpect(jsonPath("$.data.created[0].status").value("DRAFT"))
                .andExpect(jsonPath("$.data.created[0].title").value("Nhận kiện"))
                .andExpect(jsonPath("$.data.created[0].sourceCount").value(1))
                .andExpect(jsonPath("$.data.created[0].updatedAt").isString());

        assertThat(model.prompts().getLast().toString()).doesNotContain("0912345678");
        askInApp();
        assertThat(systemTextOfLastPrompt()).doesNotContain("Mở màn Nhận kiện");
    }

    @Test
    void withoutWeakQuestionsDraftingReturnsAnEmptyListAndDoesNotCallTheModel() throws Exception {
        int calls = model.calls();

        drafts("{\"days\":30}", "SYSTEM_ADMIN").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.created.length()").value(0));

        assertThat(model.calls()).isEqualTo(calls);
    }

    @Test
    void theDraftWindowAndTheTriedQuestionAreCheckedWithACodeEvenWhenTheBodyIsMissing() throws Exception {
        var invalid = jsonPath("$.code").value("INVALID_INPUT");
        for (String content : new String[] {"{}", "{\"days\":0}", "{\"days\":31}", "{\"days\":null}"}) {
            drafts(content, "SYSTEM_SUPPORTER").andExpect(status().isBadRequest()).andExpect(invalid);
        }
        mockMvc.perform(post(BASE + "/drafts").with(role("SYSTEM_SUPPORTER"))).andExpect(status().isBadRequest()).andExpect(invalid);
        long id = created("PUBLIC", "Mục", "Nội dung.");
        for (String content : new String[] {"{}", "{\"question\":\" \"}", "{\"question\":\"" + "x".repeat(501) + "\"}",
                "{\"question\":\"" + "x".repeat(10_001) + "\"}"}) {
            tryOut(String.valueOf(id), content, "SYSTEM_SUPPORTER").andExpect(status().isBadRequest()).andExpect(invalid);
        }
        mockMvc.perform(post(BASE + "/knowledge/" + id + "/try").with(role("SYSTEM_SUPPORTER")))
                .andExpect(status().isBadRequest()).andExpect(invalid);
    }

    @Test
    void tryingADraftAnswersWithThatDraftAndStoresNothing() throws Exception {
        long id = created("PUBLIC", "Giờ làm việc", "8 giờ đến 17 giờ.");
        int messages = count("assistant_messages");
        int conversations = count("assistant_conversations");

        tryOut(String.valueOf(id), "{\"question\":\"Mấy giờ mở cửa?\"}", "SYSTEM_SUPPORTER").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reply").value(AssistantWebTestBase.ANSWER));

        assertThat(systemTextOfLastPrompt()).contains("- Giờ làm việc: 8 giờ đến 17 giờ.");
        assertThat(count("assistant_messages")).isEqualTo(messages);
        assertThat(count("assistant_conversations")).isEqualTo(conversations);
        assertThat(count("assistant_turn_failures")).isZero();
        assertThat(statusOf(id)).isEqualTo("DRAFT");

        act(id, "reject", "SYSTEM_SUPPORTER").andExpect(status().isOk());
        tryOut(String.valueOf(id), "{\"question\":\"Mấy giờ?\"}", "SYSTEM_SUPPORTER").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ASSISTANT_KNOWLEDGE_STATE"));
        for (String missing : new String[] {"999999", "abc"}) {
            tryOut(missing, "{\"question\":\"Mấy giờ?\"}", "SYSTEM_SUPPORTER").andExpect(status().isNotFound());
        }
    }

    @Test
    void evalCasesListApprovedEntriesWithACheckQuestion() throws Exception {
        MvcResult result = mockMvc.perform(post(BASE + "/knowledge").with(role("SYSTEM_SUPPORTER"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"audience\":\"APP\",\"title\":\"Nhập kho\",\"body\":\"Quét mã.\",\"evalQuestion\":\"Nhập kho?\","
                        + "\"evalExpect\":\"Quét mã\"}")).andExpect(status().isOk()).andReturn();
        long id = ((Number) AssistantWebTestBase.<Integer>read(result, "$.data.id")).longValue();
        mockMvc.perform(get(BASE + "/eval-cases").with(role("SYSTEM_SUPPORTER")))
                .andExpect(jsonPath("$.data.length()").value(0));

        approve(id, "SYSTEM_SUPPORTER").andExpect(status().isOk());

        mockMvc.perform(get(BASE + "/eval-cases").with(role("SYSTEM_SUPPORTER"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].question").value("Nhập kho?"))
                .andExpect(jsonPath("$.data[0].expect").value("Quét mã"))
                .andExpect(jsonPath("$.data[0].audience").value("APP"))
                .andExpect(jsonPath("$.data[0].title").value("Nhập kho"));
    }
}
