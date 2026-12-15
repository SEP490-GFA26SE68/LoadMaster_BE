package fu.se184491.loadmaster_be.bootstrap;

import fu.se184491.loadmaster_be.client.KeycloakAdminClient;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DevOptimizationMockInitializerTest {
    @Mock CompanyRepository companies;
    @Mock UserRepository users;
    @Mock KeycloakAdminClient keycloak;
    @Mock PlatformTransactionManager transactions;
    @InjectMocks DevOptimizationMockInitializer initializer;

    private void conflict(String message) {
        ReflectionTestUtils.setField(initializer, "dispatcherEmail", "demo@example.test");
        when(companies.findByCompanyCode("LM-LOGISTICS")).thenReturn(Optional.of(new Company()));
        when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        var body = ("{\"errorMessage\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
        when(keycloak.createUser(eq("demo@example.test"), any())).thenThrow(
                HttpClientErrorException.create(HttpStatus.CONFLICT, "Conflict", new HttpHeaders(), body, StandardCharsets.UTF_8));
    }

    @Test void duplicateEmailSkipsOptionalTripAndLeavesExistingIdentityAlone() {
        conflict("User exists with same email");
        assertDoesNotThrow(() -> initializer.run(null));
        verify(transactions).rollback(any());
        verify(users, never()).save(any());
        verify(keycloak, never()).setPassword(any(),any(),anyBoolean());
        verify(keycloak, never()).deleteUser(any());
    }

    @Test void unrelatedConflictsStillFail() {
        conflict("Unrelated conflict");
        assertThrows(HttpClientErrorException.Conflict.class, () -> initializer.run(null));
    }
}
