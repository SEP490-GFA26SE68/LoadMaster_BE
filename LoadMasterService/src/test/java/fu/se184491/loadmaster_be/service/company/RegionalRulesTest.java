package fu.se184491.loadmaster_be.service.company;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.payroll.RegionalRate;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.repository.payroll.MinimumWageRepository;
import fu.se184491.loadmaster_be.repository.payroll.RegionalRateRepository;
import fu.se184491.loadmaster_be.service.payroll.MinimumWageFixture;
import fu.se184491.loadmaster_be.service.payroll.RegionalDraftService;
import fu.se184491.loadmaster_be.service.payroll.impl.RegionalRateServiceImpl;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RegionalRulesTest {
    @Test void resetPreservesHistoryAndStopsInheritedRates() {
        var repo = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repo, MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var month = LocalDate.of(Math.max(2028, LocalDate.now().getYear()+1),1,1);
        var prior = new RegionalRate();
        prior.setEffectiveFrom(month.minusMonths(1));
        prior.setMonthly(BigDecimal.valueOf(9000000));
        prior.setHourly(BigDecimal.valueOf(40000));
        when(repo.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                eq(7L), eq(Region.I), any())).thenReturn(Optional.of(prior));
        when(repo.findByCompanyId(7L)).thenReturn(List.of(prior));
        rates.reset(7L, month);
        assertEquals(prior.getMonthly(), rates.base(7L, Region.I, month.minusMonths(1), BigDecimal.ZERO));
        assertEquals(BigDecimal.valueOf(5700000), rates.base(7L, Region.I, month, BigDecimal.ZERO));
        assertEquals(BigDecimal.valueOf(27400), rates.hourly(7L, Region.I, month, BigDecimal.ZERO));
        when(repo.hasLockedPayroll(7L,month)).thenReturn(true);
        assertThrows(AppException.class, () -> rates.reset(7L, month));
    }

    @Test void distinguishesMissingWagesFromInvalidMonth() {
        var rates = new RegionalRateServiceImpl(mock(RegionalRateRepository.class), mock(MinimumWageRepository.class), org.mockito.Mockito.mock(RegionalDraftService.class));
        var month = LocalDate.of(2026, 12, 1);
        assertEquals("PAYROLL_MINIMUM_WAGE_MISSING", assertThrows(AppException.class,
                () -> rates.settings(7L, month)).getErrorCode().name());
        assertEquals("PAYROLL_INVALID_PERIOD", assertThrows(AppException.class,
                () -> rates.settings(7L, month.plusDays(1))).getErrorCode().name());
    }

    @Test void sameSalaryValidInDecemberButBelowJanuaryMinimum() {
        var rates = new RegionalRateServiceImpl(mock(RegionalRateRepository.class), MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var december = LocalDate.of(2026,12,1);
        var salary = BigDecimal.valueOf(5500000);
        rates.validateIndividualSalary(7L, Region.I, december, BigDecimal.ZERO, salary);
        var error = assertThrows(AppException.class, () -> rates.validateIndividualSalary(
                7L, Region.I, december.plusMonths(1), BigDecimal.ZERO, salary));
        assertEquals("01/2027", ((java.util.Map<?,?>) error.getDetails()).get("month"));
        rates.validateIndividualSalary(7L, Region.I, december.plusMonths(1), BigDecimal.ZERO, BigDecimal.valueOf(5700000));
    }

    @Test void hourlyOverrideRespectsTenantAndRisingFloor() {
        var repo = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repo, MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var month = LocalDate.of(Math.max(2028, LocalDate.now().getYear()+1),1,1);
        var salary = BigDecimal.valueOf(7000000);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThrows(AppException.class, () -> rates.set(7L, Region.I, month, salary, BigDecimal.valueOf(27399)));
        assertThrows(AppException.class, () -> rates.set(7L, Region.I, month, salary, new BigDecimal("35000.5")));
        rates.set(7L, Region.I, month, salary, BigDecimal.valueOf(35000));
        var saved = ArgumentCaptor.forClass(RegionalRate.class);
        verify(repo).save(saved.capture());
        when(repo.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                7L, Region.I, month)).thenReturn(Optional.of(saved.getValue()));
        assertEquals(BigDecimal.valueOf(35000), rates.settings(7L, month).getFirst().hourly());
        assertEquals(BigDecimal.valueOf(27400), rates.hourly(8L, Region.I, month, BigDecimal.ZERO));
        saved.getValue().setHourly(BigDecimal.valueOf(25500));
        assertEquals(BigDecimal.valueOf(27400), rates.hourly(7L, Region.I, month, BigDecimal.ZERO));
    }

    @Test void currentMonthIsEditableUntilAnyPayrollIsLocked() {
        var repo = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repo, MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var month = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).withDayOfMonth(1);
        var amount = BigDecimal.valueOf(8000000);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        assertEquals(amount, rates.set(7L, Region.I, month, amount));
        var row = new RegionalRate();
        row.setEffectiveFrom(month);
        row.setMonthly(amount);
        when(repo.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                7L, Region.I, month)).thenReturn(Optional.of(row));
        rates.delete(7L, Region.I, month);
        verify(repo).delete(row);
        assertThrows(AppException.class, () -> rates.set(7L, Region.I, month.minusMonths(1), amount));
        when(repo.hasLockedPayroll(7L, month)).thenReturn(true);
        assertTrue(rates.settings(7L, month).getFirst().locked());
        assertFalse(rates.settings(8L, month).getFirst().locked());
        assertThrows(AppException.class, () -> rates.set(7L, Region.I, month, amount));
        assertThrows(AppException.class, () -> rates.delete(7L, Region.I, month));
    }

    @Test void settingsShowSourceAndOnlyDeleteExactFutureVersionInCurrentCompany() {
        var repo = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repo, MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var date = LocalDate.of(Math.max(2028, LocalDate.now().getYear() + 1), 1, 1);
        var row = new RegionalRate();
        row.setCompanyId(7L);
        row.setRegion(Region.II);
        row.setEffectiveFrom(date);
        row.setMonthly(BigDecimal.valueOf(6000000));
        when(repo.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                eq(7L), eq(Region.II), any())).thenReturn(Optional.of(row));
        var settings = rates.settings(7L, date.plusMonths(1));
        assertEquals(4, settings.size());
        var second = settings.stream().filter(r -> r.region() == Region.II).findFirst().orElseThrow();
        assertEquals(date, second.effectiveFrom());
        assertEquals(BigDecimal.valueOf(5080000), second.minimumMonthly());
        assertEquals(row.getMonthly(), second.monthly());
        assertTrue(rates.settings(8L, date).stream().allMatch(r ->
                r.effectiveFrom() == null && r.monthly().equals(r.minimumMonthly())));
        assertThrows(AppException.class, () -> rates.delete(7L, Region.II, date.plusMonths(1)));
        assertThrows(AppException.class, () -> rates.delete(8L, Region.II, date));
        assertThrows(AppException.class, () -> rates.delete(7L, Region.II, LocalDate.now().withDayOfMonth(1)));
        assertThrows(AppException.class, () -> rates.delete(7L, Region.II, date.plusDays(1)));
        verify(repo, never()).delete(any());
        rates.delete(7L, Region.II, date);
        verify(repo).delete(row);
    }

    @Test void usesDestinationOfLatestCompletedTripWithoutGps() {
        var now = LocalDateTime.of(2027,1,1,8,0);
        var driver = User.builder().id(3L).region(Region.II).build();
        var warehouse = CompanyWarehouse.builder().region(Region.I).isActive(true)
                .latitude(BigDecimal.TEN).longitude(BigDecimal.ONE).build();
        var trip = Trip.builder().driver(driver).destinationWarehouse(warehouse).region(Region.II)
                .completedAt(now).status(TripStatus.DELIVERED).build();
        var older = Trip.builder().driver(driver).completedAt(now.minusHours(2)).status(TripStatus.DELIVERED)
                .destinationWarehouse(CompanyWarehouse.builder().region(Region.IV).isActive(true).build()).build();
        assertEquals(Region.I, RegionalRules.claimRegion(List.of(trip, older), driver));
        warehouse.setActive(false);
        assertNull(RegionalRules.claimRegion(List.of(trip, older), driver));
        warehouse.setActive(true);
        trip.setStatus(TripStatus.IN_TRANSIT);
        assertNull(RegionalRules.claimRegion(List.of(trip), driver));
    }

    @Test void increaseOverridesAnOlderCompanyRateAndKeepsHistoricalHours() {
        var repo = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repo, MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var row = new RegionalRate();
        row.setMonthly(BigDecimal.valueOf(5500000));
        row.setEffectiveFrom(LocalDate.of(2026, 12, 1));
        when(repo.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                eq(7L), eq(Region.I), any())).thenReturn(Optional.of(row));
        var december = rates.settings(7L, row.getEffectiveFrom()).getFirst();
        var january = rates.settings(7L, row.getEffectiveFrom().plusMonths(1)).getFirst();
        assertEquals(BigDecimal.valueOf(5500000), december.monthly());
        assertEquals(25500, december.minimumHourly());
        assertEquals(27400, january.minimumHourly());
        assertEquals(BigDecimal.valueOf(5700000), january.monthly());
        assertEquals(january.monthly(), rates.base(7L, Region.I, LocalDate.of(2027, 1, 1), BigDecimal.ZERO));
    }

    @Test void oldPeriodsAndSalaryOverrides() {
        var rates = new RegionalRateServiceImpl(mock(RegionalRateRepository.class), MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var date = LocalDate.of(2027,1,1);
        assertEquals(BigDecimal.TEN, rates.base(1L, Region.I, date.minusMonths(13), BigDecimal.TEN));
        assertEquals(BigDecimal.valueOf(5310000), rates.base(1L, Region.I, date.minusMonths(1), BigDecimal.TEN));
        assertEquals(BigDecimal.valueOf(5700000), rates.base(1L, Region.I, date, BigDecimal.TEN));
        assertThrows(AppException.class, () -> rates.set(1L, Region.I, date, BigDecimal.ONE));
    }

    @Test void managerRateIsScopedToCompanyRegionAndMonth() {
        var repository = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repository, MinimumWageFixture.history(), org.mockito.Mockito.mock(RegionalDraftService.class));
        var date = LocalDate.of(Math.max(2028, LocalDate.now().getYear() + 1), 1, 1);
        var custom = BigDecimal.valueOf(6400000);
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertEquals(custom, rates.set(7L, Region.II, date, custom));
        var saved = ArgumentCaptor.forClass(
                RegionalRate.class);
        verify(repository).save(saved.capture());
        assertEquals(7L, saved.getValue().getCompanyId());
        assertEquals(Region.II, saved.getValue().getRegion());
        assertEquals(date, saved.getValue().getEffectiveFrom());
        when(repository.findFirstByCompanyIdAndRegionAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
                7L, Region.II, date)).thenReturn(Optional.of(saved.getValue()));
        assertEquals(custom, rates.list(7L, date).get(Region.II));
        var oldRate = BigDecimal.valueOf(9000000);
        assertEquals(custom, rates.base(7L, Region.II, date, oldRate));
        assertEquals(BigDecimal.valueOf(5080000), rates.base(8L, Region.II, date, oldRate));
        assertEquals(BigDecimal.valueOf(5080000), rates.base(7L, Region.II, date.minusMonths(1), oldRate));
        assertEquals(BigDecimal.valueOf(5080000), rates.list(8L, date).get(Region.II));
        assertEquals(BigDecimal.valueOf(5080000), rates.list(7L, date.minusMonths(1)).get(Region.II));
    }
}
