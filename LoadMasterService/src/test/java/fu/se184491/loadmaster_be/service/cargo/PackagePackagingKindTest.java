package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackagingKind;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest;
import fu.se184491.loadmaster_be.dto.response.cargo.PackageResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.order.OrderRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.service.cargo.Impl.PackageServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Bao bì của kiện ({@code packages.packaging_kind}): lưu lúc tạo, giữ khi yêu cầu sửa không nêu, xoá qua
 * {@code clearFields}; tên ngoài danh sách bị từ chối trước mọi lần đọc ghi.
 */
@ExtendWith(MockitoExtension.class)
class PackagePackagingKindTest {
    private static final String MIGRATION = "db/migration/V79__package_packaging_kind.sql";

    @Mock private CargoPackageRepository packages;
    @Mock private PackageTypeRepository types;
    @Mock private OrderRepository orders;
    @Mock private CompanyRepository companies;
    @Mock private DeliveryRequirementRepository requirements;
    @Mock private CargoPackagePackingProfileRepository profiles;
    @Mock private EntityManager entityManager;
    @Mock private PackedCargoTrips packedCargoTrips;
    @InjectMocks private PackageServiceImpl service;

    private final Company company = Company.builder().id(1L).companyCode("LM").build();

    @Test
    void aNewPackageSavesTheDeclaredPackaging() {
        when(companies.findById(1L)).thenReturn(Optional.of(company));
        ArgumentCaptor<CargoPackage> saved = ArgumentCaptor.forClass(CargoPackage.class);
        when(packages.save(saved.capture())).thenAnswer(call -> call.getArgument(0));

        PackageResponse declared = service.createPackage(1L, request().packagingKind("WOOD_CRATE").build());
        PackageResponse undeclared = service.createPackage(1L, request().build());

        assertEquals(PackagingKind.WOOD_CRATE, declared.getPackagingKind());
        assertNull(undeclared.getPackagingKind());
        assertEquals(Arrays.asList(PackagingKind.WOOD_CRATE, null),
                saved.getAllValues().stream().map(CargoPackage::getPackagingKind).toList());
    }

    @Test
    void everyPackageOfABatchCarriesIt() {
        when(requirements.findByIdAndCompanyIdForUpdate(7L, 1L)).thenReturn(Optional.of(DeliveryRequirement.builder()
                .id(7L).company(company).status(DeliveryRequirementStatus.PENDING).build()));
        when(companies.findById(1L)).thenReturn(Optional.of(company));
        when(packages.save(any())).thenAnswer(call -> call.getArgument(0));

        List<PackageResponse> created = service.createPackages(1L,
                request().deliveryRequirementId(7L).quantity(3).packagingKind("SOFT_BAG").build());

        assertEquals(Collections.nCopies(3, PackagingKind.SOFT_BAG),
                created.stream().map(PackageResponse::getPackagingKind).toList());
    }

    @Test
    void anUpdateReplacesKeepsOrClearsIt() {
        CargoPackage saved = saved(9L, "PK-9", PackageStatus.PENDING);
        when(packages.findByIdAndCompany_Id(9L, 1L)).thenReturn(Optional.of(saved));
        when(packages.save(any())).thenAnswer(call -> call.getArgument(0));

        assertEquals(PackagingKind.PALLET,
                service.updatePackage(1L, 9L, request().packagingKind("PALLET").build()).getPackagingKind());
        // Bản web cũ không gửi trường này: giá trị đã lưu phải còn nguyên.
        assertEquals(PackagingKind.PALLET, service.updatePackage(1L, 9L, request().build()).getPackagingKind());
        assertNull(service.updatePackage(1L, 9L,
                request().clearFields(List.of("packagingKind")).build()).getPackagingKind());
    }

    @Test
    void aSourceGroupUpdateAppliesItToEveryEditablePackage() {
        CargoPackage pending = saved(1L, "BOX-001", PackageStatus.PENDING);
        CargoPackage loaded = saved(3L, "BOX-003", PackageStatus.LOADED);
        when(packages.findByCompany_IdAndSourcePackageCodeIgnoreCase(1L, "BOX")).thenReturn(List.of(pending, loaded));
        when(packages.save(any())).thenAnswer(call -> call.getArgument(0));

        service.updatePackagesBySourceCode(1L, "BOX", request().packagingKind("FOAM_BOX").build());

        assertEquals(PackagingKind.FOAM_BOX, pending.getPackagingKind());
        assertEquals(PackagingKind.CARTON_3PLY, loaded.getPackagingKind());  // đã lên xe: không đổi
    }

    @ParameterizedTest
    @ValueSource(strings = {"BOX", "", "pallet", " PALLET"})
    void anUnknownPackagingIsRefusedBeforeAnyReadOrWrite(String name) {
        PackageRequest request = request().deliveryRequirementId(7L).packagingKind(name).build();

        for (Executable write : List.<Executable>of(
                () -> service.createPackage(1L, request),
                () -> service.createPackages(1L, request),
                () -> service.updatePackage(1L, 9L, request),
                () -> service.updatePackagesBySourceCode(1L, "BOX", request))) {
            assertEquals(ErrorCode.PACKAGE_PACKAGING_KIND_INVALID,
                    assertThrows(AppException.class, write).getErrorCode());
        }
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCode.PACKAGE_PACKAGING_KIND_INVALID.getHttpStatus());
        verifyNoInteractions(packages, types, orders, companies, requirements, profiles, entityManager);
    }

    /** Sáu tên này còn nằm ở ràng buộc của cột và ở danh sách của form web; lệch một chỗ là lưu hỏng. */
    @Test
    void theSixKindsMatchTheColumnConstraint() throws IOException {
        List<String> kinds = List.of("CARTON_3PLY", "CARTON_5PLY", "WOOD_CRATE", "PALLET", "FOAM_BOX", "SOFT_BAG");
        assertEquals(kinds, Arrays.stream(PackagingKind.values()).map(Enum::name).toList());

        try (InputStream sql = getClass().getClassLoader().getResourceAsStream(MIGRATION)) {
            assertNotNull(sql, MIGRATION);
            String text = new String(sql.readAllBytes(), StandardCharsets.UTF_8);
            String allowed = text.substring(text.indexOf("packaging_kind IN"));
            assertEquals(kinds, Pattern.compile("'([A-Z0-9_]+)'").matcher(allowed).results()
                    .map((MatchResult match) -> match.group(1)).toList());
        }
    }

    private static PackageRequest.PackageRequestBuilder request() {
        return PackageRequest.builder().destination("Kho An Phú").handlingClass(HandlingClass.STANDARD)
                .actualLength(BigDecimal.TEN).actualWidth(BigDecimal.TEN).actualHeight(BigDecimal.TEN)
                .actualWeightKg(BigDecimal.ONE);
    }

    private CargoPackage saved(Long id, String code, PackageStatus status) {
        return CargoPackage.builder().id(id).company(company).packageCode(code).sourcePackageCode("BOX").status(status)
                .actualLength(BigDecimal.TEN).actualWidth(BigDecimal.TEN).actualHeight(BigDecimal.TEN)
                .actualWeightKg(BigDecimal.ONE).packagingKind(PackagingKind.CARTON_3PLY).build();
    }
}
