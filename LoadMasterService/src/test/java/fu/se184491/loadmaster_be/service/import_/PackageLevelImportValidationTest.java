package fu.se184491.loadmaster_be.service.import_;
import fu.se184491.loadmaster_be.dto.request.PackageImportRow;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.service.import_.Impl.PackageImportValidatorServiceImpl;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class PackageLevelImportValidationTest {
    private final PackageImportValidatorServiceImpl validator = new PackageImportValidatorServiceImpl(
        mock(CargoPackageRepository.class),mock(PackageTypeRepository.class),mock(EntityManager.class));
    private PackageImportRow row(Integer level) {
        return new PackageImportRow(2,"SYNTHETIC","Test",BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,
            BigDecimal.ONE,1,"Test",null,null,level,null,null,null,null,level,null,null,null,"STANDARD",null);
    }
    @ParameterizedTest @ValueSource(ints={-1,6,2222})
    void rejectsBothFieldsBeforeImport(Integer value) {
        var result=validator.validate(List.of(row(value)),null);
        assertTrue(result.hasErrors());assertEquals(0,result.validCount());
        assertTrue(result.errors().stream().anyMatch(e->e.field().equals("priority")));
        assertTrue(result.errors().stream().anyMatch(e->e.field().equals("fragilityLevel")));
    }
    @ParameterizedTest @NullSource @ValueSource(ints={0,1,5})
    void preservesValidAndNull(Integer value) {
        var result=validator.validate(List.of(row(value)),null);
        assertFalse(result.hasErrors());assertEquals(1,result.validCount());
        assertEquals(value,result.validRows().getFirst().priority());
        assertEquals(value,result.validRows().getFirst().fragilityLevel());
    }
}
