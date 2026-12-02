package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.client.ExpoPushClient;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.service.audit.AuditLogQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PushDeliveryServiceTest {

    private static final String PHONE = "ExponentPushToken[aaaaaaaaaaaaaaaaaaaaaa]";
    private static final String TABLET = "ExponentPushToken[bbbbbbbbbbbbbbbbbbbbbb]";

    @Mock private AuditLogRepository auditLogs;
    @Mock private AuditLogQueryService auditLogQueryService;
    @Mock private UserRepository users;
    @Mock private PushTokenStore tokens;
    @Mock private ExpoPushClient expo;
    @Mock private PlatformTransactionManager transactionManager;
    @Captor private ArgumentCaptor<List<ExpoPushClient.Message>> sent;

    private PushDeliveryService service;
    private final User driver = person(5, UserRole.DRIVER);
    private final User otherDriver = person(6, UserRole.DRIVER);
    private final User dispatcher = person(7, UserRole.DISPATCHER);

    private static User person(long id, UserRole role) {
        return User.builder().id(id).userRoleType(role).status(UserStatus.ACTIVE).build();
    }

    @BeforeEach
    void setUp() {
        service = new PushDeliveryService(auditLogs, auditLogQueryService, users, tokens, expo, transactionManager);
        when(users.findByCompanyIdAndUserRoleTypeAndStatus(1L, UserRole.DRIVER, UserStatus.ACTIVE))
                .thenReturn(List.of(driver, otherDriver));
        when(users.findByCompanyIdAndUserRoleTypeAndStatus(1L, UserRole.DISPATCHER, UserStatus.ACTIVE))
                .thenReturn(List.of(dispatcher));
        when(expo.send(anyList())).thenReturn(List.of());
    }

    private AuditLog happened(String action, Long companyId, User actor, Map<String, Object> newValues) {
        AuditLog log = AuditLog.builder().id(40L).actionType(action).companyId(companyId).user(actor).newValues(newValues).build();
        when(auditLogs.findById(40L)).thenReturn(Optional.of(log));
        Map<AuditLog, Trip> trips = new IdentityHashMap<>();
        trips.put(log, Trip.builder().id(70L).tripCode("TRIP-0070").driver(driver).build());
        when(auditLogQueryService.tripsOf(anyList())).thenReturn(trips);
        return log;
    }

    @Test
    void loadingCompletedReachesTheDriverOfTheTripAndTheDispatcher() {
        happened("LOADING_COMPLETED", 1L, person(9, UserRole.WAREHOUSE_WORKER), Map.of());
        when(tokens.tokensOf(anyCollection())).thenReturn(List.of(
                new PushTokenStore.Token(PHONE, 5L, "vi"), new PushTokenStore.Token(TABLET, 7L, "en")));

        service.deliver(40L);

        ArgumentCaptor<java.util.Collection<Long>> recipients = ArgumentCaptor.captor();
        verify(tokens).tokensOf(recipients.capture());
        assertThat(recipients.getValue()).containsExactlyInAnyOrder(5L, 7L);
        verify(expo).send(sent.capture());
        assertThat(sent.getValue()).extracting(ExpoPushClient.Message::to).containsExactlyInAnyOrder(PHONE, TABLET);
        ExpoPushClient.Message toDriver = sent.getValue().stream().filter(m -> m.to().equals(PHONE)).findFirst().orElseThrow();
        assertThat(toDriver.title()).isEqualTo("Kho đã xếp xong");
        assertThat(toDriver.body()).isEqualTo("Chuyến TRIP-0070");
        assertThat(toDriver.data()).isEqualTo(Map.of("notificationId", "40", "actionType", "LOADING_COMPLETED", "tripId", "70"));
        ExpoPushClient.Message toDispatcher = sent.getValue().stream().filter(m -> m.to().equals(TABLET)).findFirst().orElseThrow();
        assertThat(toDispatcher.title()).isEqualTo("Loading finished");
    }

    @Test
    void nobodyIsToldAboutTheirOwnWork() {
        happened("PLAN_APPROVED", 1L, dispatcher, Map.of());

        service.deliver(40L);

        verify(expo, never()).send(any());
    }

    @Test
    void eventsWithoutACompanyAreNotPushed() {
        happened("LOADING_COMPLETED", null, null, Map.of());

        service.deliver(40L);

        verify(users, never()).findByCompanyIdAndUserRoleTypeAndStatus(any(), any(), any());
        verify(expo, never()).send(any());
    }

    @Test
    void nothingIsSentWhenNobodyHasAPhone() {
        happened("LOADING_COMPLETED", 1L, null, Map.of());
        when(tokens.tokensOf(anyCollection())).thenReturn(List.of());

        service.deliver(40L);

        verify(expo, never()).send(any());
    }

    @Test
    void phonesThatUninstalledTheAppAreForgottenAtOnceAndLaterByReceipt() {
        happened("LOADING_COMPLETED", 1L, null, Map.of());
        when(tokens.tokensOf(anyCollection())).thenReturn(List.of(
                new PushTokenStore.Token(PHONE, 5L, "vi"), new PushTokenStore.Token(TABLET, 7L, "vi")));
        when(expo.send(anyList())).thenReturn(List.of(
                new ExpoPushClient.Ticket(PHONE, null, "DeviceNotRegistered"),
                new ExpoPushClient.Ticket(TABLET, "r-2", null)));

        Map<String, String> waiting = service.deliver(40L);

        verify(tokens).forget(List.of(PHONE));
        assertThat(waiting).isEqualTo(Map.of("r-2", TABLET));

        when(expo.failures(anyCollection())).thenReturn(Map.of("r-2", "DeviceNotRegistered"));
        service.checkReceipts(waiting);

        verify(tokens).forget(eq(List.of(TABLET)));
    }

    @Test
    void otherReceiptErrorsKeepThePhone() {
        when(expo.failures(anyCollection())).thenReturn(Map.of("r-2", "MessageRateExceeded"));

        service.checkReceipts(Map.of("r-2", TABLET));

        verify(tokens, never()).forget(any());
    }
}
