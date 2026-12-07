package fu.se184491.loadmaster_be.service.cargo;
import fu.se184491.loadmaster_be.service.cargo.Impl.PackageServiceImpl;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest;
import fu.se184491.loadmaster_be.exception.*;
import jakarta.persistence.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
@ExtendWith(MockitoExtension.class)
class PackageBatchCodeValidationTest {
    @Mock CargoPackageRepository packages;
    @Mock CompanyRepository companies;
    @Mock DeliveryRequirementRepository requirements;
    @Mock EntityManager entityManager;
    @InjectMocks PackageServiceImpl service;
    private PackageRequest prepare(String code,int quantity,boolean needsCompany) {
        Company company=Company.builder().id(1L).build();
        when(requirements.findByIdAndCompanyIdForUpdate(7L,1L)).thenReturn(Optional.of(
            DeliveryRequirement.builder().id(7L).company(company).status(DeliveryRequirementStatus.PENDING).build()));
        if(needsCompany) when(companies.findById(1L)).thenReturn(Optional.of(company));
        return PackageRequest.builder().deliveryRequirementId(7L).packageCode(code).quantity(quantity).build();
    }
    @Test void batchGeneratedCollisionRejectsBeforeSavingAnyPackage() {
        var request=prepare("BASE",2,true);
        TypedQuery<Long> query=mock(TypedQuery.class,RETURNS_SELF);
        when(entityManager.createQuery(anyString(),eq(Long.class))).thenReturn(query);
        when(query.getSingleResult()).thenReturn(0L,1L);
        var error=assertThrows(AppException.class,()->service.createPackages(1L,request));
        assertEquals(ErrorCode.IMPORT_DUPLICATE_GENERATED_CODE,error.getErrorCode());
        verify(query).setParameter("code","BASE-001");verify(query).setParameter("code","BASE-002");
        verify(packages,never()).save(any());verify(entityManager,never()).persist(any());
    }
    @Test void blankBatchCodeRejected() {
        var request=prepare(" ",1,false);
        assertEquals(ErrorCode.IMPORT_BLANK_PACKAGE_CODE,assertThrows(AppException.class,()->service.createPackages(1L,request)).getErrorCode());
        verifyNoInteractions(packages);
    }
    @Test void tooLongGeneratedCodeHasSpecificError() {
        var request=prepare("X".repeat(97),2,true);
        assertEquals(ErrorCode.PACKAGE_CODE_TOO_LONG,assertThrows(AppException.class,()->service.createPackages(1L,request)).getErrorCode());
        verifyNoInteractions(packages);verify(entityManager,never()).createQuery(anyString(),eq(Long.class));
    }
}
