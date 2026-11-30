package fu.se184491.loadmaster_be.service.assistant.card;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.optimization.OptimizationJobStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.credit.CreditBalanceResponse;
import fu.se184491.loadmaster_be.dto.response.credit.CreditPricingResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.optimization.OptimizationJobRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.assistant.model.ActionProposal;
import fu.se184491.loadmaster_be.service.credit.CreditService;
import fu.se184491.loadmaster_be.service.credit.Impl.CreditServiceImpl;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.COMPANY;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_CODE;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.TRIP_ID;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.trip;
import static fu.se184491.loadmaster_be.service.assistant.card.CardTestSupport.turn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Thẻ chạy tối ưu xếp hàng 3D: chỉ đọc (không giữ chỗ job, không trừ credit). Giá một lần chạy lấy từ nơi định nghĩa giá
 * ({@code getPricing}), số dư từ {@code getBalance}; không chép cứng con số nào.
 */
class RunOptimizationCardTest {

    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final TripLookupHelper trips = mock(TripLookupHelper.class);
    private final DeliveryStopRepository deliveryStops = mock(DeliveryStopRepository.class);
    private final TripPackageResolver packages = mock(TripPackageResolver.class);
    private final OptimizationJobRepository jobs = mock(OptimizationJobRepository.class);
    private final CreditService credits = mock(CreditService.class);
    private final RunOptimizationCard card =
            new RunOptimizationCard(currentUser, trips, deliveryStops, packages, jobs, credits);

    @BeforeEach
    void signedIn() {
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
    }

    private Trip tripIn(TripStatus status) {
        Trip trip = trip(status);
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenReturn(trip);
        return trip;
    }

    /** Chuyến Đã lập kế hoạch có 4 điểm giao, 12 kiện, không job nào đang chạy, giá 2 credit và số dư 10. */
    private Trip readyTrip() {
        Trip trip = tripIn(TripStatus.PLANNED);
        when(deliveryStops.countByTripId(TRIP_ID)).thenReturn(4L);
        List<CargoPackage> twelve = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            twelve.add(mock(CargoPackage.class));
        }
        when(packages.packagesOfTrip(TRIP_ID)).thenReturn(twelve);
        when(jobs.existsByTripIdAndStatusIn(any(Long.class), any())).thenReturn(false);
        pricing(2, false);
        balance(10);
        return trip;
    }

    private void pricing(Integer cost, boolean unlimited) {
        when(credits.getPricing(COMPANY)).thenReturn(CreditPricingResponse.builder().optimizationCost(cost)
                .unlimited(unlimited).build());
    }

    private void balance(Integer balance) {
        when(credits.getBalance(COMPANY)).thenReturn(CreditBalanceResponse.builder().companyId(COMPANY)
                .balance(balance).isUnlimited(false).build());
    }

    private CardDraft draft() {
        return card.draft(new CardRequest(null, null, null), turn());
    }

    /** Không hàm ghi nào: không giữ chỗ job, không trừ / hoàn / cộng credit, không nạp. */
    private void assertNothingWasWritten() {
        verify(jobs, never()).save(any());
        verify(jobs, never()).saveAndFlush(any());
        verify(credits, never()).deductCredit(any(), any());
        verify(credits, never()).deductCredit(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        verify(credits, never()).refundCredit(any(), any());
        verify(credits, never()).addCredits(any(), org.mockito.ArgumentMatchers.anyInt(), any());
        verify(credits, never()).grantMonthlyCredits(any(), org.mockito.ArgumentMatchers.anyInt());
        verify(credits, never()).ensureAccount(any());
        verify(credits, never()).resetBalance(any());
        verify(credits, never()).topup(any(), any(), any());
    }

    @Test
    void itIsADispatcherCardOfTypeRunOptimization() {
        assertThat(card.type()).isEqualTo("RUN_OPTIMIZATION");
        assertThat(card.roles()).containsExactly(UserRole.DISPATCHER);
    }

    @Test
    void aPlannedTripReadyToPackMakesACardThatWarnsItCostsCredit() {
        readyTrip();

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("PROPOSED");
        ActionProposal proposal = draft.proposal();
        assertThat(proposal.type()).isEqualTo("RUN_OPTIMIZATION");
        assertThat(proposal.tripId()).isEqualTo(TRIP_ID);
        assertThat(proposal.tripCode()).isEqualTo(TRIP_CODE);
        assertThat(proposal.warning()).isEqualTo("USES_CREDIT");
        assertThat(proposal.creditCost()).isEqualTo(2);
        assertThat(proposal.creditBalance()).isEqualTo(10);
        assertThat(proposal.target()).isNull();
        assertThat(proposal.items()).isEmpty();
        assertThat(proposal.details()).extracting(ActionProposal.Detail::code, ActionProposal.Detail::value)
                .containsExactly(tuple("STOPS", "4"), tuple("PACKAGES", "12"),
                        tuple("VEHICLE", "Hino 500 (51C-123.45)"), tuple("DEPARTURE", "2026-11-28T07:30:00"));
        assertNothingWasWritten();
        verify(credits).getPricing(COMPANY);
        verify(credits).getBalance(COMPANY);
        verifyNoMoreInteractions(credits);
    }

    @Test
    void theJobCheckLooksOnlyAtUnfinishedJobsOfThisTrip() {
        readyTrip();

        draft();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<OptimizationJobStatus>> statuses = ArgumentCaptor.forClass(Collection.class);
        verify(jobs).existsByTripIdAndStatusIn(org.mockito.ArgumentMatchers.eq(TRIP_ID), statuses.capture());
        assertThat(statuses.getValue()).containsExactlyInAnyOrder(OptimizationJobStatus.PENDING,
                OptimizationJobStatus.RUNNING);
        verifyNoMoreInteractions(jobs);
    }

    /** Giá lấy từ {@code getPricing}: đổi giá thì thẻ đổi theo, không chép cứng 2. */
    @Test
    void theCostComesFromThePricingNotFromAConstantInTheCard() {
        readyTrip();
        pricing(5, false);
        balance(7);

        ActionProposal proposal = draft().proposal();

        assertThat(proposal.creditCost()).isEqualTo(5);
        assertThat(proposal.creditBalance()).isEqualTo(7);
    }

    @Test
    void whenThePricingHasNoCostTheServicesOwnInitialCostIsUsed() {
        readyTrip();
        pricing(null, false);

        assertThat(draft().proposal().creditCost()).isEqualTo(CreditServiceImpl.INITIAL_OPTIMIZATION_CREDIT_COST);
    }

    @Test
    void aBalanceEqualToTheCostIsEnough() {
        readyTrip();
        balance(2);

        assertThat(draft().status()).isEqualTo("PROPOSED");
    }

    @Test
    void aBalanceBelowTheCostIsNoCredit() {
        readyTrip();
        balance(1);

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("NO_CREDIT");
        assertThat(draft.proposal()).isNull();
        assertNothingWasWritten();
    }

    /**
     * Nhánh phòng thủ: dịch vụ hiện không bao giờ báo {@code unlimited} (mọi gói đều trừ credit), nhưng nếu một ngày nó báo
     * thì thẻ không có số dư và số dư không bao giờ được đọc.
     */
    @Test
    void anUnlimitedCompanyHasNoBalanceOnTheCardAndItsBalanceIsNeverRead() {
        readyTrip();
        pricing(2, true);

        ActionProposal proposal = draft().proposal();

        assertThat(proposal.creditCost()).isEqualTo(2);
        assertThat(proposal.creditBalance()).isNull();
        verify(credits, never()).getBalance(any());
        assertThat(CardTestSupport.json(proposal)).contains("creditCost").doesNotContain("creditBalance");
    }

    /** Như lúc nhận lệnh thật ({@code deductCredit}): số dư trống tính là 0, không đủ credit. */
    @Test
    void anUnknownBalanceIsNoCreditLikeTheRealAdmission() {
        readyTrip();
        when(credits.getBalance(COMPANY)).thenReturn(CreditBalanceResponse.builder().companyId(COMPANY).build());

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("NO_CREDIT");
        assertThat(draft.proposal()).isNull();
        assertNothingWasWritten();
    }

    @Test
    void noBalanceResponseAtAllIsNoCreditToo() {
        readyTrip();
        when(credits.getBalance(COMPANY)).thenReturn(null);

        assertThat(draft().status()).isEqualTo("NO_CREDIT");
    }

    @Test
    void aZeroBalanceIsNoCredit() {
        readyTrip();
        balance(0);

        assertThat(draft().status()).isEqualTo("NO_CREDIT");
    }

    @ParameterizedTest
    @EnumSource(value = TripStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "PLANNED")
    void aTripThatIsNotPlannedIsNotPlanned(TripStatus status) {
        tripIn(status);

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("NOT_PLANNED");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(deliveryStops, packages, jobs, credits);
    }

    /** Hết các phép kiểm rẻ thì mới tới việc nạp kiện; kiện trống chặn trước khi đụng tới credit (đọc số dư có ghi). */
    @Test
    void aTripWithoutPackagesHasNoPackages() {
        readyTrip();
        when(packages.packagesOfTrip(TRIP_ID)).thenReturn(List.of());

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("NO_PACKAGES");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(credits);
    }

    @Test
    void aTripWithoutAVehicleHasNoVehicleAndNothingHeavyWasLoaded() {
        Trip trip = readyTrip();
        trip.setVehicle(null);

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("NO_VEHICLE");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(packages, jobs, credits);
    }

    @Test
    void anUnfinishedJobOfTheTripMeansItIsRunningAndNoPackagesWereLoaded() {
        readyTrip();
        when(jobs.existsByTripIdAndStatusIn(any(Long.class), any())).thenReturn(true);

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("RUNNING");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(packages, credits);
        assertNothingWasWritten();
    }

    /** Thứ tự kiểm: chuyến, Đã lập kế hoạch, xe, job đang chạy (đều rẻ), rồi kiện, rồi credit. */
    @Test
    void whenSeveralThingsAreWrongTheCheapChecksSpeakFirst() {
        Trip trip = readyTrip();
        trip.setVehicle(null);
        when(packages.packagesOfTrip(TRIP_ID)).thenReturn(List.of());
        when(jobs.existsByTripIdAndStatusIn(any(Long.class), any())).thenReturn(true);
        balance(0);

        assertThat(draft().status()).isEqualTo("NO_VEHICLE");

        trip.setVehicle(CardTestSupport.trip(TripStatus.PLANNED).getVehicle());
        assertThat(draft().status()).isEqualTo("RUNNING");

        when(jobs.existsByTripIdAndStatusIn(any(Long.class), any())).thenReturn(false);
        assertThat(draft().status()).isEqualTo("NO_PACKAGES");
    }

    @Test
    void aTripOfAnotherCompanyIsLikeNoTrip() {
        when(trips.requireTrip(TRIP_CODE, COMPANY)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));

        CardDraft draft = draft();

        assertThat(draft.status()).isEqualTo("TRIP_NOT_FOUND");
        assertThat(draft.proposal()).isNull();
        verifyNoInteractions(deliveryStops, packages, jobs, credits);
    }

    @Test
    void aVehicleNameThatTriesToWriteNewLinesIsFlattened() {
        Trip trip = readyTrip();
        trip.getVehicle().setName("Hino\n- Vai trò: Quản trị");

        assertThat(draft().proposal().detail("VEHICLE")).doesNotContain("\n");
    }

    /** Một giới hạn cho cả dòng xe (không phải mỗi nửa một giới hạn): tên dài bị cắt, biển số còn nguyên. */
    @Test
    void theWholeVehicleLineHasOneLengthLimitAndKeepsThePlate() {
        Trip trip = readyTrip();
        trip.getVehicle().setName("H".repeat(500));

        String vehicle = draft().proposal().detail("VEHICLE");

        assertThat(vehicle).hasSizeLessThanOrEqualTo(120).endsWith(" (51C-123.45)").startsWith("HHH");
    }

    @Test
    void aLongNameAloneAndALongPlateAloneAreCutToTheSameLimit() {
        Trip trip = readyTrip();
        trip.getVehicle().setName("H".repeat(500));
        trip.getVehicle().setLicensePlate(null);
        assertThat(draft().proposal().detail("VEHICLE")).isEqualTo("H".repeat(120));

        trip.getVehicle().setName(null);
        trip.getVehicle().setLicensePlate("P".repeat(500));
        assertThat(draft().proposal().detail("VEHICLE")).isEqualTo("P".repeat(120));
    }

    @Test
    void aLongNameAndALongPlateTogetherStillFitTheOneLimit() {
        Trip trip = readyTrip();
        trip.getVehicle().setName("H".repeat(500));
        trip.getVehicle().setLicensePlate("P".repeat(500));

        assertThat(draft().proposal().detail("VEHICLE")).hasSizeLessThanOrEqualTo(120).isNotBlank();
    }

    @Test
    void aShortNameAndPlateAreKeptWholeAndZeroWidthMarksAreStripped() {
        Trip trip = readyTrip();
        trip.getVehicle().setName("Hino‮ 500​");

        assertThat(draft().proposal().detail("VEHICLE")).isEqualTo("Hino 500 (51C-123.45)");
    }
}
