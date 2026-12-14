package fu.se184491.loadmaster_be.commitment;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.request.planning.DeliveryRequirementRequest;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.entity.Customer;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.customer.CustomerRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.planning.Impl.DeliveryRequirementServiceImpl;
import fu.se184491.loadmaster_be.service.planning.RequirementPackageResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F-04 Boxed Cargo Order &amp; Delivery Stop Intake: a delivery requirement is the order of a destination (stop). */
@ExtendWith(MockitoExtension.class)
class CommitmentF04DeliveryRequirementTest {

    @Mock private DeliveryRequirementRepository deliveryRequirementRepository;
    @Mock private CustomerRepository customerRepository;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private UserRepository userRepository;
    @Mock private CargoPackageRepository cargoPackageRepository;
    @Mock private RequirementPackageResolver requirementPackageResolver;
    @InjectMocks private DeliveryRequirementServiceImpl service;

    private static DeliveryRequirementRequest request(int expectedPackages, LocalDateTime deadline) {
        return DeliveryRequirementRequest.builder()
                .customerId(7L)
                .destination("  12 Nguyễn Huệ, Quận 1, TP.HCM  ")
                .destinationLat(new BigDecimal("10.7769"))
                .destinationLng(new BigDecimal("106.7009"))
                .deadline(deadline)
                .priority(DeliveryRequirementPriority.HIGH)
                .expectedPackageCount(expectedPackages)
                .build();
    }

    @Test
    @DisplayName("TC-F04-01 – a delivery requirement for a destination stop is created PENDING for the current company")
    void tcF04_01_requirementIsCreatedPending() {
        Customer customer = Customer.builder().id(7L).company(Company.builder().id(1L).build()).build();
        when(customerRepository.findById(7L)).thenReturn(Optional.of(customer));
        when(userRepository.findById(9L)).thenReturn(Optional.of(
                User.builder().id(9L).company(customer.getCompany())
                        .region(Region.II).build()));
        when(requirementPackageResolver.resolve(1L, null, List.of())).thenReturn(new LinkedHashSet<>());
        when(deliveryRequirementRepository.save(any(DeliveryRequirement.class))).thenAnswer(call -> call.getArgument(0));

        DeliveryRequirementResponse response = service.create(1L, 9L, request(4, LocalDateTime.now().plusDays(1)));

        assertEquals(DeliveryRequirementStatus.PENDING, response.getStatus());
        assertEquals(Region.II, response.getRegion());
        assertEquals("12 Nguyễn Huệ, Quận 1, TP.HCM", response.getDestination());
        assertEquals(4, response.getExpectedPackageCount());
        assertEquals(0, response.getReceivedPackageCount());
        assertEquals(1L, response.getCompanyId());
        assertEquals(DeliveryRequirementPriority.HIGH, response.getPriority());
    }

    @Test
    @DisplayName("TC-F04-02 – a customer of another company is rejected (INVALID_INPUT) and nothing is saved")
    void tcF04_02_customerOfAnotherCompanyIsRejected() {
        Customer foreign = Customer.builder().id(7L).company(Company.builder().id(2L).build()).build();
        when(customerRepository.findById(7L)).thenReturn(Optional.of(foreign));

        AppException error = assertThrows(AppException.class,
                () -> service.create(1L, 9L, request(4, LocalDateTime.now().plusDays(1))));

        assertEquals(ErrorCode.INVALID_INPUT, error.getErrorCode());
        verify(deliveryRequirementRepository, never()).save(any());
    }

    @Test
    @DisplayName("TC-F04-03 – boundary: at least 1 expected package and a deadline in the future")
    void tcF04_03_expectedPackagesAndDeadlineBoundaries() {
        assertTrue(CommitmentValidation.invalidFields(request(1, LocalDateTime.now().plusMinutes(5))).isEmpty());
        assertEquals(Set.of("expectedPackageCount", "deadline"),
                CommitmentValidation.invalidFields(request(0, LocalDateTime.now().minusMinutes(1))));
    }
}
