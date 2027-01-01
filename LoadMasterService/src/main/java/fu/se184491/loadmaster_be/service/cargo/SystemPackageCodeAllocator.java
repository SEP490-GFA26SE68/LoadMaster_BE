package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.entity.company.Company;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Mã kiện do hệ thống sinh (quét / soạn / dỡ). Mã khách lưu riêng, được trùng.
 */
public final class SystemPackageCodeAllocator {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private final Predicate<String> existsInDatabase;
    private final Set<String> allocated = new HashSet<>();
    private final String prefix;
    private int seq;

    public SystemPackageCodeAllocator(Company company, Predicate<String> existsInDatabase) {
        this.existsInDatabase = existsInDatabase;
        String companyCode = company.getCompanyCode() == null || company.getCompanyCode().isBlank()
                ? "COMP" : company.getCompanyCode().trim();
        this.prefix = "PKG-" + companyCode + "-" + LocalDate.now().format(DAY) + "-";
        this.seq = 1;
    }

    /** Mã gốc một dòng Excel (quantity &gt; 1 sẽ thêm -001…). */
    public String nextBase() {
        String candidate;
        do {
            candidate = prefix + String.format(Locale.ROOT, "%04d", seq++);
        } while (taken(candidate));
        return candidate;
    }

    public String physical(String base, int quantity, int index) {
        String code = quantity <= 1 ? base : base + "-" + String.format(Locale.ROOT, "%03d", index);
        String candidate = code;
        int suffix = 2;
        while (taken(candidate)) {
            candidate = code + "-" + suffix++;
        }
        allocated.add(candidate.toUpperCase(Locale.ROOT));
        return candidate;
    }

    private boolean taken(String candidate) {
        String key = candidate.toUpperCase(Locale.ROOT);
        return allocated.contains(key) || existsInDatabase.test(candidate);
    }
}
