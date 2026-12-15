package fu.se184491.loadmaster_be.service.payroll;

import fu.se184491.loadmaster_be.client.ApiboxClient;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.entity.payroll.MinimumWage;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.payroll.MinimumWageRepository;
import fu.se184491.loadmaster_be.service.payroll.impl.MinimumWageSyncServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class MinimumWageSyncTest {
    private final ApiboxClient client = mock(ApiboxClient.class);
    private final MinimumWageRepository repository = mock(MinimumWageRepository.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final MinimumWageSyncService sync = new MinimumWageSyncServiceImpl(
            client, repository, new TransactionTemplate(manager));

    @Test void failedLookupLeavesHistoryUntouched() {
        when(client.minimumWages(any())).thenThrow(new AppException(ErrorCode.APIBOX_LOOKUP_FAILED));
        assertThrows(AppException.class, sync::sync);
        verifyNoInteractions(manager, repository);
    }

    @Test void savesBothEffectiveDatesAtomicallyAndRollsBackOnFailure() {
        var tx = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(tx);
        var start = LocalDate.of(2027, 1, 1);
        when(client.minimumWages(any())).thenReturn(List.of(
                new MinimumWage(Region.III, start, 4450000, 21400, "current"),
                new MinimumWage(Region.III, start.plusYears(1), 4600000, 22000, "sample")));
        sync.sync();
        verify(repository).upsert("III", start, 4450000, 21400, "current");
        verify(repository).upsert("III", start.plusYears(1), 4600000, 22000, "sample");
        verify(manager).commit(tx);
        doThrow(IllegalStateException.class).when(repository)
                .upsert("III", start.plusYears(1), 4600000, 22000, "sample");
        assertThrows(IllegalStateException.class, sync::sync);
        verify(manager).rollback(tx);
    }
}
