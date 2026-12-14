package fu.se184491.loadmaster_be.service.company;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.payroll.RegionalRate;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.repository.payroll.RegionalRateRepository;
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
    @Test void settingsShowSourceAndOnlyDeleteExactFutureVersionInCurrentCompany() {
        var repo = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repo);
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

    @Test void oldPeriodsAndSalaryOverrides() {
        var rates = new RegionalRateServiceImpl(mock(RegionalRateRepository.class));
        var date = LocalDate.of(2027,1,1);
        assertEquals(BigDecimal.TEN, rates.base(1L, Region.I, date.minusMonths(1), BigDecimal.TEN));
        assertEquals(BigDecimal.valueOf(5700000), rates.base(1L, Region.I, date, BigDecimal.TEN));
        assertThrows(AppException.class, () -> rates.set(1L, Region.I, date, BigDecimal.ONE));
    }

    @Test void managerRateIsScopedToCompanyRegionAndMonth() {
        var repository = mock(RegionalRateRepository.class);
        var rates = new RegionalRateServiceImpl(repository);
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
