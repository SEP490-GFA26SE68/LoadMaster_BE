package fu.se184491.loadmaster_be.service.assistant.loop;

import com.zaxxer.hikari.HikariDataSource;
import fu.se184491.loadmaster_be.config.assistant.AssistantModelConfig;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.assistant.AssistantChannel;
import fu.se184491.loadmaster_be.constant.company.CompanyStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.assistant.AssistantConversationRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.service.assistant.AssistantService;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantAskCommand;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantReply;
import fu.se184491.loadmaster_be.service.assistant.support.FakeChatModel;
import fu.se184491.loadmaster_be.service.assistant.support.FakeTool;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.ServletWebRequest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Kết nối DB thật khi chờ mô hình: Spring Boot + H2, pool Hikari, và {@code OpenEntityManagerInViewInterceptor} thật
 * gắn EntityManager của request như khi chạy thật. {@code ChatModel} là mô hình giả; trong lúc nó "chờ", một luồng khác
 * đòi kết nối.
 *
 * <p>Pool có hai kết nối chứ không phải một: ngay lúc khởi động, job định kỳ ({@code SingleInstanceJobRunner}, H2 thì chạy
 * job khi đang giữ một kết nối) cần hai kết nối cùng lúc và với pool một kết nối thì chết đứng cùng
 * {@code SubscriptionPlanInitializer}. Mỗi ca tự giữ một kết nối ({@link #blocker}) sau khi khởi động xong, nên với request
 * chỉ còn đúng một kết nối để tranh, như pool nhỏ của máy chủ thật.
 *
 * <p>Ca đối chứng ({@link #holdsTheConnectionForTheWholeRequestWhenNothingReleasesIt}) chứng minh cấu hình này đúng là
 * giữ kết nối sau giao dịch đọc đầu tiên ({@code hibernate.connection.handling_mode} của Spring là
 * {@code DELAYED_ACQUISITION_AND_HOLD}); không có nó, ca nhả kết nối có thể xanh vì lý do khác.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:model-call-scope;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=2",
        "spring.datasource.hikari.connection-timeout=1500",
        "assistant.enabled=true",
        "assistant.reply-cache.enabled=false"})
@Import(ModelCallScopeConnectionTest.ProbeModelConfig.class)
class ModelCallScopeConnectionTest {

    private static final String KEYCLOAK_ID = "kc-model-call-scope";
    private static final String COMPANY_NAME = "Vận tải Dải Ngân Hà";

    @Autowired private DataSource dataSource;
    @Autowired private EntityManagerFactory emf;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private OpenEntityManagerInViewInterceptor osiv;
    @Autowired private ModelCallScope scope;
    @Autowired private AssistantLoop loop;
    @Autowired private AssistantService service;
    @Autowired private AssistantConversationRepository conversations;
    @Autowired private UserRepository users;
    @Autowired private CompanyRepository companies;
    @Autowired private CurrentUserService currentUserService;
    @Autowired private ProbeChatModel probe;

    @MockitoBean private JwtDecoder jwtDecoder;

    private ServletWebRequest request;
    /** Kết nối thứ hai của pool, ca test giữ suốt ca: request chỉ còn một kết nối để tranh. */
    private Connection blocker;

    /** Mô hình giả ghi lại số kết nối đang bị giữ ngay lúc được gọi, rồi trả lời như {@link FakeChatModel}. */
    static final class ProbeChatModel implements ChatModel {
        private final FakeChatModel delegate;
        private final DataSource dataSource;
        private final List<Integer> heldAtCall = new ArrayList<>();
        private Runnable beforeAnswering = () -> { };

        ProbeChatModel(FakeChatModel delegate, DataSource dataSource) {
            this.delegate = delegate;
            this.dataSource = dataSource;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            heldAtCall.add(heldByTheRequest(dataSource));
            beforeAnswering.run();
            return delegate.call(prompt);
        }

        @Override
        public ChatOptions getOptions() {
            return delegate.getOptions();
        }
    }

    @TestConfiguration
    static class ProbeModelConfig {
        @Bean(AssistantModelConfig.MODEL_BEAN)
        ProbeChatModel assistantChatModel(DataSource dataSource) {
            return new ProbeChatModel(new FakeChatModel().answerAlways("Chào bạn, mình là Lumo.", 900, 20), dataSource);
        }
    }

    /** Số kết nối đang bị giữ, không tính {@link #blocker} của ca test. */
    private static int heldByTheRequest(DataSource dataSource) {
        try {
            return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections() - 1;
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @BeforeEach
    void seedAndOpenRequest() throws SQLException {
        // Dữ liệu mồi ghi bằng EntityManager riêng, trước khi request "mở": quan hệ lazy của người dùng phải chưa nạp
        // trong EntityManager của request, như khi chạy thật
        if (users.findByKeycloakId(KEYCLOAK_ID).isEmpty()) {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                Company company = companies.save(Company.builder().companyCode("MCS").companyName(COMPANY_NAME)
                        .taxCode("0312345678").billingEmail("ketoan@mcs.vn").status(CompanyStatus.ACTIVE).build());
                users.save(User.builder().keycloakId(KEYCLOAK_ID).company(company).email("dieuphoi@mcs.vn")
                        .fullName("Điều Phối").userRoleType(UserRole.DISPATCHER).status(UserStatus.ACTIVE).build());
            });
        }
        probe.heldAtCall.clear();
        probe.beforeAnswering = () -> { };
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                Jwt.withTokenValue("token").header("alg", "none").subject(KEYCLOAK_ID).build()));
        blocker = dataSource.getConnection();
        startRequest();
    }

    @AfterEach
    void tearDown() throws SQLException {
        SecurityContextHolder.clearContext();
        endRequest();
        blocker.close();
    }

    /** Đầu một request HTTP: OSIV gắn EntityManager của request vào luồng. */
    private void startRequest() {
        request = new ServletWebRequest(new MockHttpServletRequest());
        osiv.preHandle(request);
    }

    /** Cuối request: OSIV gỡ và đóng EntityManager đang gắn (dù là cái nào), trả kết nối. */
    private void endRequest() {
        if (TransactionSynchronizationManager.hasResource(emf)) {
            osiv.afterCompletion(request, null);
        }
    }

    /** Một lần đọc qua repository như công cụ làm: giao dịch đọc xong, EntityManager của request vẫn còn gắn. */
    private void readLikeATool() {
        conversations.findByPublicId("c_khong_co_hoi_thoai_nay");
    }

    private CompletableFuture<Integer> queryFromAnotherThread() {
        return CompletableFuture.supplyAsync(() -> new JdbcTemplate(dataSource).queryForObject("select 1", Integer.class));
    }

    @Test
    void holdsTheConnectionForTheWholeRequestWhenNothingReleasesIt() {
        readLikeATool();
        assertThat(heldByTheRequest(dataSource)).as("kết nối bị giữ sau giao dịch đọc đầu tiên").isEqualTo(1);

        CompletableFuture<Integer> other = queryFromAnotherThread();

        assertThatThrownBy(() -> other.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
    }

    @Test
    void freesTheConnectionWhileTheModelCallWaitsAndTakesItBackAfterwards() {
        readLikeATool();
        assertThat(heldByTheRequest(dataSource)).isEqualTo(1);

        Integer answeredByAnotherThread = scope.call(() -> {
            assertThat(heldByTheRequest(dataSource)).as("kết nối nhả ngay khi bắt đầu chờ").isZero();
            return queryFromAnotherThread().orTimeout(2, TimeUnit.SECONDS).join();
        });

        assertThat(answeredByAnotherThread).isEqualTo(1);
        // Sau lượt chờ, request vẫn đọc được bằng EntityManager mới
        readLikeATool();
        assertThat(((EntityManagerHolder) TransactionSynchronizationManager.getResource(emf)).getEntityManager().isOpen())
                .isTrue();

        // afterCompletion của OSIV gỡ và đóng đúng EntityManager mới, trả nốt kết nối
        endRequest();
        assertThat(TransactionSynchronizationManager.hasResource(emf)).isFalse();
        assertThat(heldByTheRequest(dataSource)).isZero();
    }

    @Test
    void everyRoundOfTheLoopWaitsWithoutAConnectionAndToolsStillReadLazyRelations() {
        // Công cụ làm như CurrentUserService + LoadPlanTools.companyOf: người dùng đọc ngoài giao dịch, rồi chạm vào
        // quan hệ lazy (user.getCompany()). Chạy ở hai vòng liên tiếp: sau mỗi lần nhả EntityManager phải có cái mới gắn lại
        FakeTool whoAmI = FakeTool.running("who_am_i", arguments ->
                "{\"company\":\"" + currentUserService.getCurrentUser().getCompany().getCompanyName() + "\"}");
        FakeChatModel fake = new FakeChatModel()
                .toolCall("who_am_i", "{}", 500, 20)
                .toolCall("who_am_i", "{}", 500, 20)
                .reply("Bạn ở công ty " + COMPANY_NAME + ".", 500, 20);
        ProbeChatModel model = new ProbeChatModel(fake, dataSource);
        readLikeATool();
        assertThat(heldByTheRequest(dataSource)).isEqualTo(1);

        LoopResult result = loop.run(model, new Prompt(List.of(new SystemMessage("Bạn là Lumo."),
                new UserMessage("Tôi ở công ty nào?"))), List.of(whoAmI), "vi", new TokenMeter());

        assertThat(result.text()).isEqualTo("Bạn ở công ty " + COMPANY_NAME + ".");
        assertThat(model.heldAtCall).as("số kết nối bị giữ lúc mỗi lần gọi mô hình").containsExactly(0, 0, 0);
        assertThat(whoAmI.calls()).hasSize(2);
        for (Prompt prompt : fake.prompts().subList(1, 3)) {
            List<Message> history = prompt.getInstructions();
            ToolResponseMessage lastResults = (ToolResponseMessage) history.get(history.size() - 1);
            assertThat(lastResults.getResponses().get(0).responseData()).contains(COMPANY_NAME);
        }
    }

    @Test
    void aFollowUpTurnInAnExistingConversationStillSavesAndKeepsTheTicketATurnWrote() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        // Lượt đầu là một request; lượt tiếp là request khác (EntityManager của request trước đã đóng)
        AssistantReply first = service.ask(guestAsks(null, "Gói Pro giá bao nhiêu?"));
        endRequest();
        String publicId = first.conversationId();
        // Lùi updated_at về quá khứ xa thay vì so với mốc của lượt đầu: hai lượt chạy gần như liền nhau nên đồng hồ thật có
        // thể cho cùng một mốc và ca này chập chờn. Mốc cũ thế này thì chỉ một lần lưu của lượt sau mới đẩy nó lên được
        jdbc.update("update assistant_conversations set updated_at = ? where public_id = ?",
                java.sql.Timestamp.from(Instant.parse("2020-01-01T00:00:00Z")), publicId);
        Instant backdated = updatedAt(jdbc, publicId);
        assertThat(probe.heldAtCall).containsExactly(0);

        // Công cụ chuyển nhân viên ghi mã phiếu vào hội thoại ngay trong lượt (bằng truy vấn, không qua entity đã đọc)
        probe.beforeAnswering = () -> jdbc.update(
                "update assistant_conversations set handoff_ticket_code = 'TICKET-1' where public_id = ?", publicId);
        startRequest();
        AssistantReply second = service.ask(guestAsks(publicId, "Cho mình hỏi thêm về gói Basic."));
        endRequest();

        assertThat(second.conversationId()).isEqualTo(publicId);
        assertThat(probe.heldAtCall).as("kết nối bị giữ lúc mô hình chờ, hai lượt").containsExactly(0, 0);
        assertThat(jdbc.queryForObject("select count(*) from assistant_conversations where public_id = ?",
                Integer.class, publicId)).isEqualTo(1);
        assertThat(jdbc.queryForList("select role from assistant_messages where conversation_id = "
                        + "(select id from assistant_conversations where public_id = ?) order by id", String.class, publicId))
                .containsExactly("USER", "ASSISTANT", "USER", "ASSISTANT");
        assertThat(updatedAt(jdbc, publicId)).as("lượt sau đã lưu lại hội thoại").isAfter(backdated);
        assertThat(jdbc.queryForObject("select handoff_ticket_code from assistant_conversations where public_id = ?",
                String.class, publicId)).isEqualTo("TICKET-1");
    }

    private static AssistantAskCommand guestAsks(String conversationId, String message) {
        return new AssistantAskCommand(conversationId, message, "vi", null, null, null, "guest-key-model-call-scope",
                "203.0.113.7", AssistantChannel.PUBLIC);
    }

    private static Instant updatedAt(JdbcTemplate jdbc, String publicId) {
        return jdbc.queryForObject("select updated_at from assistant_conversations where public_id = ?",
                java.sql.Timestamp.class, publicId).toInstant();
    }
}
