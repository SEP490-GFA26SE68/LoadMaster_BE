package fu.se184491.loadmaster_be.service.cargo;
import fu.se184491.loadmaster_be.service.cargo.Impl.PackageServiceImpl;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest;
import fu.se184491.loadmaster_be.dto.response.cargo.PackageResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import jakarta.persistence.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
/**
 * Mã kiện quét được do hệ thống sinh ({@code SystemPackageCodeAllocator}); mã khách gửi lưu riêng ở
 * {@code customerPackageCode}, được trùng và được để trống. Trước đây mã khách ghép số thứ tự thành mã kiện, nên
 * trùng, trống hay quá dài đều bị từ chối.
 */
@ExtendWith(MockitoExtension.class)
class PackageBatchCodeValidationTest {
    @Mock CargoPackageRepository packages;
    @Mock CompanyRepository companies;
    @Mock DeliveryRequirementRepository requirements;
    @Mock CargoPackagePackingProfileRepository profiles;
    @Mock EntityManager entityManager;
    @Mock PackedCargoTrips packedCargoTrips;
    @InjectMocks PackageServiceImpl service;
    private PackageRequest prepare(String code,int quantity) {
        Company company=Company.builder().id(1L).companyCode("LM").build();
        when(requirements.findByIdAndCompanyIdForUpdate(7L,1L)).thenReturn(Optional.of(
            DeliveryRequirement.builder().id(7L).company(company).status(DeliveryRequirementStatus.PENDING).build()));
        when(companies.findById(1L)).thenReturn(Optional.of(company));
        when(packages.save(any())).thenAnswer(call->call.getArgument(0));
        return PackageRequest.builder().deliveryRequirementId(7L).packageCode(code).quantity(quantity).destination("Kho An Phú")
            .actualLength(BigDecimal.TEN).actualWidth(BigDecimal.TEN).actualHeight(BigDecimal.TEN).build();
    }
    // Trước: mã sinh trùng thì từ chối cả lô. Nay: bộ cấp mã bỏ qua mã đã có, không bao giờ lưu mã trùng.
    @Test void batchGeneratedCollisionSkipsToNextFreeCode() {
        var request=prepare("BASE",2);
        Set<String> asked=new HashSet<>();
        when(packages.existsByPackageCode(anyString())).thenAnswer(call->{
            String code=call.getArgument(0);
            asked.add(code);
            return code.endsWith("-0001")||code.endsWith("-0002-001");
        });
        List<PackageResponse> created=service.createPackages(1L,request);
        String base=created.get(0).getSourcePackageCode();
        assertTrue(base.matches("PKG-LM-\\d{8}-0002"),base);
        assertTrue(asked.contains(base.replaceAll("0002$","0001")));
        assertEquals(List.of(base+"-001-2",base+"-002"),created.stream().map(PackageResponse::getPackageCode).toList());
        assertEquals(List.of(base,base),created.stream().map(PackageResponse::getSourcePackageCode).toList());
        assertEquals(List.of("BASE","BASE"),created.stream().map(PackageResponse::getCustomerPackageCode).toList());
        verify(packages,times(2)).save(any(CargoPackage.class));
    }
    // Trước: mã trống bị từ chối. Nay: mã khách là tuỳ chọn, kiện vẫn có mã hệ thống.
    @Test void blankCustomerCodeStillGetsSystemCode() {
        var created=service.createPackages(1L,prepare(" ",1)).get(0);
        assertNull(created.getCustomerPackageCode());
        assertTrue(created.getPackageCode().matches("PKG-LM-\\d{8}-0001"),created.getPackageCode());
    }
    // Trước: mã khách 97 ký tự ghép "-001" vượt 100. Nay: mã sinh không phụ thuộc mã khách (trên 100 ký tự DTO chặn).
    @Test void longCustomerCodeDoesNotLengthenGeneratedCodes() {
        String customerCode="X".repeat(97);
        var created=service.createPackages(1L,prepare(customerCode,2));
        assertEquals(2,created.size());
        for(PackageResponse item:created) {
            assertEquals(customerCode,item.getCustomerPackageCode());
            assertTrue(item.getPackageCode().matches("PKG-LM-\\d{8}-0001-00[12]"),item.getPackageCode());
        }
    }
}
