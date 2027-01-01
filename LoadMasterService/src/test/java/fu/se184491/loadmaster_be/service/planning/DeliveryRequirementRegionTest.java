package fu.se184491.loadmaster_be.service.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.request.planning.DeliveryRequirementRequest;
import fu.se184491.loadmaster_be.entity.Customer;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.customer.CustomerRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.service.planning.Impl.DeliveryRequirementServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeliveryRequirementRegionTest {
    @Mock CompanyWarehouseRepository warehouses;
    @Mock DeliveryRequirementRepository requirements;
    @Mock UserRepository users;
    @Mock CustomerRepository customers;
    @Mock RequirementPackageResolver packages;
    @InjectMocks DeliveryRequirementServiceImpl service;

    private final Company company = Company.builder().id(1L).build();
    private final User creator = User.builder().company(company).userRoleType(UserRole.MANAGER).build();
    private DeliveryRequirementRequest request;

    @BeforeEach
    void setUp() throws Exception {
        var customer = new Customer();
        customer.setCompany(company);
        when(customers.findById(3L)).thenReturn(Optional.of(customer));
        when(users.findById(2L)).thenReturn(Optional.of(creator));
        request = new ObjectMapper().readValue("""
                {"customerId":3,"originWarehouseId":4,"destination":"Nha Trang"}
                """, DeliveryRequirementRequest.class);
    }

    @Test
    void managersWithAndWithoutLegacyRegionUseTheSelectedCompanyWarehouse() {
        var warehouse = CompanyWarehouse.builder().company(company).region(Region.IV).build();
        when(warehouses.findByIdAndCompanyId(4L, 1L)).thenReturn(Optional.of(warehouse));
        when(requirements.save(any())).thenAnswer(call -> call.getArgument(0));
        assertEquals(Region.IV, service.create(1L, 2L, request).getRegion());
        creator.setRegion(Region.I);
        assertEquals(Region.IV, service.create(1L, 2L, request).getRegion());
    }

    @Test
    void missingForeignInactiveAndUnassignedWarehousesCannotSupplyARegion() {
        creator.setRegion(Region.I);
        var missing = DeliveryRequirementRequest.builder().customerId(3L).destination("Nha Trang").build();
        assertInvalid(missing);
        verifyNoInteractions(warehouses);
        assertInvalid(request);
        var warehouse = CompanyWarehouse.builder().company(company).region(Region.III).isActive(false).build();
        when(warehouses.findByIdAndCompanyId(4L, 1L)).thenReturn(Optional.of(warehouse));
        assertInvalid(request);
        warehouse.setActive(true);
        warehouse.setRegion(null);
        assertInvalid(request);
        verify(warehouses, times(3)).findByIdAndCompanyId(4L, 1L);
        verifyNoInteractions(requirements);
    }

    @Test
    void dispatcherAlwaysUsesOwnRegion() {
        creator.setUserRoleType(UserRole.DISPATCHER);
        assertInvalid(request);
        creator.setRegion(Region.II);
        when(requirements.save(any(DeliveryRequirement.class))).thenAnswer(call -> call.getArgument(0));
        assertEquals(Region.II, service.create(1L, 2L, request).getRegion());
        verifyNoInteractions(warehouses);
    }

    private void assertInvalid(DeliveryRequirementRequest input) {
        var error = assertThrows(AppException.class, () -> service.create(1L, 2L, input));
        assertEquals(ErrorCode.INVALID_INPUT, error.getErrorCode());
    }
}
