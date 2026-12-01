package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.client.ExpoPushClient;
import fu.se184491.loadmaster_be.client.ExpoPushClient.Message;
import fu.se184491.loadmaster_be.client.ExpoPushClient.Ticket;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.service.audit.AuditLogQueryService;
import fu.se184491.loadmaster_be.service.notification.NotificationRules;
import fu.se184491.loadmaster_be.service.notification.NotificationRules.Event;
import fu.se184491.loadmaster_be.service.notification.NotificationRules.Viewer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Một dòng nhật ký thành thông báo đẩy: cùng luật "ai nhận gì" với chuông ({@link NotificationRules}), chỉ cho bốn vai trò dùng
 * app di động. Đọc DB trong transaction chỉ đọc, gửi ra ngoài khi transaction đã đóng.
 */
@Service
@Slf4j
public class PushDeliveryService {

    private static final String GONE = "DeviceNotRegistered";

    private record Prepared(Event event, Trip trip, Map<Long, Viewer> recipients) {
    }

    private final AuditLogRepository auditLogs;
    private final AuditLogQueryService auditLogQueryService;
    private final UserRepository users;
    private final PushTokenStore tokens;
    private final ExpoPushClient expo;
    private final TransactionTemplate reading;

    public PushDeliveryService(AuditLogRepository auditLogs, AuditLogQueryService auditLogQueryService, UserRepository users,
                               PushTokenStore tokens, ExpoPushClient expo, PlatformTransactionManager transactionManager) {
        this.auditLogs = auditLogs;
        this.auditLogQueryService = auditLogQueryService;
        this.users = users;
        this.tokens = tokens;
        this.expo = expo;
        this.reading = new TransactionTemplate(transactionManager);
        this.reading.setReadOnly(true);
    }

    /** Gửi; trả mã biên nhận → mã máy của những tin Expo đã nhận, để hỏi lại sau bằng {@link #checkReceipts}. */
    public Map<String, String> deliver(Long auditLogId) {
        List<Message> messages = reading.execute(tx -> messagesOf(auditLogId));
        if (messages == null || messages.isEmpty()) {
            return Map.of();
        }
        List<String> gone = new ArrayList<>();
        Map<String, String> waiting = new HashMap<>();
        for (Ticket ticket : expo.send(messages)) {
            if (GONE.equals(ticket.error())) {
                gone.add(ticket.to());
            } else if (ticket.error() != null) {
                log.warn("Expo Push từ chối một thông báo: {}", ticket.error());
            } else if (ticket.receiptId() != null) {
                waiting.put(ticket.receiptId(), ticket.to());
            }
        }
        forget(gone);
        return waiting;
    }

    /** Hỏi lại biên nhận; máy đã gỡ app thì bỏ mã của nó. */
    public void checkReceipts(Map<String, String> waiting) {
        List<String> gone = new ArrayList<>();
        expo.failures(waiting.keySet()).forEach((receiptId, error) -> {
            if (GONE.equals(error) && waiting.containsKey(receiptId)) {
                gone.add(waiting.get(receiptId));
            } else {
                log.warn("Thông báo đẩy không tới được máy: {}", error);
            }
        });
        forget(gone);
    }

    private void forget(List<String> gone) {
        if (!gone.isEmpty()) {
            tokens.forget(gone);
        }
    }

    private List<Message> messagesOf(Long auditLogId) {
        Prepared prepared = auditLogs.findById(auditLogId).map(this::prepare).orElse(null);
        if (prepared == null || prepared.recipients().isEmpty()) {
            return List.of();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("notificationId", String.valueOf(auditLogId));
        data.put("actionType", prepared.event().action());
        if (prepared.trip() != null) {
            data.put("tripId", String.valueOf(prepared.trip().getId()));
        }
        String tripCode = prepared.trip() == null ? null : prepared.trip().getTripCode();
        return tokens.tokensOf(prepared.recipients().keySet()).stream()
                .map(token -> new Message(token.value(),
                        PushMessages.title(prepared.event(), prepared.recipients().get(token.userId()), token.locale()),
                        PushMessages.body(tripCode, token.locale()), data))
                .toList();
    }

    private Prepared prepare(AuditLog entry) {
        if (entry.getCompanyId() == null) {
            return null;
        }
        Trip trip = auditLogQueryService.tripsOf(List.of(entry)).get(entry);
        Event event = new Event(entry.getActionType(), entry.getUser() == null ? null : entry.getUser().getId(),
                entry.getOldValues(), entry.getNewValues(),
                trip == null || trip.getDriver() == null ? null : trip.getDriver().getId());
        Map<Long, Viewer> recipients = new LinkedHashMap<>();
        for (UserRole role : PushMessages.APP_ROLES) {
            if (!NotificationRules.actionsFor(role).contains(event.action())) {
                continue;
            }
            for (User user : users.findByCompanyIdAndUserRoleTypeAndStatus(entry.getCompanyId(), role, UserStatus.ACTIVE)) {
                Viewer viewer = new Viewer(user.getId(), role);
                if (NotificationRules.concerns(event, viewer)) {
                    recipients.put(user.getId(), viewer);
                }
            }
        }
        return new Prepared(event, trip, recipients);
    }
}
