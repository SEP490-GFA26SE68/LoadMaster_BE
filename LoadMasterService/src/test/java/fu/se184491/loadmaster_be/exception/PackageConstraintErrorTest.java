package fu.se184491.loadmaster_be.exception;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
class PackageConstraintErrorTest {
    @Test void concurrentPackageCodeCollisionIsSpecific() {
        var response = new GlobalExceptionHandler().handleDataIntegrityViolation(
            new DataIntegrityViolationException("unique",new SQLException("duplicate key; Key (package_code)=(synthetic) already exists", "23505")),
            new MockHttpServletRequest("POST", "/api/packages/batch"));
        assertEquals(409,response.getStatusCode().value());
        assertEquals("PACKAGE_CODE_ALREADY_EXISTS",response.getBody().getCode());
    }
    @Test void unrelatedConstraintIsNotMislabeled() {
        var response = new GlobalExceptionHandler().handleDataIntegrityViolation(
            new DataIntegrityViolationException("foreign key",new SQLException("Key (package_code) is not present", "23503")),
            new MockHttpServletRequest("POST", "/api/packages/batch"));
        assertNotEquals("PACKAGE_CODE_ALREADY_EXISTS",response.getBody().getCode());
    }
}
