package fu.se184491.loadmaster_be.controller.assistant;

import fu.se184491.loadmaster_be.constant.billing.SubscriptionStatus;
import fu.se184491.loadmaster_be.repository.assistant.AssistantConversationRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantMessageRepository;
import fu.se184491.loadmaster_be.service.assistant.memory.CardState;
import fu.se184491.loadmaster_be.service.assistant.memory.ConversationMemory;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Đánh giá câu trả lời qua HTTP với bảng của V63 có sẵn (dựng bằng chính file V63 trên H2): cần token ở ứng dụng, khách chỉ
 * chấm được hội thoại của mình, người khác như không có. Pool chỉ có hai kết nối và mỗi ca tự giữ một ({@link #blocker}),
 * nên request chỉ còn đúng một kết nối: nếu chỗ ghi cần thêm kết nối thứ hai trong lúc EntityManager của request đang giữ
 * kết nối thứ nhất thì nó hết giờ chờ sau 1,5 giây, bị nuốt lỗi, và dòng đánh giá không bao giờ có trong bảng.
 */
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:assistant-feedback-web;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=2",
        "spring.datasource.hikari.connection-timeout=1500"})
class AssistantFeedbackControllerTest extends AssistantWebTestBase {

    private static final String APP_URL = "/api/assistant/feedback";
    private static final String PUBLIC_URL = "/api/assistant/public/feedback";
    private static final String GUEST_KEY = "guest-key_0123456789";
    private static final String CARD = "k_AAAAAAAAAAAAAAAAAAAAAA";

    @Autowired private DataSource dataSource;
    @Autowired private ConversationMemory memory;
    @Autowired private AssistantConversationRepository conversations;
    @Autowired private AssistantMessageRepository messages;

    private JdbcTemplate jdbc;
    /** Kết nối thứ hai của pool, ca test giữ suốt ca: request chỉ còn một kết nối để tranh. */
    private Connection blocker;

    @BeforeEach
    void createTheTablesThenHoldOneConnection() throws SQLException {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V63__assistant_learning.sql"))
                .execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        // Các ca không chạy trong giao dịch: dọn bảng học của ca trước (bảng con trước, tin trợ lý không đụng tới)
        for (String table : List.of("assistant_feedback", "assistant_cards", "assistant_turn_failures")) {
            jdbc.execute("delete from " + table);
        }
        signInAs(dispatcher(8L));
        companyPlan(SubscriptionStatus.ACTIVE, LocalDateTime.now().plusDays(20));
        blocker = dataSource.getConnection();
    }

    @AfterEach
    void releaseTheConnection() throws SQLException {
        blocker.close();
    }

    private MvcResult ask(String conversationId, String message) throws Exception {
        String id = conversationId == null ? "null" : "\"" + conversationId + "\"";
        return mockMvc.perform(post("/api/assistant/messages").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":" + id + ",\"message\":\"" + message + "\",\"locale\":\"vi\"}"))
                .andExpect(status().isOk()).andReturn();
    }

    private MvcResult askAsGuest(String ip, String message) throws Exception {
        return mockMvc.perform(post("/api/assistant/public/messages").with(from(ip))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"" + message + "\",\"locale\":\"vi\",\"guestKey\":\"" + GUEST_KEY + "\"}"))
                .andExpect(status().isOk()).andReturn();
    }

    private static String feedbackBody(String conversationId, String replyId, String rating, String reason,
                                       String note) {
        return "{\"conversationId\":\"" + conversationId + "\",\"replyId\":\"" + replyId + "\",\"rating\":\"" + rating
                + "\"" + (reason == null ? "" : ",\"reason\":\"" + reason + "\"")
                + (note == null ? "" : ",\"note\":\"" + note + "\"") + "}";
    }

    private ResultActions rate(String body) throws Exception {
        return mockMvc.perform(post(APP_URL).with(jwt()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions rateAsGuest(String ip, String guestKey, String body) throws Exception {
        String withKey = body.substring(0, body.length() - 1) + ",\"guestKey\":\"" + guestKey + "\"}";
        return mockMvc.perform(post(PUBLIC_URL).with(from(ip)).contentType(MediaType.APPLICATION_JSON).content(withKey));
    }

    private List<Map<String, Object>> rows() {
        return jdbc.queryForList("select message_id, rating, reason, note from assistant_feedback order by id");
    }

    @Test
    void withoutATokenTheAppEndpointIsUnauthorizedButThePublicOneIsOpen() throws Exception {
        mockMvc.perform(post(APP_URL).contentType(MediaType.APPLICATION_JSON)
                        .content(feedbackBody("c_AAAAAAAAAAAAAAAAAAAAAA", "1", "UP", null, null)))
                .andExpect(status().isUnauthorized());

        // Cửa công khai không đòi token: hội thoại không có thì 404 chứ không phải 401
        rateAsGuest("203.0.113.50", GUEST_KEY, feedbackBody("c_AAAAAAAAAAAAAAAAAAAAAA", "1", "UP", null, null))
                .andExpect(status().isNotFound());
    }

    @Test
    void aSignedInUserRatesTheirReplyWithEmptyDataAndRewritingUpdatesTheSameRow() throws Exception {
        MvcResult reply = ask(null, "Chuyến nào đang chạy?");
        String conversationId = read(reply, "$.data.conversationId");
        String replyId = read(reply, "$.data.replyId");

        MvcResult rated = rate(feedbackBody(conversationId, replyId, "DOWN", "WRONG", "Sai số chuyến"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andReturn();

        assertThat(body(rated)).doesNotContain("Sai số chuyến");
        assertThat(rows()).containsExactly(Map.of("message_id", Long.parseLong(replyId), "rating", "DOWN",
                "reason", "WRONG", "note", "Sai số chuyến"));

        rate(feedbackBody(conversationId, replyId, "UP", "WRONG", null)).andExpect(status().isOk());

        assertThat(rows()).hasSize(1);
        assertThat(rows().getFirst()).containsEntry("rating", "UP");
        assertThat(rows().getFirst().get("reason")).as("khen thì bỏ lý do").isNull();
    }

    @Test
    void aRatingThatCouldNotBeWrittenAnswersUnavailableInsteadOfSuccess() throws Exception {
        MvcResult reply = ask(null, "Chuyến nào đang chạy?");
        String conversationId = read(reply, "$.data.conversationId");
        String replyId = read(reply, "$.data.replyId");
        MvcResult guest = askAsGuest("203.0.113.70", "Gói Pro giá bao nhiêu?");
        // Ghi được thì vẫn 200 (đồng thời kho đã nhớ là bảng có sẵn)
        rate(feedbackBody(conversationId, replyId, "UP", null, null)).andExpect(status().isOk());
        assertThat(rows()).hasSize(1);

        // Bảng có lúc khởi động rồi mất giữa chừng: ghi hỏng thì không được báo là thành công
        jdbc.execute("drop table assistant_feedback");
        try {
            rate(feedbackBody(conversationId, replyId, "DOWN", "WRONG", null))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.code").value("ASSISTANT_LEARNING_UNAVAILABLE"));
            rateAsGuest("203.0.113.70", GUEST_KEY, feedbackBody(read(guest, "$.data.conversationId"),
                    read(guest, "$.data.replyId"), "DOWN", "MISSING", null))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("ASSISTANT_LEARNING_UNAVAILABLE"));
        } finally {
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V63__assistant_learning.sql"))
                    .execute(dataSource);
        }
        assertThat(rows()).as("bảng dựng lại, chưa có đánh giá nào").isEmpty();
    }

    @Test
    void anotherUsersGuestsUserMessagesAndInventedIdsAreNotFoundAndNothingIsStored() throws Exception {
        MvcResult mine = ask(null, "Câu của tôi");
        String conversationId = read(mine, "$.data.conversationId");
        String replyId = read(mine, "$.data.replyId");
        MvcResult guest = askAsGuest("203.0.113.51", "Câu của khách");
        long userMessageId = messages.findByConversationIdOrderByIdAsc(
                conversations.findByPublicId(conversationId).orElseThrow().getId()).getFirst().getId();

        signInAs(dispatcher(9L));
        rate(feedbackBody(conversationId, replyId, "DOWN", "WRONG", null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        signInAs(dispatcher(8L));
        rate(feedbackBody(AssistantWebTestBase.<String>read(guest, "$.data.conversationId"),
                AssistantWebTestBase.<String>read(guest, "$.data.replyId"), "UP", null, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        rate(feedbackBody(conversationId, String.valueOf(userMessageId), "UP", null, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        rate(feedbackBody(conversationId, "999999", "UP", null, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        rate(feedbackBody("c_AAAAAAAAAAAAAAAAAAAAAA", replyId, "UP", null, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        rate(feedbackBody("bad-id", replyId, "UP", null, null))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        assertThat(rows()).isEmpty();
    }

    @Test
    void invalidBodiesAreInvalidInput() throws Exception {
        String ok = "\"conversationId\":\"c_AAAAAAAAAAAAAAAAAAAAAA\",\"replyId\":\"1\",\"rating\":\"UP\"";
        for (String body : new String[]{
                "{}",
                "{\"replyId\":\"1\",\"rating\":\"UP\"}",
                "{\"conversationId\":\"c_AAAAAAAAAAAAAAAAAAAAAA\",\"rating\":\"UP\"}",
                "{\"conversationId\":\"c_AAAAAAAAAAAAAAAAAAAAAA\",\"replyId\":\"1\"}",
                "{\"conversationId\":\"c_AAAAAAAAAAAAAAAAAAAAAA\",\"replyId\":\"1\",\"rating\":\"MEH\"}",
                "{\"conversationId\":\"c_AAAAAAAAAAAAAAAAAAAAAA\",\"replyId\":\"1\",\"rating\":\"up\"}",
                "{\"conversationId\":\"c_AAAAAAAAAAAAAAAAAAAAAA\",\"replyId\":\"abc\",\"rating\":\"UP\"}",
                "{\"conversationId\":\"c_AAAAAAAAAAAAAAAAAAAAAA\",\"replyId\":\"1234567890123456789\",\"rating\":\"UP\"}",
                "{" + ok + ",\"reason\":\"BORING\"}",
                "{" + ok + ",\"note\":\"" + "x".repeat(301) + "\"}",
                "{" + ok.replace("c_AAAAAAAAAAAAAAAAAAAAAA", "c_" + "A".repeat(70)) + "}"}) {
            rate(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        // Đúng 300 ký tự thì qua cửa kiểm (rồi 404 vì hội thoại không có)
        rate("{" + ok + ",\"note\":\"" + "x".repeat(300) + "\"}").andExpect(status().isNotFound());
    }

    @Test
    void aGuestRatesOnlyTheirOwnConversationAndMalformedKeysAreInvalidInput() throws Exception {
        MvcResult guest = askAsGuest("203.0.113.52", "Gói Pro giá bao nhiêu?");
        String conversationId = read(guest, "$.data.conversationId");
        String replyId = read(guest, "$.data.replyId");
        String body = feedbackBody(conversationId, replyId, "DOWN", "MISSING", "Thiếu giá năm");

        rateAsGuest("203.0.113.52", "guest-key-of-someone-else", body)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        assertThat(rows()).isEmpty();
        // Hội thoại trong ứng dụng không chấm được từ cửa công khai
        MvcResult app = ask(null, "Câu trong ứng dụng");
        rateAsGuest("203.0.113.52", GUEST_KEY, feedbackBody(AssistantWebTestBase.<String>read(app, "$.data.conversationId"),
                AssistantWebTestBase.<String>read(app, "$.data.replyId"), "UP", null, null))
                .andExpect(status().isNotFound());
        for (String guestKey : new String[]{"short", "guest key with spaces!!", "x".repeat(65)}) {
            rateAsGuest("203.0.113.52", guestKey, body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(rows()).isEmpty();

        rateAsGuest("203.0.113.52", GUEST_KEY, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true)).andExpect(jsonPath("$.data").doesNotExist());

        assertThat(rows()).containsExactly(Map.of("message_id", Long.parseLong(replyId), "rating", "DOWN",
                "reason", "MISSING", "note", "Thiếu giá năm"));
    }

    @Test
    void theHundredAndTwentyFirstPublicRatingFromOneIpIsRateLimited() throws Exception {
        String body = feedbackBody("c_AAAAAAAAAAAAAAAAAAAAAA", "1", "UP", null, null);
        for (int call = 1; call <= 120; call++) {
            rateAsGuest("203.0.113.53", GUEST_KEY, body).andExpect(status().isNotFound());
        }

        rateAsGuest("203.0.113.53", GUEST_KEY, body)
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("ASSISTANT_RATE_LIMITED"));
        // IP khác không bị ảnh hưởng, và hạn mức này không lấy của lượt hỏi
        rateAsGuest("203.0.113.54", GUEST_KEY, body).andExpect(status().isNotFound());
    }

    @Test
    void theOutcomeOfACardIsStoredOnceFromTheAppsReport() throws Exception {
        MvcResult reply = ask(null, "Đưa hai yêu cầu vào chuyến");
        String conversationId = read(reply, "$.data.conversationId");
        long messageId = Long.parseLong(read(reply, "$.data.replyId"));
        long internalId = conversations.findByPublicId(conversationId).orElseThrow().getId();
        memory.remember(internalId, new CardState(CARD, ActionProposal.ASSIGN_REQUIREMENTS, "TRIP-1A2B3C4D5E6F",
                List.of(new CardState.CardItem("R1", 90417L, "Siêu thị A", "Biên Hoà"),
                        new CardState.CardItem("R2", 90418L, "Kho B", "Thủ Đức")),
                CardState.OPEN, null, List.of(), Instant.now(), null));
        jdbc.update("insert into assistant_cards (card_id, message_id, type, trip_code, item_count, status, created_at)"
                        + " values (?, ?, 'ASSIGN_REQUIREMENTS', 'TRIP-1A2B3C4D5E6F', 2, 'OPEN', current_timestamp)",
                CARD, messageId);
        String url = "/api/assistant/conversations/" + conversationId + "/cards/" + CARD + "/outcome";

        mockMvc.perform(post(url).with(jwt()).contentType(MediaType.APPLICATION_JSON).content(
                        "{\"status\":\"PARTIAL\",\"okCount\":1,\"failures\":[{\"itemIndex\":1,\"code\":\"TRIP_NOT_EDITABLE\"}]}"))
                .andExpect(status().isOk());
        mockMvc.perform(post(url).with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DONE\",\"okCount\":2}"))
                .andExpect(status().isOk());

        Map<String, Object> card = jdbc.queryForMap("select status, ok_count, fail_codes from assistant_cards");
        assertThat(card).containsEntry("status", "PARTIAL").containsEntry("ok_count", 1)
                .containsEntry("fail_codes", "[\"TRIP_NOT_EDITABLE\"]");
    }

    @Test
    void aTurnThatFailsLeavesOneRowInTheFailureTable() throws Exception {
        model.fail(new RuntimeException("mô hình hỏng"));

        mockMvc.perform(post("/api/assistant/messages").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Gói Pro giá bao nhiêu?\",\"locale\":\"vi\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ASSISTANT_UNAVAILABLE"));

        Map<String, Object> failure = jdbc.queryForMap(
                "select channel, question, error_code, user_id, company_id, conversation_id from assistant_turn_failures");
        assertThat(failure).containsEntry("channel", "APP").containsEntry("question", "Gói Pro giá bao nhiêu?")
                .containsEntry("error_code", "ASSISTANT_UNAVAILABLE").containsEntry("user_id", 8L)
                .containsEntry("company_id", 10L);
        assertThat(failure.get("conversation_id")).isNull();
    }
}
