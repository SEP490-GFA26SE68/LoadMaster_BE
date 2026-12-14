package fu.se184491.loadmaster_be.service.company;

import fu.se184491.loadmaster_be.client.ApiboxClient;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.request.company.CompanyWarehouseRequest;
import fu.se184491.loadmaster_be.dto.response.company.WarehouseRegionResponse;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.service.company.Impl.CompanyWarehouseServiceImpl;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RegionalOperationsTest {
    @Test void resolvesBeforeSavingAndRejectsIncompleteAddress() {
        var companies = mock(CompanyRepository.class);
        var warehouses = mock(CompanyWarehouseRepository.class);
        var current = mock(CurrentUserService.class);
        var client = mock(ApiboxClient.class);
        when(current.getCurrentCompanyId()).thenReturn(7L);
        when(companies.findById(7L)).thenReturn(Optional.of(Company.builder().id(7L).build()));
        var lat = BigDecimal.valueOf(12.24);
        var lng = BigDecimal.valueOf(109.19);
        when(client.lookupWageAt(lat, lng, "2027-01-01"))
                .thenReturn(new WarehouseRegionResponse(Region.II, 5080000, "2027-01-01", "Nha Trang"));
        when(warehouses.save(any(CompanyWarehouse.class))).thenAnswer(i -> i.getArgument(0));
        var service = new CompanyWarehouseServiceImpl(warehouses, companies, current, client);
        var request = new CompanyWarehouseRequest("NT", "NT", lat, lng);
        var result = service.createWarehouse(request);
        assertEquals(Region.II, result.region());
        assertThrows(AppException.class, () -> service.createWarehouse(
                new CompanyWarehouseRequest("NT", "NT", lat, null)));
        var existing = CompanyWarehouse.builder().region(Region.I).build();
        when(warehouses.findByIdAndCompanyId(8L, 7L)).thenReturn(Optional.of(existing));
        assertThrows(AppException.class, () -> service.updateWarehouse(8L, request));
        assertEquals(Region.I, existing.getRegion());
        verify(warehouses).save(any(CompanyWarehouse.class));
    }

    @Test void regionMustMatchForOperations() {
        Region.requireSame(Region.II, Region.II);
        assertThrows(AppException.class, () -> Region.requireSame(Region.I, Region.II));
        assertThrows(AppException.class, () -> Region.requireSame(null, Region.II));
        assertThrows(AppException.class, () -> Region.requireSame(Region.I, null));
    }

    @Test void salaryFloorAndOverride() {
        assertEquals(5700000, Region.I.monthly2027());
        assertEquals(5080000, Region.II.monthly2027());
        assertEquals(4450000, Region.III.monthly2027());
        assertEquals(4040000, Region.IV.monthly2027());
    }
}
