package fu.se184491.loadmaster_be.service.trip;

import fu.se184491.loadmaster_be.client.OptimizationSuggestClient;
import fu.se184491.loadmaster_be.client.OptimizationSuggestClient.Row;
import fu.se184491.loadmaster_be.constant.billing.AlgorithmTier;
import fu.se184491.loadmaster_be.constant.billing.SubscriptionTier;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.dto.response.trip.TripVehicleConfigResponse;
import fu.se184491.loadmaster_be.dto.response.trip.ScheduleConflict;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse.Cargo;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse.Item;
import fu.se184491.loadmaster_be.dto.response.trip.VehicleSuggestionsResponse.Reason;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.billing.CompanySubscription;
import fu.se184491.loadmaster_be.entity.billing.SubscriptionPlan;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.billing.CompanySubscriptionRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.optimization.OptimizationEntitlementService;
import fu.se184491.loadmaster_be.service.vehicle.VehiclePresenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Gợi ý xe Review 3 giai đoạn 5 (_fix/r3/gd5/thiet-ke.md mục 6, điểm 1, 2, 4). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VehicleSuggestionServiceTest {

    private static final Cargo SIX = new Cargo(6, BigDecimal.valueOf(300), BigDecimal.valueOf(6_000_000));

    // ---- ghép lớp 1 + lớp 2 (thuần) ---------------------------------------------------------------------------------

    private static TripVehicleConfigResponse config(long id, String name, int l, int w, int h, int payloadKg) {
        return new TripVehicleConfigResponse(id, name, "51C-" + id, 1L, "Loại " + id, l, w, h, w, h,
                BigDecimal.valueOf(payloadKg), null, null, null, null, null, null, null, List.of(), null);
    }

    private static VehicleSuggestionService.Candidate passing(long id, int l, int w, int h) {
        return new VehicleSuggestionService.Candidate(id, config(id, "Xe " + id, l, w, h, 3000), "AVAILABLE", false,
                List.of(), List.of());
    }

    private static VehicleSuggestionService.Candidate busy(long id) {
        return new VehicleSuggestionService.Candidate(id, config(id, "Xe " + id, 400, 200, 200, 3000), "AVAILABLE", false,
                List.of(new Reason("VEHICLE_BUSY", Map.of("tripCode", "TRIP-9"))), List.of());
    }

    private static List<String> order(VehicleSuggestionsResponse response) {
        return response.vehicles().stream().map(item -> item.vehicle().vehicleId() + ":" + item.result()).toList();
    }

    @Test
    void handBuiltCaseRecommendsTheSmallestVehicleThatFitsEverything() {
        // Cùng bài dựng tay với test Python (6 khối 100 cm): A chắc chắn không vừa, B hụt 4/6, C và D vừa đủ.
        List<VehicleSuggestionService.Candidate> candidates = List.of(
                passing(4, 400, 200, 200), passing(1, 150, 150, 150), passing(3, 300, 200, 110),
                passing(2, 250, 250, 105), busy(5));
        List<Row> rows = List.of(new Row(1, "CANNOT_FIT", 0, 6), new Row(2, "SHORT", 4, 6),
                new Row(3, "FULL", 6, 6), new Row(4, "FULL", 6, 6));

        VehicleSuggestionsResponse response = VehicleSuggestionService.compose(SIX, candidates, Optional.of(rows));

        assertThat(response.verdict()).isEqualTo("RECOMMENDED");
        assertThat(response.packingChecked()).isTrue();
        assertThat(response.recommendedVehicleId()).isEqualTo("3");
        assertThat(order(response)).containsExactly("3:RECOMMENDED", "4:FITS", "1:EXCLUDED", "2:EXCLUDED", "5:EXCLUDED");
        Item shortOne = response.vehicles().stream().filter(i -> i.vehicle().vehicleId() == 2L).findFirst().orElseThrow();
        assertThat(shortOne.selectable()).isFalse();
        assertThat(shortOne.reasons()).containsExactly(new Reason("PACKING_SHORT", Map.of("placed", 4, "total", 6)));
        Item cannot = response.vehicles().stream().filter(i -> i.vehicle().vehicleId() == 1L).findFirst().orElseThrow();
        // "Chắc chắn không vừa" có mã riêng: chưa xếp thử nên không có "xếp được 0/6".
        assertThat(cannot.reasons()).containsExactly(new Reason("PACKING_CANNOT_FIT", Map.of()));
        assertThat(cannot.placed()).isNull();
        Item busyOne = response.vehicles().get(4);
        assertThat(busyOne.reasons()).extracting(Reason::code).containsExactly("VEHICLE_BUSY");
        assertThat(busyOne.placed()).isNull();
    }

    @Test
    void noFullVehicleKeepsShortOnesSelectableAndSaysNotFound() {
        List<Row> rows = List.of(new Row(2, "SHORT", 5, 6), new Row(3, "NOT_TRIED", null, 6));

        VehicleSuggestionsResponse response = VehicleSuggestionService.compose(SIX,
                List.of(passing(2, 250, 250, 105), passing(3, 300, 200, 110)), Optional.of(rows));

        assertThat(response.verdict()).isEqualTo("NOT_FOUND");
        assertThat(response.recommendedVehicleId()).isNull();
        assertThat(order(response)).containsExactly("3:NOT_TRIED", "2:SHORT");
        assertThat(response.vehicles()).allMatch(Item::selectable);
        assertThat(response.vehicles().get(1).placed()).isEqualTo(5);
    }

    @Test
    void everyVehicleFailingLayerOneOrPackingSaysCannotFit() {
        var overloaded = new VehicleSuggestionService.Candidate(7, config(7, "Xe 7", 100, 100, 100, 50), "AVAILABLE",
                false, List.of(), List.of(new Reason("CARGO_WEIGHT_EXCEEDED", Map.of("totalKg", 300))));

        VehicleSuggestionsResponse response = VehicleSuggestionService.compose(SIX,
                List.of(overloaded, passing(1, 150, 150, 150)), Optional.of(List.of(new Row(1, "CANNOT_FIT", 0, 6))));

        assertThat(response.verdict()).isEqualTo("CANNOT_FIT");
        assertThat(response.vehicles()).noneMatch(Item::selectable);
    }

    @Test
    void noAvailableVehicleSaysNoVehicle() {
        VehicleSuggestionsResponse response = VehicleSuggestionService.compose(SIX, List.of(busy(5)), Optional.empty());

        assertThat(response.verdict()).isEqualTo("NO_VEHICLE");
    }

    @Test
    void withoutPackingCheckOnlyLayerOneDecides() {
        VehicleSuggestionsResponse response = VehicleSuggestionService.compose(SIX,
                List.of(passing(3, 300, 200, 110), passing(2, 250, 250, 105), busy(5)), Optional.empty());

        assertThat(response.verdict()).isEqualTo("UNCHECKED");
        assertThat(response.packingChecked()).isFalse();
        assertThat(order(response)).containsExactly("2:NOT_TRIED", "3:NOT_TRIED", "5:EXCLUDED");
        assertThat(response.recommendedVehicleId()).isNull();
    }

    @Test
    void smallerFirstOrdersByVolumeThenPayloadThenName() {
        var small = config(1, "B", 300, 200, 200, 2000);
        var sameVolumeLighter = config(2, "Z", 300, 200, 200, 1500);
        var sameAll = config(3, "A", 300, 200, 200, 2000);
        var big = config(4, "A", 400, 200, 200, 1000);
        List<TripVehicleConfigResponse> list = new ArrayList<>(List.of(big, small, sameAll, sameVolumeLighter));

        list.sort(VehicleSuggestionService.SMALLER_FIRST);

        assertThat(list).extracting(TripVehicleConfigResponse::vehicleId).containsExactly(2L, 3L, 1L, 4L);
        assertThat(VehicleSuggestionService.CAPACITY.compare(small, sameAll)).isZero();
    }

    // ---- dịch vụ: lớp 1 đọc DB, lời gọi OptimizeService -----------------------------------------------------------------

    @Mock TripRepository tripRepository;
    @Mock VehicleRepository vehicleRepository;
    @Mock DeliveryRequirementRepository deliveryRequirementRepository;
    @Mock DeliveryStopRepository deliveryStopRepository;
    @Mock CargoPackageRepository cargoPackageRepository;
    @Mock VehiclePresenceStore presenceStore;
    @Mock TripPackageResolver tripPackageResolver;
    @Mock CurrentUserService currentUserService;
    @Mock OptimizationSuggestClient suggestClient;
    @Mock PlatformTransactionManager transactionManager;
    // Luật gói cước thật (cùng nguồn với lúc tạo job), chỉ giả phần đọc DB.
    private final CompanySubscriptionRepository subscriptions = mock(CompanySubscriptionRepository.class);
    @Spy OptimizationEntitlementService entitlements = new OptimizationEntitlementService(subscriptions);
    @InjectMocks VehicleSuggestionService service;

    private final Company company = Company.builder().id(1L).build();

    private static VehicleType type(int l, int w, int h, int payloadKg) {
        return VehicleType.builder().id((long) l).name("Loại").innerLength(l).innerWidth(w).innerHeight(h)
                .doorWidth(w).doorHeight(h).maxPayloadKg(BigDecimal.valueOf(payloadKg)).build();
    }

    private Vehicle vehicle(long id, VehicleType type) {
        return Vehicle.builder().id(id).company(company).region(Region.I).name("Xe " + id).licensePlate("51C-" + id)
                .status(VehicleStatus.AVAILABLE).vehicleType(type).build();
    }

    private static VehiclePresenceStore.Presence at(long vehicleId, Long warehouseId) {
        return new VehiclePresenceStore.Presence(vehicleId, 1L, warehouseId,
                warehouseId == null ? "IN_TRANSIT" : "AT_WAREHOUSE", Instant.EPOCH, null, null, 1);
    }

    @BeforeEach
    void fixture() {
        when(currentUserService.getCurrentCompanyId()).thenReturn(1L);
        when(currentUserService.getCurrentUser()).thenReturn(User.builder().id(7L).company(company).region(Region.I).build());
        when(presenceStore.warehouseInRegion(101L, 1L, Region.I)).thenReturn(true);
        DeliveryRequirement requirement = DeliveryRequirement.builder().id(20L).company(company).region(Region.I)
                .expectedPackageCount(2).build();
        when(deliveryRequirementRepository.findByIdAndCompanyId(20L, 1L)).thenReturn(Optional.of(requirement));
        when(cargoPackageRepository.findIdsByRequirementId(20L)).thenReturn(List.of(31L, 32L));
        when(cargoPackageRepository.findAllById(List.of(31L, 32L))).thenReturn(List.of(box(31), box(32)));

        // 1: rảnh ở kho 101, chở được · 2: đang chạy chuyến TRIP-7 · 3: ở kho khác · 4: rảnh nhưng quá tải.
        VehicleType ok = type(400, 200, 200, 3000);
        when(vehicleRepository.findByCompanyId(eq(1L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(
                vehicle(1, ok), vehicle(2, ok), vehicle(3, ok), vehicle(4, type(400, 200, 200, 100)))));
        Trip running = Trip.builder().id(70L).tripCode("TRIP-7").vehicle(vehicle(2, ok)).build();
        when(tripRepository.findByCompanyIdAndStatus(1L, TripStatus.IN_TRANSIT)).thenReturn(List.of(running));
        when(tripRepository.findByCompanyIdAndStatus(1L, TripStatus.LOADING)).thenReturn(List.of());
        when(presenceStore.presence(anyLong(), eq(1L))).thenAnswer(call -> {
            long id = call.getArgument(0);
            return at(id, id == 3L ? 102L : 101L);
        });
    }

    private CargoPackage box(long id) {
        return CargoPackage.builder().id(id).company(company).packageCode("PK-" + id)
                .actualLength(BigDecimal.valueOf(100)).actualWidth(BigDecimal.valueOf(80))
                .actualHeight(BigDecimal.valueOf(60)).actualWeightKg(BigDecimal.valueOf(100)).build();
    }

    private static Item item(VehicleSuggestionsResponse response, long vehicleId) {
        return response.vehicles().stream().filter(i -> i.vehicle().vehicleId() == vehicleId).findFirst().orElseThrow();
    }

    @Test
    void busyAndAwayVehiclesAreExcludedWithTheirReasons() {
        VehicleSuggestionsResponse response = service.forRequirements(101L, List.of(20L), null);

        assertThat(item(response, 2).reasons()).containsExactly(new Reason("VEHICLE_BUSY", Map.of("tripCode", "TRIP-7")));
        assertThat(item(response, 3).reasons()).extracting(Reason::code).containsExactly("VEHICLE_NOT_AT_WAREHOUSE");
        assertThat(item(response, 4).reasons()).extracting(Reason::code).containsExactly("CARGO_WEIGHT_EXCEEDED");
        assertThat(List.of(item(response, 2), item(response, 3), item(response, 4))).noneMatch(Item::selectable);
        assertThat(item(response, 1).selectable()).isTrue();
        assertThat(response.cargo().count()).isEqualTo(2);
        // Cờ tắt: không gọi OptimizeService.
        verify(suggestClient, never()).suggest(any());
        assertThat(response.verdict()).isEqualTo("UNCHECKED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void flagOnAsksOptimizeServiceOnlyForVehiclesPassingLayerOne() {
        ReflectionTestUtils.setField(service, "packingReview3", true);
        when(suggestClient.suggest(any())).thenReturn(Optional.of(List.of(new Row(1, "FULL", 2, 2))));

        VehicleSuggestionsResponse response = service.forRequirements(101L, List.of(20L), null);

        ArgumentCaptor<Map<String, Object>> request = ArgumentCaptor.forClass(Map.class);
        verify(suggestClient).suggest(request.capture());
        assertThat(request.getValue()).containsEntry("company_id", 1L).containsEntry("requirement_ids", List.of(20L))
                .containsEntry("vehicle_ids", List.of(1L)).doesNotContainKey("trip_id");
        assertThat(response.verdict()).isEqualTo("RECOMMENDED");
        assertThat(response.recommendedVehicleId()).isEqualTo("1");
    }

    /** Gói gửi sang OptimizeService, của cả hai đường: khi tạo chuyến và của chuyến có sẵn. */
    @SuppressWarnings("unchecked")
    private List<Object> sentAlgorithms() {
        ReflectionTestUtils.setField(service, "packingReview3", true);
        when(suggestClient.suggest(any())).thenReturn(Optional.of(List.of(new Row(1, "FULL", 2, 2))));
        Trip trip = Trip.builder().id(10L).company(company).region(Region.I).status(TripStatus.DRAFT)
                .originWarehouse(CompanyWarehouse.builder().id(101L).build()).build();
        when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(trip));
        when(tripPackageResolver.packagesOfTrip(10L)).thenReturn(List.of(box(31), box(32)));

        assertThat(service.forRequirements(101L, List.of(20L), null).packingChecked()).isTrue();
        assertThat(service.forTrip(10L).packingChecked()).isTrue();

        ArgumentCaptor<Map<String, Object>> request = ArgumentCaptor.forClass(Map.class);
        verify(suggestClient, org.mockito.Mockito.times(2)).suggest(request.capture());
        assertThat(request.getAllValues().get(0)).containsKey("requirement_ids");
        assertThat(request.getAllValues().get(1)).containsKey("trip_id");
        return request.getAllValues().stream().map(map -> map.get("algorithm_name")).toList();
    }

    private void subscription(SubscriptionTier tier, AlgorithmTier algorithm, LocalDateTime expiresAt) {
        when(subscriptions.findAllByCompanyIdsWithPlan(List.of(1L))).thenReturn(List.of(CompanySubscription.builder()
                .company(company).startedAt(LocalDateTime.now().minusDays(30)).expiresAt(expiresAt)
                .plan(SubscriptionPlan.builder().tier(tier).algorithmTier(algorithm).active(true).build()).build()));
    }

    @ParameterizedTest
    @CsvSource({"BASIC, EP_DBLF", "PRO, EP_DBLF_GA", "ULTIMATE, EP_DBLF_GA_AI"})
    void packingCheckUsesTheAlgorithmOfTheCompanyPackage(SubscriptionTier tier, AlgorithmTier algorithm) {
        subscription(tier, algorithm, LocalDateTime.now().plusDays(1));

        assertThat(sentAlgorithms()).containsExactly(algorithm.name(), algorithm.name());
    }

    @Test
    void expiredPackageIsTriedAsBasic() {
        subscription(SubscriptionTier.ULTIMATE, AlgorithmTier.EP_DBLF_GA_AI, LocalDateTime.now().minusMinutes(1));

        assertThat(sentAlgorithms()).containsExactly("EP_DBLF", "EP_DBLF");
    }

    @Test
    void companyWithoutAPackageIsTriedAsBasic() {
        assertThat(sentAlgorithms()).containsExactly("EP_DBLF", "EP_DBLF");
    }

    @Test
    void misconfiguredPackageIsTriedAsBasic() {
        subscription(SubscriptionTier.BASIC, AlgorithmTier.EP_DBLF_GA_AI, LocalDateTime.now().plusDays(1));

        assertThat(sentAlgorithms()).containsExactly("EP_DBLF", "EP_DBLF");
    }

    @Test
    void failingToReadThePackageNeverBreaksTheSuggestion() {
        when(subscriptions.findAllByCompanyIdsWithPlan(any())).thenThrow(new IllegalStateException("db"));

        assertThat(sentAlgorithms()).containsExactly("EP_DBLF", "EP_DBLF");
    }

    @Test
    void packingCheckIsSkippedWhileTwoOthersAreRunning() {
        // Mỗi lời gọi xếp thử giữ một kết nối DB (open-in-view) tới 20 s, pool chỉ 5: lời gọi thứ ba không chờ mà rơi về lớp 1.
        ReflectionTestUtils.setField(service, "packingReview3", true);
        java.util.concurrent.Semaphore slots =
                (java.util.concurrent.Semaphore) ReflectionTestUtils.getField(service, "packingSlots");
        assertThat(slots.tryAcquire(2)).isTrue();
        try {
            VehicleSuggestionsResponse response = service.forRequirements(101L, List.of(20L), null);

            verify(suggestClient, never()).suggest(any());
            assertThat(response.packingChecked()).isFalse();
            assertThat(response.verdict()).isEqualTo("UNCHECKED");
            assertThat(item(response, 1).selectable()).isTrue();
        } finally {
            slots.release(2);
        }
        when(suggestClient.suggest(any())).thenReturn(Optional.of(List.of(new Row(1, "FULL", 2, 2))));
        assertThat(service.forRequirements(101L, List.of(20L), null).packingChecked()).isTrue();
        assertThat(slots.availablePermits()).isEqualTo(2);
    }

    @Test
    void optimizeServiceErrorFallsBackToLayerOne() {
        ReflectionTestUtils.setField(service, "packingReview3", true);
        when(suggestClient.suggest(any())).thenReturn(Optional.empty());

        VehicleSuggestionsResponse response = service.forRequirements(101L, List.of(20L), null);

        assertThat(response.packingChecked()).isFalse();
        assertThat(response.verdict()).isEqualTo("UNCHECKED");
        assertThat(item(response, 1).result()).isEqualTo("NOT_TRIED");
        assertThat(item(response, 1).selectable()).isTrue();
    }

    @Test
    void requirementOfAnotherCompanyIsNotFound() {
        assertThatThrownBy(() -> service.forRequirements(101L, List.of(99L), null))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
    }

    @Test
    void duplicateOrEmptyRequirementListIsInvalid() {
        assertThatThrownBy(() -> service.forRequirements(101L, List.of(20L, 20L), null))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        assertThatThrownBy(() -> service.forRequirements(101L, List.of(), null))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
    }

    @Test
    void tripSuggestionsSendTheTripAndMarkTheCurrentVehicle() {
        ReflectionTestUtils.setField(service, "packingReview3", true);
        Trip trip = Trip.builder().id(10L).company(company).region(Region.I).status(TripStatus.DRAFT)
                .vehicle(vehicle(4, type(400, 200, 200, 100)))
                .originWarehouse(CompanyWarehouse.builder().id(101L).build()).build();
        when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(trip));
        when(tripPackageResolver.packagesOfTrip(10L)).thenReturn(List.of(box(31), box(32)));
        when(suggestClient.suggest(any())).thenReturn(Optional.of(List.of(new Row(1, "FULL", 2, 2))));

        VehicleSuggestionsResponse response = service.forTrip(10L);

        verify(suggestClient).suggest(org.mockito.ArgumentMatchers.argThat(map -> Long.valueOf(10L).equals(map.get("trip_id"))
                && !map.containsKey("requirement_ids")));
        assertThat(item(response, 4).current()).isTrue();
        assertThat(item(response, 4).result()).isEqualTo("EXCLUDED");
        assertThat(response.recommendedVehicleId()).isEqualTo("1");
    }

    @Test
    void tripAlreadyLoadingCannotAskForSuggestions() {
        Trip trip = Trip.builder().id(10L).company(company).region(Region.I).status(TripStatus.LOADING).build();
        when(tripRepository.findByIdAndCompanyId(10L, 1L)).thenReturn(Optional.of(trip));

        assertThatThrownBy(() -> service.forTrip(10L)).isInstanceOfSatisfying(AppException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.TRIP_NOT_EDITABLE));
    }

    // ---- Xe trùng lịch: xếp sau xe rảnh, vẫn chọn được ------------------------------------------------------------------

    private static final LocalDateTime EIGHT = LocalDateTime.of(2027, 1, 5, 8, 0);

    private static VehicleSuggestionService.Candidate conflicting(long id, int l, int w, int h) {
        return new VehicleSuggestionService.Candidate(id, config(id, "Xe " + id, l, w, h, 1000), "AVAILABLE", false,
                List.of(), List.of(), new VehicleScheduleConflicts.Schedule(
                        List.of(new ScheduleConflict("TRIP-9", EIGHT)), List.of()));
    }

    @Test
    void conflictingVehicleIsNeverRecommendedWhileAFreeVehicleFits() {
        VehicleSuggestionsResponse response = VehicleSuggestionService.compose(SIX,
                List.of(conflicting(1, 300, 200, 200), passing(2, 400, 200, 200), passing(3, 500, 200, 200)),
                Optional.of(List.of(new Row(1, "FULL", 6, 6), new Row(2, "FULL", 6, 6), new Row(3, "FULL", 6, 6))));

        assertThat(response.recommendedVehicleId()).isEqualTo("2");
        assertThat(response.vehicles()).extracting(i -> i.vehicle().vehicleId()).containsExactly(2L, 3L, 1L);
        assertThat(item(response, 1).result()).isNotIn("RECOMMENDED", "EXCLUDED");
        assertThat(item(response, 1).scheduleConflicts()).containsExactly(new ScheduleConflict("TRIP-9", EIGHT));
        assertThat(item(response, 2).scheduleConflicts()).isEmpty();
    }

    @Test
    void everyFittingVehicleConflictingStillRecommendsTheSmallest() {
        VehicleSuggestionsResponse response = VehicleSuggestionService.compose(SIX,
                List.of(conflicting(2, 400, 200, 200), conflicting(1, 300, 200, 200)),
                Optional.of(List.of(new Row(1, "FULL", 6, 6), new Row(2, "FULL", 6, 6))));

        assertThat(response.recommendedVehicleId()).isEqualTo("1");
        assertThat(item(response, 1).scheduleConflicts()).extracting(ScheduleConflict::tripCode)
                .containsExactly("TRIP-9");
    }

    @Test
    void departureTimeBringsTheOtherTripsOfTheVehicle() {
        when(tripRepository.findByCompanyIdAndStatus(1L, TripStatus.PLANNED)).thenReturn(List.of(
                Trip.builder().id(50L).tripCode("TRIP-50").status(TripStatus.PLANNED)
                        .vehicle(vehicle(1, type(600, 200, 200, 3000))).departureTime(EIGHT.withHour(14)).build()));
        when(tripRepository.findByCompanyIdAndStatus(1L, TripStatus.DRAFT)).thenReturn(List.of(
                Trip.builder().id(51L).tripCode("TRIP-51").status(TripStatus.DRAFT)
                        .vehicle(vehicle(1, type(600, 200, 200, 3000))).build()));

        Item item = item(service.forRequirements(101L, List.of(20L), EIGHT), 1);

        assertThat(item.scheduleConflicts()).containsExactly(new ScheduleConflict("TRIP-50", EIGHT.withHour(14)));
        assertThat(item.scheduleUnknown()).containsExactly("TRIP-51");
        assertThat(item.result()).isNotEqualTo("EXCLUDED");
    }

    @Test
    void withoutDepartureTimeNoScheduleIsRead() {
        Item item = item(service.forRequirements(101L, List.of(20L), null), 1);

        assertThat(item.scheduleConflicts()).isEmpty();
        assertThat(item.scheduleUnknown()).isEmpty();
        verify(tripRepository, never()).findByCompanyIdAndStatus(1L, TripStatus.PLANNED);
        verify(tripRepository, never()).findByCompanyIdAndStatus(1L, TripStatus.DRAFT);
    }
}
