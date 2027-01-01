package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.entity.company.Company;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SystemPackageCodeAllocatorTest {

    @Test
    void allocatesUniquePhysicalCodesEvenWhenCustomerCodesRepeat() {
        Set<String> existing = new HashSet<>();
        existing.add("PKG-LM-20991231-0001");
        Company company = Company.builder().companyCode("LM").build();
        SystemPackageCodeAllocator allocator = new SystemPackageCodeAllocator(company, existing::contains);
        String first = allocator.nextBase();
        assertEquals(first, allocator.physical(first, 1, 1));
        String second = allocator.nextBase();
        assertNotEquals(first, second);
        assertTrue(first.startsWith("PKG-LM-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-"));
        assertEquals(second + "-001", allocator.physical(second, 3, 1));
        assertEquals(second + "-002", allocator.physical(second, 3, 2));
    }
}
