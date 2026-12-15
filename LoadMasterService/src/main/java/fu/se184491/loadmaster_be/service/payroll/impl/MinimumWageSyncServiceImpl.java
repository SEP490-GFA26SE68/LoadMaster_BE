package fu.se184491.loadmaster_be.service.payroll.impl;

import fu.se184491.loadmaster_be.client.ApiboxClient;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import fu.se184491.loadmaster_be.repository.payroll.MinimumWageRepository;
import fu.se184491.loadmaster_be.service.payroll.MinimumWageSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;

@Service
@RequiredArgsConstructor
public class MinimumWageSyncServiceImpl implements MinimumWageSyncService {
    private final ApiboxClient client;
    private final MinimumWageRepository repository;
    private final TransactionTemplate transactions;

    @Override
    @Scheduled(cron = "${app.apibox.wage-cron:0 10 3 * * *}", zone = "Asia/Ho_Chi_Minh")
    public synchronized void sync() {
        var rows = client.minimumWages(LocalDate.now(VietnamTime.ZONE));
        transactions.executeWithoutResult(status -> rows.forEach(row ->
                repository.upsert(row.getRegion().name(), row.getEffectiveFrom(), row.getMonthly(),
                        row.getHourly(), row.getDecree())));
    }
}
