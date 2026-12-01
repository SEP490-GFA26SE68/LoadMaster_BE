package fu.se184491.loadmaster_be.service.driver.proof;

import fu.se184491.loadmaster_be.constant.driver.ProofFileKind;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.driver.DeliveryProofResponse;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.driver.DriverService;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeliveryProofServiceTest {

    @Mock private DeliveryProofStore store;
    @Mock private DriverService driverService;
    @Mock private CurrentUserService currentUserService;
    @Mock private TripLookupHelper tripLookupHelper;
    @Mock private TripStatusService tripStatusService;
    @Mock private DeliveryStopRepository deliveryStopRepository;
    @Mock private AuditLogRepository auditLogRepository;
    @InjectMocks private DeliveryProofService service;

    private Trip trip;
    private DeliveryStop stop;

    @BeforeEach
    void setUp() {
        Company company = Company.builder().id(1L).build();
        User driver = User.builder().id(8L).company(company).fullName("Tài xế A").build();
        trip = Trip.builder().id(10L).tripCode("TRIP-10").company(company).driver(driver).status(TripStatus.IN_TRANSIT).build();
        stop = DeliveryStop.builder().id(30L).trip(trip).stopSequence(1).stopName("Biên Hoà")
                .status(DeliveryStopStatus.ARRIVED).actualArrival(LocalDateTime.of(2026, 12, 1, 9, 0)).build();
        lenient().when(store.available()).thenReturn(true);
        lenient().when(currentUserService.getCurrentUser()).thenReturn(driver);
        lenient().when(currentUserService.getCurrentCompanyId()).thenReturn(1L);
        lenient().when(deliveryStopRepository.findById(30L)).thenReturn(Optional.of(stop));
        lenient().when(driverService.requireOwnTrip("10")).thenReturn(trip);
        lenient().when(tripStatusService.lockForTransition(10L, stop)).thenReturn(trip);
    }

    private static MultipartFile jpeg(int size) {
        byte[] content = Arrays.copyOf(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}, size);
        return new MockMultipartFile("photos", "anh.jpg", "image/jpeg", content);
    }

    private static MultipartFile png(int size) {
        byte[] content = Arrays.copyOf(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, size);
        return new MockMultipartFile("signature", "ky.png", "application/octet-stream", content);
    }

    private void refused(ErrorCode code, List<MultipartFile> photos, MultipartFile signature) {
        assertThatThrownBy(() -> service.save(30L, "Chị Lan", photos, signature))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
        verify(store, never()).replace(any(), anyList());
        verify(auditLogRepository, never()).save(any());
    }

    @Test
    void savesPhotosThenSignatureForTheDriversOwnArrivedStop() {
        service.save(30L, "  Chị Lan ", List.of(jpeg(100), jpeg(200)), png(50));

        ArgumentCaptor<DeliveryProofStore.NewProof> proof = ArgumentCaptor.forClass(DeliveryProofStore.NewProof.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DeliveryProofStore.NewFile>> files = ArgumentCaptor.forClass(List.class);
        var order = inOrder(tripStatusService, store);
        order.verify(tripStatusService).lockForTransition(10L, stop);
        order.verify(store).replace(proof.capture(), files.capture());
        assertThat(proof.getValue().companyId()).isEqualTo(1L);
        assertThat(proof.getValue().tripId()).isEqualTo(10L);
        assertThat(proof.getValue().stopId()).isEqualTo(30L);
        assertThat(proof.getValue().recipientName()).isEqualTo("Chị Lan");
        assertThat(proof.getValue().capturedBy()).isEqualTo(8L);
        assertThat(proof.getValue().capturedName()).isEqualTo("Tài xế A");
        assertThat(files.getValue()).extracting(DeliveryProofStore.NewFile::kind)
                .containsExactly(ProofFileKind.PHOTO, ProofFileKind.PHOTO, ProofFileKind.SIGNATURE);
        // Loại file đọc từ nội dung, không tin Content-Type gửi kèm
        assertThat(files.getValue()).extracting(DeliveryProofStore.NewFile::contentType)
                .containsExactly("image/jpeg", "image/jpeg", "image/png");
    }

    @Test
    void proofTakenOfflineKeepsTheTimeItWasTaken() {
        LocalDateTime takenAt = LocalDateTime.now().minusHours(2).withNano(0);
        stop.setActualArrival(takenAt.minusMinutes(20));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Occurred-At", takenAt.atZone(ZoneId.systemDefault()).toInstant().toString());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            service.save(30L, null, List.of(jpeg(100)), null);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }

        ArgumentCaptor<DeliveryProofStore.NewProof> proof = ArgumentCaptor.forClass(DeliveryProofStore.NewProof.class);
        verify(store).replace(proof.capture(), anyList());
        assertThat(proof.getValue().capturedAt()).isEqualTo(takenAt.atZone(ZoneId.systemDefault()).toInstant());
        // Nhật ký vẫn ghi giờ máy chủ nhận được
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(audit.capture());
        assertThat(audit.getValue().getCreatedAt()).isAfter(proof.getValue().capturedAt().plusSeconds(3600));
    }

    @Test
    void auditSaysHowManyFilesButNeverTheRecipient() {
        service.save(30L, "Chị Lan", List.of(jpeg(100)), png(50));

        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogRepository).save(audit.capture());
        assertThat(audit.getValue().getActionType()).isEqualTo("DELIVERY_PROOF_ADDED");
        assertThat(audit.getValue().getCompanyId()).isEqualTo(1L);
        assertThat(audit.getValue().getNewValues()).containsEntry("tripId", 10L).containsEntry("photos", 1)
                .containsEntry("signature", true).containsEntry("stopSequence", 1);
        assertThat(audit.getValue().getNewValues().toString()).doesNotContain("Lan");
    }

    @Test
    void blankRecipientIsStoredAsNothing() {
        service.save(30L, "   ", List.of(jpeg(10)), null);
        ArgumentCaptor<DeliveryProofStore.NewProof> proof = ArgumentCaptor.forClass(DeliveryProofStore.NewProof.class);
        verify(store).replace(proof.capture(), anyList());
        assertThat(proof.getValue().recipientName()).isNull();
    }

    @Test
    void recipientLongerThanTheColumnIsRefused() {
        assertThatThrownBy(() -> service.save(30L, "a".repeat(121), List.of(jpeg(10)), null))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT));
        verify(store, never()).replace(any(), anyList());
    }

    @Test
    void needsAtLeastOneFile() {
        refused(ErrorCode.DELIVERY_PROOF_EMPTY, null, null);
        refused(ErrorCode.DELIVERY_PROOF_EMPTY, List.of(), new MockMultipartFile("signature", new byte[0]));
    }

    @Test
    void atMostThreePhotos() {
        refused(ErrorCode.DELIVERY_PROOF_TOO_MANY, List.of(jpeg(10), jpeg(10), jpeg(10), jpeg(10)), null);
    }

    @Test
    void onlyJpegAndPngByContent() {
        refused(ErrorCode.DELIVERY_PROOF_FILE_INVALID, List.of(new MockMultipartFile("photos", "anh.jpg", "image/jpeg",
                "<svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8))), null);
    }

    @Test
    void sizeLimitsOfPhotoAndSignature() {
        refused(ErrorCode.DELIVERY_PROOF_FILE_TOO_LARGE, List.of(jpeg(1024 * 1024 + 1)), null);
        refused(ErrorCode.DELIVERY_PROOF_FILE_TOO_LARGE, null, png(300 * 1024 + 1));
    }

    @Test
    void refusedUntilTheMigrationHasRun() {
        when(store.available()).thenReturn(false);
        refused(ErrorCode.DELIVERY_PROOF_UNAVAILABLE, List.of(jpeg(10)), null);
        assertThatThrownBy(() -> service.ofTrip("10"))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DELIVERY_PROOF_UNAVAILABLE));
        assertThatThrownBy(() -> service.file("10", 5L))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DELIVERY_PROOF_UNAVAILABLE));
    }

    @Test
    void refusedForAnotherDriversTrip() {
        when(driverService.requireOwnTrip("10")).thenThrow(new AppException(ErrorCode.TRIP_NOT_ASSIGNED_TO_DRIVER));
        refused(ErrorCode.TRIP_NOT_ASSIGNED_TO_DRIVER, List.of(jpeg(10)), null);
    }

    @Test
    void refusedOutsideTheStopsDelivery() {
        trip.setStatus(TripStatus.DELIVERED);
        refused(ErrorCode.GPS_TRIP_NOT_IN_TRANSIT, List.of(jpeg(10)), null);
        trip.setStatus(TripStatus.IN_TRANSIT);
        stop.setActualArrival(null);
        refused(ErrorCode.DELIVERY_STOP_NOT_ARRIVED, List.of(jpeg(10)), null);
        stop.setStatus(DeliveryStopStatus.COMPLETED);
        refused(ErrorCode.DELIVERY_STOP_ALREADY_COMPLETED, List.of(jpeg(10)), null);
    }

    @Test
    void officeReadsTheTripsOfItsOwnCompanyInStopOrder() {
        DeliveryStop second = DeliveryStop.builder().id(31L).trip(trip).stopSequence(2).stopName("Dĩ An").build();
        when(tripLookupHelper.requireTrip("TRIP-10", 1L)).thenReturn(trip);
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of(stop, second));
        Instant at = Instant.parse("2026-12-01T03:00:00Z");
        when(store.ofTrip(10L)).thenReturn(List.of(
                new DeliveryProofStore.StopProof(2L, 31L, null, "Tài xế A", at, List.of()),
                new DeliveryProofStore.StopProof(1L, 30L, "Chị Lan", "Tài xế A", at, List.of(
                        new DeliveryProofStore.FileMeta(5L, ProofFileKind.PHOTO, "image/jpeg", 99)))));

        List<DeliveryProofResponse> proofs = service.ofTrip("TRIP-10");

        assertThat(proofs).extracting(DeliveryProofResponse::stopSequence).containsExactly(1, 2);
        assertThat(proofs.getFirst().stopName()).isEqualTo("Biên Hoà");
        assertThat(proofs.getFirst().recipientName()).isEqualTo("Chị Lan");
        assertThat(proofs.getFirst().files()).singleElement().satisfies(file -> {
            assertThat(file.id()).isEqualTo(5L);
            assertThat(file.kind()).isEqualTo(ProofFileKind.PHOTO);
        });
    }

    @Test
    void driverReadsOnlyTheirOwnTrip() {
        when(currentUserService.hasRole("DRIVER")).thenReturn(true);
        when(deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(10L)).thenReturn(List.of(stop));
        when(store.ofTrip(10L)).thenReturn(List.of());
        assertThat(service.ofTrip("10")).isEmpty();
        verify(driverService).requireOwnTrip("10");
        verify(tripLookupHelper, never()).requireTrip(any(), any());
    }

    @Test
    void fileOfAnotherTripIsNotFound() {
        when(tripLookupHelper.requireTrip("10", 1L)).thenReturn(trip);
        when(store.file(10L, 5L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.file("10", 5L))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DELIVERY_PROOF_FILE_NOT_FOUND));
    }
}
