package fu.se184491.loadmaster_be.service.driver.proof;

import fu.se184491.loadmaster_be.constant.driver.ProofFileKind;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.response.driver.DeliveryProofResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.audit.AuditCompany;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.helpers.OccurredAt;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.driver.DriverService;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Bằng chứng giao hàng: tài xế gửi ảnh và chữ ký người nhận ở điểm đã tới, trước khi hoàn tất điểm. Không bắt buộc.
 * Gửi lại thì thay cả bản nên gửi trùng (app gửi lại sau khi mất mạng) không tạo bản thứ hai.
 */
@Service
@RequiredArgsConstructor
public class DeliveryProofService {

    static final int MAX_PHOTOS = 3;
    static final long MAX_PHOTO_BYTES = 1024 * 1024;
    static final long MAX_SIGNATURE_BYTES = 300 * 1024;
    private static final int MAX_RECIPIENT_LENGTH = 120;

    private final DeliveryProofStore store;
    private final DriverService driverService;
    private final CurrentUserService currentUserService;
    private final TripLookupHelper tripLookupHelper;
    private final TripStatusService tripStatusService;
    private final DeliveryStopRepository deliveryStopRepository;
    private final AuditLogRepository auditLogRepository;

    public boolean available() {
        return store.available();
    }

    @Transactional
    public DeliveryProofResponse save(Long stopId, String recipientName, List<MultipartFile> photos, MultipartFile signature) {
        requireAvailable();
        String recipient = recipientOf(recipientName);
        List<DeliveryProofStore.NewFile> files = filesOf(photos, signature);
        DeliveryStop stop = deliveryStopRepository.findById(stopId)
                .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_STOP_NOT_FOUND));
        Trip trip = driverService.requireOwnTrip(String.valueOf(stop.getTrip().getId()));
        trip = tripStatusService.lockForTransition(trip.getId(), stop);
        requireAtStop(trip, stop);

        User driver = currentUserService.getCurrentUser();
        Instant capturedAt = OccurredAt.instant(stop.getActualArrival());
        store.replace(new DeliveryProofStore.NewProof(AuditCompany.ofTrip(trip), trip.getId(), stop.getId(), recipient,
                driver.getId(), driver.getFullName(), capturedAt), files);
        audit(trip, stop, driver, files);
        return store.ofTrip(trip.getId()).stream().filter(proof -> proof.stopId() == stop.getId()).findFirst()
                .map(proof -> response(proof, stop))
                .orElseGet(() -> new DeliveryProofResponse(stop.getId(), stop.getStopSequence(), stop.getStopName(), recipient,
                        driver.getFullName(), capturedAt, List.of()));
    }

    @Transactional(readOnly = true)
    public List<DeliveryProofResponse> ofTrip(String idOrCode) {
        requireAvailable();
        Trip trip = readableTrip(idOrCode);
        Map<Long, DeliveryStop> stops = deliveryStopRepository.findByTripIdOrderByStopSequenceAsc(trip.getId()).stream()
                .collect(Collectors.toMap(DeliveryStop::getId, Function.identity()));
        return store.ofTrip(trip.getId()).stream()
                .filter(proof -> stops.containsKey(proof.stopId()))
                .map(proof -> response(proof, stops.get(proof.stopId())))
                .sorted(Comparator.comparing(DeliveryProofResponse::stopSequence, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    @Transactional(readOnly = true)
    public DeliveryProofStore.FileContent file(String idOrCode, Long fileId) {
        requireAvailable();
        return store.file(readableTrip(idOrCode).getId(), fileId)
                .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_PROOF_FILE_NOT_FOUND));
    }

    /** Tài xế chỉ đọc chuyến của mình; điều phối viên, quản lý công ty đọc chuyến của công ty mình. */
    private Trip readableTrip(String idOrCode) {
        return currentUserService.hasRole("DRIVER")
                ? driverService.requireOwnTrip(idOrCode)
                : tripLookupHelper.requireTrip(idOrCode, currentUserService.getCurrentCompanyId());
    }

    private void requireAvailable() {
        if (!store.available()) {
            throw new AppException(ErrorCode.DELIVERY_PROOF_UNAVAILABLE);
        }
    }

    private static void requireAtStop(Trip trip, DeliveryStop stop) {
        if (trip.getStatus() != TripStatus.IN_TRANSIT) {
            throw new AppException(ErrorCode.GPS_TRIP_NOT_IN_TRANSIT);
        }
        if (stop.getStatus() == DeliveryStopStatus.COMPLETED) {
            throw new AppException(ErrorCode.DELIVERY_STOP_ALREADY_COMPLETED);
        }
        if (stop.getActualArrival() == null) {
            throw new AppException(ErrorCode.DELIVERY_STOP_NOT_ARRIVED);
        }
    }

    private static String recipientOf(String recipientName) {
        if (recipientName == null || recipientName.isBlank()) {
            return null;
        }
        String recipient = recipientName.strip();
        if (recipient.length() > MAX_RECIPIENT_LENGTH) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        return recipient;
    }

    private static List<DeliveryProofStore.NewFile> filesOf(List<MultipartFile> photos, MultipartFile signature) {
        List<MultipartFile> given = photos == null ? List.of()
                : photos.stream().filter(Objects::nonNull).filter(file -> !file.isEmpty()).toList();
        boolean signed = signature != null && !signature.isEmpty();
        if (given.isEmpty() && !signed) {
            throw new AppException(ErrorCode.DELIVERY_PROOF_EMPTY);
        }
        if (given.size() > MAX_PHOTOS) {
            throw new AppException(ErrorCode.DELIVERY_PROOF_TOO_MANY);
        }
        List<DeliveryProofStore.NewFile> files = new ArrayList<>();
        given.forEach(photo -> files.add(fileOf(ProofFileKind.PHOTO, photo, MAX_PHOTO_BYTES)));
        if (signed) {
            files.add(fileOf(ProofFileKind.SIGNATURE, signature, MAX_SIGNATURE_BYTES));
        }
        return files;
    }

    private static DeliveryProofStore.NewFile fileOf(ProofFileKind kind, MultipartFile file, long limit) {
        if (file.getSize() > limit) {
            throw new AppException(ErrorCode.DELIVERY_PROOF_FILE_TOO_LARGE);
        }
        try {
            byte[] content = file.getBytes();
            String contentType = ProofImages.contentTypeOf(content);
            if (contentType == null) {
                throw new AppException(ErrorCode.DELIVERY_PROOF_FILE_INVALID);
            }
            return new DeliveryProofStore.NewFile(kind, contentType, content);
        } catch (IOException unreadable) {
            throw new AppException(ErrorCode.DELIVERY_PROOF_FILE_INVALID);
        }
    }

    private static DeliveryProofResponse response(DeliveryProofStore.StopProof proof, DeliveryStop stop) {
        return new DeliveryProofResponse(stop.getId(), stop.getStopSequence(), stop.getStopName(), proof.recipientName(),
                proof.capturedName(), proof.capturedAt(), proof.files().stream()
                .map(file -> new DeliveryProofResponse.FileInfo(file.id(), file.kind(), file.contentType(), file.sizeBytes()))
                .toList());
    }

    /** Nhật ký không chép tên người nhận: đó là dữ liệu cá nhân của người ngoài hệ thống. */
    private void audit(Trip trip, DeliveryStop stop, User driver, List<DeliveryProofStore.NewFile> files) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("tripId", trip.getId());
        values.put("stopId", stop.getId());
        values.put("stopSequence", stop.getStopSequence());
        values.put("photos", (int) files.stream().filter(file -> file.kind() == ProofFileKind.PHOTO).count());
        values.put("signature", files.stream().anyMatch(file -> file.kind() == ProofFileKind.SIGNATURE));
        auditLogRepository.save(AuditLog.builder()
                .companyId(AuditCompany.ofTrip(trip))
                .actionType("DELIVERY_PROOF_ADDED")
                .entityName("DeliveryStop")
                .entityId(String.valueOf(stop.getId()))
                .user(driver)
                .newValues(values)
                .createdAt(Instant.now())
                .build());
    }
}
