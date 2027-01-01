package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest;
import fu.se184491.loadmaster_be.entity.cargo.*;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.repository.cargo.*;
import fu.se184491.loadmaster_be.service.cargo.Impl.PackageServiceImpl;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.*;
import org.springframework.beans.BeanWrapperImpl;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real update service with repository seams; does not establish database rollback or authorization. */
class PackageNullableUpdateTest {
    @Mock CargoPackageRepository packages;
    @Mock CargoPackagePackingProfileRepository profiles;
    @Mock PackedCargoTrips packedCargoTrips;
    @InjectMocks PackageServiceImpl service;
    AutoCloseable mocks;
    CargoPackage entity;
    CargoPackagePackingProfile profile;
    static final List<String> FIELDS = List.of("orientation", "uprightOnly", "fragilityLevel", "stackable",
        "maxTopLoadKg", "topLoadCapacityKgM2", "maxLayers", "minSupportRatio", "priority", "mustLoad", "packingGroup");
    static Object configured(String field) {
        return switch(field) {
            case "orientation" -> "LWH,WLH";
            case "packingGroup" -> "0001";
            case "uprightOnly", "stackable", "mustLoad" -> true;
            case "fragilityLevel", "priority" -> 3;
            case "maxLayers" -> 2;
            case "minSupportRatio" -> new BigDecimal("0.75");
            default -> new BigDecimal("10.50");
        };
    }
    static Stream<String> fields() { return FIELDS.stream(); }
    @BeforeEach void setup() {
        mocks = MockitoAnnotations.openMocks(this);
        entity = CargoPackage.builder().id(1L).company(Company.builder().id(7L).build())
            .status(PackageStatus.PENDING).actualLength(BigDecimal.TEN).actualWidth(BigDecimal.TEN)
            .actualHeight(BigDecimal.TEN).actualWeightKg(BigDecimal.ONE).build();
        profile = CargoPackagePackingProfile.builder().cargoPackage(entity).build();
        FIELDS.forEach(field -> new BeanWrapperImpl(profile).setPropertyValue(field, configured(field)));
    }
    @AfterEach void close() throws Exception { mocks.close(); }
    PackageRequest request() {
        return PackageRequest.builder().actualWeightKg(BigDecimal.ONE).actualLength(BigDecimal.TEN)
            .actualWidth(BigDecimal.TEN).actualHeight(BigDecimal.TEN).build();
    }
    void clear(PackageRequest request, List<String> fields) {
        var wrapper = new BeanWrapperImpl(request);
        // Permits running these assertions against the pre-contract baseline without compilation changes.
        if (wrapper.isWritableProperty("clearFields")) wrapper.setPropertyValue("clearFields", fields);
    }
    void writable() {
        when(packages.findByIdAndCompany_Id(1L,7L)).thenReturn(Optional.of(entity));
        when(packages.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(profiles.findByCargoPackageId(1L)).thenReturn(Optional.of(profile));
    }
    @ParameterizedTest @MethodSource("fields") void explicitClearNullsExactlyOneField(String field) {
        writable(); var req=request(); clear(req,List.of(field));
        service.updatePackage(7L,1L,req);
        assertNull(new BeanWrapperImpl(profile).getPropertyValue(field));
        FIELDS.stream().filter(other -> !other.equals(field)).forEach(other ->
            assertEquals(configured(other),new BeanWrapperImpl(profile).getPropertyValue(other),other));
        verify(profiles).save(profile);
    }
    @ParameterizedTest @ValueSource(booleans={false,true}) void omittedAndLegacyNullPreserveAll(boolean explicitNull) {
        writable();
        var req=explicitNull ? JsonMapper.builder().build().readValue(
            "{\"uprightOnly\":null,\"stackable\":null,\"mustLoad\":null,\"maxTopLoadKg\":null}",PackageRequest.class) : request();
        req.setActualLength(BigDecimal.TEN);req.setActualWidth(BigDecimal.TEN);req.setActualHeight(BigDecimal.TEN);
        req.setActualWeightKg(BigDecimal.ONE);
        service.updatePackage(7L,1L,req);
        FIELDS.forEach(field -> assertEquals(configured(field),new BeanWrapperImpl(profile).getPropertyValue(field)));
    }
    @ParameterizedTest @MethodSource("fields") void clearWithNonNullValueIsRejectedBeforeWrites(String field) {
        var req=request(); new BeanWrapperImpl(req).setPropertyValue(field,configured(field)); clear(req,List.of(field));
        assertThrows(IllegalArgumentException.class,()->service.updatePackage(7L,1L,req));
        verifyNoInteractions(packages,profiles);
    }
    @ParameterizedTest @ValueSource(strings={"companyId","id","packageCode","actualWeightKg","packageTypeId","unknown",""," stackable"})
    void forbiddenClearRejected(String field) {
        var req=request();clear(req,List.of(field));
        assertThrows(IllegalArgumentException.class,()->service.updatePackage(7L,1L,req));
        verifyNoInteractions(packages,profiles);
    }
    @Test void nullAndDuplicateEntriesRejected() {
        for (var fields: List.of(Arrays.asList((String)null),List.of("stackable","stackable"))) {
            var req=request();clear(req,fields);
            assertThrows(IllegalArgumentException.class,()->service.updatePackage(7L,1L,req));
        }
        verifyNoInteractions(packages,profiles);
    }
    @ParameterizedTest @ValueSource(booleans={false,true}) void booleanValuesRemainValues(boolean value) {
        writable();var req=request();req.setStackable(value);req.setUprightOnly(value);req.setMustLoad(value);
        service.updatePackage(7L,1L,req);
        assertEquals(value,profile.getStackable());assertEquals(value,profile.getUprightOnly());assertEquals(value,profile.getMustLoad());
    }
    @Test void numericZeroIsNotClearing() {
        writable();var req=request();req.setMaxTopLoadKg(BigDecimal.ZERO);req.setTopLoadCapacityKgM2(BigDecimal.ZERO);
        req.setMinSupportRatio(BigDecimal.ZERO);req.setPriority(0);req.setFragilityLevel(0);
        service.updatePackage(7L,1L,req);
        assertEquals(BigDecimal.ZERO,profile.getMaxTopLoadKg());assertEquals(BigDecimal.ZERO,profile.getTopLoadCapacityKgM2());
        assertEquals(BigDecimal.ZERO,profile.getMinSupportRatio());assertEquals(0,profile.getPriority());assertEquals(0,profile.getFragilityLevel());
    }
    @Test void foreignCompanyCannotClear() {
        when(packages.findByIdAndCompany_Id(1L,8L)).thenReturn(Optional.empty());
        var req=request();clear(req,List.of("stackable"));
        assertThrows(fu.se184491.loadmaster_be.exception.AppException.class,()->service.updatePackage(8L,1L,req));
        verifyNoInteractions(profiles);verify(packages,never()).save(any());
    }
    @ParameterizedTest @EnumSource(value=PackageStatus.class,names={"LOADED","DELIVERED","RETURNED","CANCELLED"})
    void ineligiblePackageCannotClear(PackageStatus status) {
        entity.setStatus(status);when(packages.findByIdAndCompany_Id(1L,7L)).thenReturn(Optional.of(entity));
        var req=request();clear(req,List.of("stackable"));
        assertThrows(IllegalStateException.class,()->service.updatePackage(7L,1L,req));
        verifyNoInteractions(profiles);verify(packages,never()).save(any());
    }
    @Test void updateRetainsTransactionBoundary() throws Exception {
        assertNotNull(PackageServiceImpl.class.getMethod("updatePackage",Long.class,Long.class,PackageRequest.class)
            .getAnnotation(Transactional.class));
    }
}
