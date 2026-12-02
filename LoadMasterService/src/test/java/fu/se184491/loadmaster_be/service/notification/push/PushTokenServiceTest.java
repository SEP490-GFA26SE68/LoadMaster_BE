package fu.se184491.loadmaster_be.service.notification.push;

import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PushTokenServiceTest {

    private static final String PHONE = "ExponentPushToken[aaaaaaaaaaaaaaaaaaaaaa]";

    @Mock private CurrentUserService currentUserService;
    @Mock private PushTokenStore store;

    private PushTokenService service(boolean enabled) {
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().id(5L).build());
        return new PushTokenService(currentUserService, store, new PushSettings(enabled, ""));
    }

    @Test
    void thePhoneIsSavedForThePersonSignedIn() {
        when(store.available()).thenReturn(true);

        service(true).register(PHONE, "ANDROID", "vi");

        verify(store).save(5L, PHONE, "ANDROID", "vi");
    }

    @Test
    void pushIsOfferedOnlyWhenSwitchedOnAndTheTableExists() {
        when(store.available()).thenReturn(true);
        assertThat(service(true).enabled()).isTrue();
        assertThat(service(false).enabled()).isFalse();

        when(store.available()).thenReturn(false);
        assertThat(service(true).enabled()).isFalse();
    }

    @Test
    void registeringWhilePushIsOffIsRefused() {
        when(store.available()).thenReturn(true);

        assertThatThrownBy(() -> service(false).register(PHONE, "ANDROID", "vi"))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PUSH_UNAVAILABLE));
        verify(store, never()).save(any(), any(), any(), any());
    }

    @Test
    void aPhoneCanAlwaysBeTakenOffTheList() {
        when(store.available()).thenReturn(true);
        service(false).revoke(PHONE);
        verify(store).remove(5L, PHONE);

        when(store.available()).thenReturn(false);
        service(false).revoke(PHONE);
        verify(store).remove(5L, PHONE);
    }
}
