package fu.se184491.loadmaster_be.service.cargo.Impl;

import fu.se184491.loadmaster_be.constant.cargo.PackageFlag;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackagingKind;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest;
import fu.se184491.loadmaster_be.dto.response.cargo.PackageResponse;
import fu.se184491.loadmaster_be.dto.response.cargo.PackageSourceGroupUpdateResponse;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.order.TransportOrder;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackagePackingProfileRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.order.OrderRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.service.cargo.PackageOrientation;
import fu.se184491.loadmaster_be.service.cargo.PackageService;
import fu.se184491.loadmaster_be.service.cargo.PackedCargoTrips;
import fu.se184491.loadmaster_be.service.cargo.PackingProfileRules;
import fu.se184491.loadmaster_be.service.cargo.SystemPackageCodeAllocator;
import fu.se184491.loadmaster_be.service.cargo.TrackingBarcodeAllocator;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PackageServiceImpl implements PackageService {

    private final CargoPackageRepository packageRepository;
    private final PackageTypeRepository packageTypeRepository;
    private final OrderRepository orderRepository;
    private final CompanyRepository companyRepository;
    private final EntityManager entityManager;
    private final CargoPackagePackingProfileRepository packingProfileRepository;
    private final DeliveryRequirementRepository deliveryRequirementRepository;
    private final AuditLogRepository auditLogRepository;
    private final CurrentUserService currentUserService;
    private final PackedCargoTrips packedCargoTrips;

    // =====================================================
    // MAPPING
    // =====================================================


    private PackageResponse mapToResponse(CargoPackage entity) {

        CargoPackagePackingProfile profile =
                packingProfileRepository != null
                        ? packingProfileRepository
                        .findByCargoPackageId(entity.getId())
                        .orElse(null)
                        : null;

        return mapToResponse(entity, profile);
    }

    private PackageResponse mapToResponse(
            CargoPackage entity,
            CargoPackagePackingProfile profile
    ) {

        PackageResponse.PackageResponseBuilder builder =
                PackageResponse.builder()
                        .id(entity.getId())
                        .orderId(
                                entity.getOrder() != null
                                        ? entity.getOrder().getId()
                                        : null
                        )
                        .packageTypeId(
                                entity.getPackageType() != null
                                        ? entity.getPackageType().getId()
                                        : null
                        )
                        .packageTypeName(entity.getPackageType() == null ? null : entity.getPackageType().getName())
                        .packageTypeCode(entity.getPackageType() == null ? null : entity.getPackageType().getTypeCode())
                        .packageCode(entity.getPackageCode())
                        .customerPackageCode(entity.getCustomerPackageCode())
                        .sourcePackageCode(entity.getSourcePackageCode())
                        .sourceGroupSize(1)
                        .packageName(entity.getPackageName())
                        .trackingBarcode(entity.getTrackingBarcode())
                        .qrToken(entity.getQrToken())
                        .actualLength(entity.getActualLength())
                        .actualWidth(entity.getActualWidth())
                        .actualHeight(entity.getActualHeight())
                        .actualWeightKg(entity.getActualWeightKg())
                        .handlingClass(entity.getHandlingClass())
                        .packagingKind(entity.getPackagingKind())
                        .destination(entity.getDestination())
                        .note(entity.getNote())
                        .status(entity.getStatus())
                        .flag(entity.getFlag())
                        .isPinned(entity.getIsPinned());

        // Kiện cũ có thể chưa có packing profile.
        if (profile != null) {
            builder
                    .orientation(profile.getOrientation())
                    .uprightOnly(profile.getUprightOnly())
                    .fragilityLevel(profile.getFragilityLevel())
                    .stackable(profile.getStackable())
                    .maxTopLoadKg(profile.getMaxTopLoadKg())
                    .topLoadCapacityKgM2(profile.getTopLoadCapacityKgM2())
                    .maxLayers(profile.getMaxLayers())
                    .minSupportRatio(profile.getMinSupportRatio())
                    .priority(profile.getPriority())
                    .mustLoad(profile.getMustLoad())
                    .packingGroup(profile.getPackingGroup());
        }

        return builder.build();
    }


    // =====================================================
    // HELPER: TÌM KIỆN THUỘC CÔNG TY
    // =====================================================

    private CargoPackage getOwnedPackage(
            Long companyId,
            Long packageId
    ) {
        return packageRepository
                .findByIdAndCompany_Id(packageId, companyId)
                .orElseThrow(
                        () -> new AppException(
                                ErrorCode.PACKAGE_NOT_FOUND
                        )
                );
    }

    // =====================================================
    // HELPER: ĐƠN VẬN CHUYỂN (TÙY CHỌN)
    // =====================================================

    private TransportOrder resolveOrder(
            Long companyId,
            Long orderId
    ) {
        if (orderId == null) {
            return null;
        }

        return orderRepository.findById(orderId)
                .filter(order ->
                        Objects.equals(
                                order.getCompany().getId(),
                                companyId
                        )
                )
                .orElseThrow(
                        () -> new AppException(
                                ErrorCode.ORDER_NOT_FOUND
                        )
                );
    }

    // =====================================================
    // HELPER: LOẠI KIỆN (TÙY CHỌN)
    // =====================================================

    private PackageType resolvePackageType(
            Long companyId,
            Long packageTypeId
    ) {
        if (packageTypeId == null) {
            return null;
        }

        return packageTypeRepository
                .findById(packageTypeId)
                .filter(type ->
                        Objects.equals(
                                type.getCompany().getId(),
                                companyId
                        )
                )
                .orElseThrow(
                        () -> new AppException(
                                ErrorCode.PACKAGE_TYPE_NOT_FOUND
                        )
                );
    }

    // =====================================================
    // HELPER: ÁP DỤNG KÍCH THƯỚC
    // =====================================================

    private void applyDimensions(
            CargoPackage cargoPackage,
            PackageRequest request,
            PackageType packageType
    ) {
        // Có loại kiện: kích thước cố định theo PackageType.
        // Không sử dụng kích thước mà FE gửi lên.
        if (packageType != null) {
            cargoPackage.setActualLength(
                    packageType.getLength() != null ? BigDecimal.valueOf(packageType.getLength()) : request.getActualLength()
            );
            cargoPackage.setActualWidth(
                    packageType.getWidth() != null ? BigDecimal.valueOf(packageType.getWidth()) : request.getActualWidth()
            );
            cargoPackage.setActualHeight(
                    packageType.getHeight() != null ? BigDecimal.valueOf(packageType.getHeight()) : request.getActualHeight()
            );
            return;
        }

        // Không có loại kiện: bắt buộc nhập đủ 3 chiều.
        BigDecimal length = request.getActualLength();
        BigDecimal width = request.getActualWidth();
        BigDecimal height = request.getActualHeight();

        if (length == null || width == null || height == null) {
            throw new IllegalArgumentException(
                    "Vui lòng nhập đủ chiều dài, chiều rộng " +
                            "và chiều cao khi không chọn loại kiện"
            );
        }

        if (length.compareTo(BigDecimal.ZERO) <= 0
                || width.compareTo(BigDecimal.ZERO) <= 0
                || height.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException(
                    "Kích thước kiện phải lớn hơn 0"
            );
        }

        if (length.stripTrailingZeros().scale() > 2
                || width.stripTrailingZeros().scale() > 2
                || height.stripTrailingZeros().scale() > 2) {
            throw new AppException(ErrorCode.IMPORT_DECIMAL_SCALE_EXCEEDED);
        }

        cargoPackage.setActualLength(length);
        cargoPackage.setActualWidth(width);
        cargoPackage.setActualHeight(height);
    }

    private boolean isPackageLocked(PackageStatus status) {
        return status == PackageStatus.LOADED
                || status == PackageStatus.DELIVERED
                || status == PackageStatus.RETURNED
                || status == PackageStatus.CANCELLED;
    }

    private void applySpecFields(
            CargoPackage cargoPackage,
            PackageRequest request,
            PackageType packageType
    ) {
        cargoPackage.setPackageType(packageType);

        if (request.getPackageName() != null) {
            cargoPackage.setPackageName(request.getPackageName().trim());
        }

        if (request.getNote() != null) {
            cargoPackage.setNote(request.getNote());
        }

        cargoPackage.setActualWeightKg(request.getActualWeightKg());
        cargoPackage.setHandlingClass(request.getHandlingClass());

        if (request.getPackagingKind() != null) {
            cargoPackage.setPackagingKind(PackagingKind.of(request.getPackagingKind()));
        } else if (request.getClearFields() != null && request.getClearFields().contains("packagingKind")) {
            cargoPackage.setPackagingKind(null);
        }

        if (request.getDestination() != null) {
            cargoPackage.setDestination(request.getDestination().trim());
        }

        if (request.getIsPinned() != null) {
            cargoPackage.setIsPinned(request.getIsPinned());
        }

        applyDimensions(cargoPackage, request, packageType);
    }

    private CargoPackagePackingProfile findPackingProfile(CargoPackage cargoPackage) {
        return packingProfileRepository == null
                ? null
                : packingProfileRepository.findByCargoPackageId(cargoPackage.getId()).orElse(null);
    }

    /**
     * Những gì bộ tối ưu xếp hàng đọc của một kiện, để so trước và sau khi ghi. Tên, ghi chú, điểm đến, loại hàng, mức ưu tiên, bắt buộc
     * xếp, số tầng, tỷ lệ đỡ, sức chịu nén, nhóm kiện không có ở đây vì bộ tối ưu không đọc. Quy tắc bỏ trống so theo nghĩa bộ tối ưu
     * hiểu ({@link PackingProfileRules}): xếp chồng được, không buộc đứng, không dễ vỡ. Form luôn gửi các công tắc này, nên so thẳng
     * null với true sẽ dừng lần chạy của kiện chưa có hồ sơ dù chỉ đổi tên.
     */
    private static List<Object> packingInputOf(CargoPackage cargoPackage, CargoPackagePackingProfile profile) {
        CargoPackagePackingProfile rules = profile == null ? new CargoPackagePackingProfile() : profile;
        return Arrays.<Object>asList(
                cargoPackage.getOrder() == null ? null : cargoPackage.getOrder().getId(),
                cargoPackage.getPackageType() == null ? null : cargoPackage.getPackageType().getId(),
                plain(cargoPackage.getActualLength()),
                plain(cargoPackage.getActualWidth()),
                plain(cargoPackage.getActualHeight()),
                plain(cargoPackage.getActualWeightKg()),
                rules.getOrientation() == null || rules.getOrientation().isBlank() ? null : rules.getOrientation().trim(),
                Boolean.TRUE.equals(rules.getUprightOnly()),
                PackingProfileRules.fragile(null, rules.getFragilityLevel()),
                !Boolean.FALSE.equals(rules.getStackable()),
                plain(rules.getMaxTopLoadKg())
        );
    }

    /** 10, 10.0 và 10.00 là một. */
    private static String plain(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    private CargoPackagePackingProfile applyPackingProfile(
            CargoPackage cargoPackage,
            PackageRequest request
    ) {
        if (packingProfileRepository == null) {
            return null;
        }

        CargoPackagePackingProfile profile = findPackingProfile(cargoPackage);

        if (profile == null) {
            profile = CargoPackagePackingProfile.builder()
                    .cargoPackage(cargoPackage)
                    .build();
        }

        if (request.getOrientation() != null) {
            profile.setOrientation(request.getOrientation());
        }

        if (request.getUprightOnly() != null) {
            profile.setUprightOnly(request.getUprightOnly());
        }

        if (request.getFragilityLevel() != null) {
            profile.setFragilityLevel(request.getFragilityLevel());
        }

        if (request.getStackable() != null) {
            profile.setStackable(request.getStackable());
        }

        if (request.getMaxTopLoadKg() != null) {
            profile.setMaxTopLoadKg(request.getMaxTopLoadKg());
        }

        if (request.getTopLoadCapacityKgM2() != null) {
            profile.setTopLoadCapacityKgM2(request.getTopLoadCapacityKgM2());
        }

        if (request.getMaxLayers() != null) {
            profile.setMaxLayers(request.getMaxLayers());
        }

        if (request.getMinSupportRatio() != null) {
            profile.setMinSupportRatio(request.getMinSupportRatio());
        }

        if (request.getPriority() != null) {
            profile.setPriority(request.getPriority());
        }

        if (request.getMustLoad() != null) {
            profile.setMustLoad(request.getMustLoad());
        }

        if (request.getPackingGroup() != null) {
            profile.setPackingGroup(request.getPackingGroup());
        }

        if (request.getClearFields() != null) {
            for (String field : request.getClearFields()) {
                switch (field) {
                    case "orientation" -> profile.setOrientation(null);
                    case "uprightOnly" -> profile.setUprightOnly(null);
                    case "fragilityLevel" -> profile.setFragilityLevel(null);
                    case "stackable" -> profile.setStackable(null);
                    case "maxTopLoadKg" -> profile.setMaxTopLoadKg(null);
                    case "topLoadCapacityKgM2" -> profile.setTopLoadCapacityKgM2(null);
                    case "maxLayers" -> profile.setMaxLayers(null);
                    case "minSupportRatio" -> profile.setMinSupportRatio(null);
                    case "priority" -> profile.setPriority(null);
                    case "mustLoad" -> profile.setMustLoad(null);
                    case "packingGroup" -> profile.setPackingGroup(null);
                    // Cột của kiện, không phải của hồ sơ xếp: applySpecFields đã xoá.
                    case "packagingKind" -> { }
                    default -> throw new IllegalArgumentException("INVALID_INPUT");
                }
            }
        }

        packingProfileRepository.save(profile);
        return profile;
    }

    private void fillSourceGroupSize(Long companyId, List<PackageResponse> responses) {
        if (companyId == null || responses == null || responses.isEmpty()) {
            return;
        }

        Map<String, Integer> sizes = new HashMap<>();
        for (PackageResponse response : responses) {
            String source = response.getSourcePackageCode();
            if (source == null || source.isBlank()) {
                response.setSourceGroupSize(1);
                continue;
            }

            String key = source.toUpperCase(Locale.ROOT);
            Integer size = sizes.get(key);
            if (size == null) {
                size = (int) packageRepository.countByCompany_IdAndSourcePackageCodeIgnoreCase(
                        companyId,
                        source
                );
                sizes.put(key, size);
            }
            response.setSourceGroupSize(Math.max(size, 1));
        }
    }

    // =====================================================
    // HELPER: CHUẨN HÓA MÃ
    // =====================================================

    private String normalizeOptionalCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }

        return code.trim();
    }

    // =====================================================
    // HELPER: TÍNH LẠI KHỐI LƯỢNG ĐƠN
    // =====================================================

    private void recalculateOrderTotalWeight(
            TransportOrder order
    ) {
        if (order == null || order.getId() == null) {
            return;
        }

        List<CargoPackage> packages =
                packageRepository.findByOrderId(order.getId());

        BigDecimal total = packages.stream()
                .map(CargoPackage::getActualWeightKg)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        order.setTotalWeightKg(total);
        orderRepository.save(order);
    }

    // =====================================================
    // CREATE
    // =====================================================

    @Override
    @Transactional
    public PackageResponse createPackage(
            Long companyId,
            PackageRequest request
    ) {
        request.validatePackingClearFields();

        // Hướng đặt sai định dạng làm cả lần tối ưu của chuyến bị từ chối: chặn ngay khi ghi.
        PackageOrientation.requireValid(request.getOrientation());
        PackagingKind packagingKind = PackagingKind.of(request.getPackagingKind());

        // API hiện tại chỉ trả về một PackageResponse.
// Chưa hỗ trợ tạo nhiều kiện trong một request.
        if (request.getQuantity() == null
                || request.getQuantity() != 1) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        Company company = companyRepository.findById(companyId)
                .orElseThrow(
                        () -> new AppException(
                                ErrorCode.INVALID_INPUT
                        )
                );

        TransportOrder order = resolveOrder(
                companyId,
                request.getOrderId()
        );

        PackageType packageType = resolvePackageType(
                companyId,
                request.getPackageTypeId()
        );

        CargoPackage cargoPackage = CargoPackage.builder()
                .company(company)
                .order(order)
                .packageName(request.getPackageName())
                .note(request.getNote())
                .packageType(packageType)
                .packageCode(
                        normalizeOptionalCode(request.getPackageCode())
                )
                .customerPackageCode(
                        normalizeOptionalCode(request.getPackageCode())
                )
                .sourcePackageCode(
                        normalizeOptionalCode(request.getPackageCode())
                )
                .actualWeightKg(request.getActualWeightKg())
                .handlingClass(request.getHandlingClass())
                .packagingKind(packagingKind)
                .destination(request.getDestination() != null ? request.getDestination().trim() : null)
                .isPinned(
                        Boolean.TRUE.equals(request.getIsPinned())
                )
                .status(PackageStatus.PENDING)
                .build();

        applyDimensions(
                cargoPackage,
                request,
                packageType
        );

        // qrToken được sinh ở @PrePersist của CargoPackage.
        // Mã vạch là mã kiện khi có mã; kiện không mã thì chưa có mã vạch.
        cargoPackage.setTrackingBarcode(
                new TrackingBarcodeAllocator(packageRepository::existsByTrackingBarcode)
                        .allocate(cargoPackage.getPackageCode()));

        cargoPackage = packageRepository.save(cargoPackage);

        // Lưu thông số xếp hàng riêng của kiện.
        CargoPackagePackingProfile profile =
                CargoPackagePackingProfile.builder()
                        .cargoPackage(cargoPackage)
                        .orientation(request.getOrientation())
                        .uprightOnly(request.getUprightOnly())
                        .fragilityLevel(request.getFragilityLevel())
                        .stackable(request.getStackable())
                        .maxTopLoadKg(request.getMaxTopLoadKg())
                        .topLoadCapacityKgM2(request.getTopLoadCapacityKgM2())
                        .maxLayers(request.getMaxLayers())
                        .minSupportRatio(request.getMinSupportRatio())
                        .priority(request.getPriority())
                        .mustLoad(request.getMustLoad())
                        .packingGroup(request.getPackingGroup())
                        .build();

        if (entityManager != null) {
            entityManager.persist(profile);
        }

        recalculateOrderTotalWeight(order);

        return mapToResponse(cargoPackage);

    }


    @Override
    @Transactional
    public List<PackageResponse> createPackages(
            Long companyId,
            PackageRequest request
    ) {
        request.validatePackingClearFields();
        PackageOrientation.requireValid(request.getOrientation());
        PackagingKind packagingKind = PackagingKind.of(request.getPackagingKind());
        Integer quantity = request.getQuantity();

        if (quantity == null || quantity < 1 || quantity > 1000) {
            throw new AppException(ErrorCode.IMPORT_INVALID_QUANTITY);
        }


        Long requirementId = request.getDeliveryRequirementId();

        if (requirementId == null) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

// Khóa yêu cầu để tránh nhập kiện đồng thời với việc phân chuyến.
        DeliveryRequirement requirement = deliveryRequirementRepository
                .findByIdAndCompanyIdForUpdate(
                        requirementId,
                        companyId
                )
                .orElseThrow(() ->
                        new AppException(
                                ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND
                        )
                );

        if (requirement.getStatus() != DeliveryRequirementStatus.PENDING
                || requirement.getTrip() != null) {
            throw new AppException(
                    ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION
            );
        }


        String customerCode = normalizeOptionalCode(request.getPackageCode());

        Company company = companyRepository.findById(companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.COMPANY_NOT_FOUND)
                );

        TransportOrder order = resolveOrder(
                companyId,
                request.getOrderId()
        );

        PackageType packageType = resolvePackageType(
                companyId,
                request.getPackageTypeId()
        );

        List<CargoPackage> createdPackages = new ArrayList<>();
        List<PackageResponse> results = new ArrayList<>();
        // Mỗi kiện vật lý một mã vạch duy nhất để kho, tài xế gõ / quét được.
        TrackingBarcodeAllocator barcodes =
                new TrackingBarcodeAllocator(packageRepository::existsByTrackingBarcode);
        SystemPackageCodeAllocator systemCodes =
                new SystemPackageCodeAllocator(company, packageRepository::existsByPackageCode);
        String systemBase = systemCodes.nextBase();
        DeliveryRequirementDestination matchedDestination =
                matchDestination(requirement, request.getDestination());

        for (int i = 1; i <= quantity; i++) {
            String packageCode = systemCodes.physical(systemBase, quantity, i);

            CargoPackage cargoPackage = CargoPackage.builder()
                    .company(company)
                    .order(order)
                    .packageType(packageType)
                    .packageCode(packageCode)
                    .customerPackageCode(customerCode)
                    .sourcePackageCode(systemBase)
                    .requirementDestination(matchedDestination)
                    .trackingBarcode(barcodes.allocate(packageCode))
                    .packageName(request.getPackageName())
                    .note(request.getNote())
                    .actualWeightKg(request.getActualWeightKg())
                    .handlingClass(request.getHandlingClass())
                    .packagingKind(packagingKind)
                    .destination(request.getDestination().trim())
                    .isPinned(Boolean.TRUE.equals(request.getIsPinned()))
                    .status(PackageStatus.PENDING)
                    .build();

            // Giữ quy tắc kích thước của API thủ công hiện tại:
            // chọn PackageType thì dùng kích thước của loại kiện.
            applyDimensions(cargoPackage, request, packageType);

            // QR riêng được tạo bởi @PrePersist của CargoPackage.
            CargoPackage saved = packageRepository.save(cargoPackage);
            createdPackages.add(saved);

            CargoPackagePackingProfile profile =
                    CargoPackagePackingProfile.builder()
                            .cargoPackage(saved)
                            .orientation(request.getOrientation())
                            .uprightOnly(request.getUprightOnly())
                            .fragilityLevel(request.getFragilityLevel())
                            .stackable(request.getStackable())
                            .maxTopLoadKg(request.getMaxTopLoadKg())
                            .topLoadCapacityKgM2(request.getTopLoadCapacityKgM2())
                            .maxLayers(request.getMaxLayers())
                            .minSupportRatio(request.getMinSupportRatio())
                            .priority(request.getPriority())
                            .mustLoad(request.getMustLoad())
                            .packingGroup(request.getPackingGroup())
                            .build();

            entityManager.persist(profile);

            results.add(mapToResponse(saved));
        }


// Liên kết toàn bộ kiện vật lý vừa tạo với yêu cầu giao.
        requirement.getPackages().addAll(createdPackages);

// Đồng bộ liên kết trong transaction hiện tại.
        deliveryRequirementRepository.save(requirement);

        // Nếu có TransportOrder, cập nhật tổng khối lượng
        // sau khi tạo đủ các kiện.
        recalculateOrderTotalWeight(order);

        return results;
    }

    private static String buildManualPackageCode(
            String baseCode,
            int quantity,
            int index
    ) {
        if (quantity == 1) {
            return baseCode;
        }

        return baseCode + "-" + String.format(
                Locale.ROOT,
                "%03d",
                index
        );
    }


    // =====================================================
    // UPDATE
    // =====================================================

    @Override
    @Transactional
    public PackageResponse updatePackage(
            Long companyId,
            Long id,
            PackageRequest request
    ) {        request.validatePackingClearFields();
        PackageOrientation.requireValid(request.getOrientation());
        PackagingKind.of(request.getPackagingKind());
        // Khoá chuyến rồi khoá kiện trước khi nạp kiện: số dùng để so trước và sau là số mới nhất.
        Set<Long> tripIds = packedCargoTrips.lock(companyId, id, request.getOrderId());
        CargoPackage cargoPackage = getOwnedPackage(
                companyId,
                id
        );

        // Không cho sửa kiện đã xếp, đã giao hoặc đã hủy.
        if (isPackageLocked(cargoPackage.getStatus())) {
            throw new IllegalStateException(
                    "Không thể chỉnh sửa kiện ở trạng thái hiện tại"
            );
        }

        TransportOrder oldOrder = cargoPackage.getOrder();

        TransportOrder newOrder = resolveOrder(
                companyId,
                request.getOrderId()
        );

        PackageType packageType = resolvePackageType(
                companyId,
                request.getPackageTypeId()
        );

        // Kiện mang cờ thiếu / hỏng không vào đơn (lối vào chuyến) mới khi chưa gỡ cờ.
        if (cargoPackage.getFlag() != null && newOrder != null
                && (oldOrder == null || !newOrder.getId().equals(oldOrder.getId()))) {
            throw new AppException(ErrorCode.PACKAGE_FLAGGED);
        }

        List<Object> before = tripIds.isEmpty()
                ? null : packingInputOf(cargoPackage, findPackingProfile(cargoPackage));

        cargoPackage.setOrder(newOrder);
        cargoPackage.setCustomerPackageCode(
                normalizeOptionalCode(request.getPackageCode())
        );
        applySpecFields(cargoPackage, request, packageType);

        cargoPackage = packageRepository.save(cargoPackage);
        CargoPackagePackingProfile profile = applyPackingProfile(cargoPackage, request);

        // Đơn cũ và đơn mới giống nhau:
        // vẫn phải tính lại vì khối lượng kiện có thể thay đổi.
        recalculateOrderTotalWeight(newOrder);

        // Kiện được chuyển sang đơn khác hoặc gỡ khỏi đơn:
        // phải cập nhật khối lượng đơn cũ.
        if (oldOrder != null
                && (newOrder == null
                || !Objects.equals(
                oldOrder.getId(),
                newOrder.getId()
        ))) {
            recalculateOrderTotalWeight(oldOrder);
        }

        if (before != null && !before.equals(packingInputOf(cargoPackage, profile))) {
            packedCargoTrips.changed(tripIds);
        }

        return mapToResponse(cargoPackage);
    }

    @Override
    @Transactional
    public PackageSourceGroupUpdateResponse updatePackagesBySourceCode(
            Long companyId,
            String sourcePackageCode,
            PackageRequest request
    ) {
        request.validatePackingClearFields();
        PackageOrientation.requireValid(request.getOrientation());
        PackagingKind.of(request.getPackagingKind());

        String source = normalizeOptionalCode(sourcePackageCode);
        if (source == null) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        Map<Long, Set<Long>> tripIdsByPackage = packedCargoTrips.lockSourceGroup(companyId, source);
        List<CargoPackage> group = packageRepository
                .findByCompany_IdAndSourcePackageCodeIgnoreCase(companyId, source);
        if (group.isEmpty()) {
            throw new AppException(ErrorCode.PACKAGE_SOURCE_GROUP_NOT_FOUND);
        }

        PackageType packageType = resolvePackageType(
                companyId,
                request.getPackageTypeId()
        );

        List<CargoPackage> updated = new ArrayList<>();
        int skipped = 0;
        Map<Long, TransportOrder> orders = new LinkedHashMap<>();
        Set<Long> changedTripIds = new TreeSet<>();

        for (CargoPackage cargoPackage : group) {
            if (isPackageLocked(cargoPackage.getStatus())) {
                skipped++;
                continue;
            }

            Set<Long> tripIds = tripIdsByPackage.getOrDefault(cargoPackage.getId(), Set.of());
            List<Object> before = tripIds.isEmpty()
                    ? null : packingInputOf(cargoPackage, findPackingProfile(cargoPackage));

            applySpecFields(cargoPackage, request, packageType);
            packageRepository.save(cargoPackage);
            CargoPackagePackingProfile profile = applyPackingProfile(cargoPackage, request);
            updated.add(cargoPackage);
            if (before != null && !before.equals(packingInputOf(cargoPackage, profile))) {
                changedTripIds.addAll(tripIds);
            }

            TransportOrder order = cargoPackage.getOrder();
            if (order != null && order.getId() != null) {
                orders.put(order.getId(), order);
            }
        }

        if (updated.isEmpty()) {
            throw new AppException(ErrorCode.PACKAGE_SOURCE_GROUP_NOT_EDITABLE);
        }

        orders.values().forEach(this::recalculateOrderTotalWeight);
        packedCargoTrips.changed(changedTripIds);

        List<PackageResponse> updatedResponses = updated.stream()
                .map(this::mapToResponse)
                .toList();
        fillSourceGroupSize(companyId, updatedResponses);

        return PackageSourceGroupUpdateResponse.builder()
                .sourcePackageCode(source)
                .updatedCount(updated.size())
                .skippedCount(skipped)
                .updated(updatedResponses)
                .build();
    }

    // =====================================================
    // FLAG
    // =====================================================

    @Override
    @Transactional
    public PackageResponse clearFlag(
            Long companyId,
            Long id
    ) {
        CargoPackage cargoPackage = getOwnedPackage(
                companyId,
                id
        );
        if (cargoPackage.getFlag() == null) {
            throw new AppException(ErrorCode.PACKAGE_NOT_FLAGGED);
        }
        String flag = cargoPackage.getFlag().name();
        cargoPackage.setFlag(null);
        packageRepository.save(cargoPackage);
        if (auditLogRepository != null) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("packageId", cargoPackage.getId());
            values.put("flag", flag);
            auditLogRepository.save(AuditLog.builder()
                    .companyId(companyId)
                    .actionType("PACKAGE_FLAG_CLEARED")
                    .entityName("CargoPackage")
                    .entityId(String.valueOf(cargoPackage.getId()))
                    .user(currentUserService != null ? currentUserService.getCurrentUser() : null)
                    .newValues(values)
                    .createdAt(Instant.now())
                    .build());
        }
        return mapToResponse(cargoPackage);
    }

    @Override
    @Transactional
    public PackageResponse reportFound(
            Long companyId,
            Long id
    ) {
        CargoPackage cargoPackage = getOwnedPackage(
                companyId,
                id
        );
        if (cargoPackage.getFlag() != PackageFlag.NOT_FOUND) {
            throw new AppException(ErrorCode.PACKAGE_NOT_FLAGGED);
        }
        cargoPackage.setFlag(null);
        packageRepository.save(cargoPackage);
        if (auditLogRepository != null) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("packageId", cargoPackage.getId());
            values.put("packageCode", cargoPackage.getPackageCode());
            values.put("flag", PackageFlag.NOT_FOUND.name());
            auditLogRepository.save(AuditLog.builder()
                    .companyId(companyId)
                    .actionType("PACKAGE_FOUND")
                    .entityName("CargoPackage")
                    .entityId(String.valueOf(cargoPackage.getId()))
                    .user(currentUserService != null ? currentUserService.getCurrentUser() : null)
                    .newValues(values)
                    .createdAt(Instant.now())
                    .build());
        }
        return mapToResponse(cargoPackage);
    }

    // =====================================================
    // DELETE
    // =====================================================

    @Override
    @Transactional
    public void deletePackage(
            Long companyId,
            Long id
    ) {
        Set<Long> tripIds = packedCargoTrips.lock(companyId, id, null);
        CargoPackage cargoPackage = getOwnedPackage(
                companyId,
                id
        );

        if (cargoPackage.getStatus() == PackageStatus.LOADED
                || cargoPackage.getStatus() == PackageStatus.DELIVERED
                || cargoPackage.getStatus() == PackageStatus.RETURNED
                || cargoPackage.getStatus() == PackageStatus.CANCELLED) {
            throw new IllegalStateException(
                    "Không thể xóa kiện ở trạng thái hiện tại"
            );
        }


        TransportOrder order = cargoPackage.getOrder();
        packedCargoTrips.lockRuns(tripIds);

// Xóa packing profile trước để tránh vi phạm khóa ngoại.
        if (packingProfileRepository != null) {
            packingProfileRepository.deleteByCargoPackageId(
                    cargoPackage.getId()
            );

// Đảm bảo lệnh DELETE profile được thực thi trước
// khi xóa CargoPackage.
            packingProfileRepository.flush();
        }

// Xóa kiện vật lý.
        packageRepository.delete(cargoPackage);
        packageRepository.flush();

// Cập nhật lại tổng khối lượng đơn hàng nếu có.
        recalculateOrderTotalWeight(order);

        // Bớt một kiện khỏi chuyến là đầu vào xếp hàng đã đổi.
        packedCargoTrips.changed(tripIds);
    }


    // =====================================================
    // GET BY ID
    // =====================================================

    @Override
    @Transactional(readOnly = true)
    public PackageResponse getPackageById(
            Long companyId,
            Long id
    ) {
        CargoPackage cargoPackage = getOwnedPackage(
                companyId,
                id
        );

        PackageResponse response = mapToResponse(cargoPackage);
        fillSourceGroupSize(companyId, List.of(response));
        return response;
    }

    // =====================================================
    // GET ALL
    // =====================================================

    @Override
    @Transactional(readOnly = true)
    public Page<PackageResponse> getAllPackages(
            Long companyId,
            Long orderId,
            Long packageTypeId,
            Pageable pageable
    ) {
        return getAllPackages(companyId, orderId, packageTypeId, null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PackageResponse> getPackagesByIds(
            Long companyId,
            List<Long> ids
    ) {
        if (ids == null
                || ids.isEmpty()
                || ids.size() > 200
                || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        // Loại bỏ ID trùng, giữ nguyên thứ tự đầu vào.
        List<Long> packageIds = ids.stream()
                .distinct()
                .toList();

        // 1. Batch load packages + package type.
        List<CargoPackage> packages =
                packageRepository.findAllByCompanyIdAndIdsWithType(
                        companyId,
                        packageIds
                );

        Map<Long, CargoPackage> packagesById =
                packages.stream()
                        .collect(Collectors.toMap(
                                CargoPackage::getId,
                                Function.identity()
                        ));

        // Không trả về kiện không tồn tại hoặc thuộc công ty khác.
        if (packagesById.size() != packageIds.size()) {
            throw new AppException(ErrorCode.PACKAGE_NOT_FOUND);
        }

        // 2. Batch load packing profiles.
        Map<Long, CargoPackagePackingProfile> profilesByPackageId =
                packingProfileRepository == null
                        ? Map.of()
                        : packingProfileRepository
                        .findByCargoPackageIdIn(packageIds)
                        .stream()
                        .collect(Collectors.toMap(
                                profile -> profile
                                        .getCargoPackage()
                                        .getId(),
                                Function.identity()
                        ));

        // 3. Mapping DTO, không gọi thêm Repository.
        List<PackageResponse> responses = packageIds.stream()
                .map(id -> mapToResponse(
                        packagesById.get(id),
                        profilesByPackageId.get(id)
                ))
                .toList();
        fillSourceGroupSize(companyId, responses);
        return responses;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PackageResponse> getAllPackages(
            Long companyId, Long orderId, Long packageTypeId, String packageCode, Pageable pageable
    ) {
        return searchPackages(companyId, orderId, packageTypeId, packageCode, null, null, null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PackageResponse> searchPackages(
            Long companyId,
            Long orderId,
            Long packageTypeId,
            String packageCode,
            String search,
            PackageStatus status,
            fu.se184491.loadmaster_be.constant.cargo.HandlingClass handlingClass,
            Pageable pageable
    ) {
        return searchPackages(
                companyId,
                orderId,
                packageTypeId,
                packageCode,
                search,
                status,
                handlingClass,
                pageable,
                null
        );
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PackageResponse> searchPackages(
            Long companyId,
            Long orderId,
            Long packageTypeId,
            String packageCode,
            String search,
            PackageStatus status,
            fu.se184491.loadmaster_be.constant.cargo.HandlingClass handlingClass,
            Pageable pageable,
            Long deliveryRequirementId
    ) {
        var page = fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.pageable(
                pageable, null, null, fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.PACKAGES);
        Specification<CargoPackage> spec =
                (root, query, cb) -> {

                    List<Predicate> predicates = new ArrayList<>();

                    // Fetch PackageType, tránh N+1.
                    // Không áp dụng fetch cho COUNT query.
                    if (deliveryRequirementId != null
                            && query != null
                            && CargoPackage.class.equals(query.getResultType())) {
                        root.fetch("packageType", JoinType.LEFT);
                    }

                    // Luôn giới hạn theo công ty.
                    predicates.add(
                            cb.equal(
                                    root.get("company").get("id"),
                                    companyId
                            )
                    );

                    if (packageCode != null) {
                        String exact = packageCode.trim()
                                .toLowerCase(Locale.ROOT);

                        predicates.add(exact.isEmpty()
                                ? cb.disjunction()
                                : cb.equal(
                                cb.lower(cb.trim(
                                        root.<String>get("packageCode")
                                )),
                                exact
                        ));
                    }

                    if (orderId != null) {
                        predicates.add(
                                cb.equal(
                                        root.get("order").get("id"),
                                        orderId
                                )
                        );
                    }

                    if (packageTypeId != null) {
                        predicates.add(
                                cb.equal(
                                        root.get("packageType").get("id"),
                                        packageTypeId
                                )
                        );
                    }

                    // Lọc kiện thuộc yêu cầu giao hàng.
                    if (deliveryRequirementId != null) {
                        var subquery = query.subquery(Long.class);

                        var requirement = subquery.from(
                                DeliveryRequirement.class
                        );

                        var requirementPackage = requirement.join(
                                "packages",
                                JoinType.INNER
                        );

                        subquery.select(
                                requirementPackage.<Long>get("id")
                        );

                        subquery.where(
                                cb.equal(
                                        requirement.get("id"),
                                        deliveryRequirementId
                                ),
                                cb.equal(
                                        requirement.get("company").get("id"),
                                        companyId
                                ),
                                cb.equal(
                                        requirementPackage.get("id"),
                                        root.get("id")
                                )
                        );

                        predicates.add(cb.exists(subquery));
                    }

                    return cb.and(
                            predicates.toArray(new Predicate[0])
                    );
                };


        Page<CargoPackage> packagePage =
                packageRepository.findAll(spec.and(
                                fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.packages(
                                        search, status, handlingClass, page.getSort())),
                        fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.window(page));

        if (packagePage.isEmpty()) {
            return packagePage.map(this::mapToResponse);
        }

        List<Long> packageIds = packagePage.getContent()
                .stream()
                .map(CargoPackage::getId)
                .toList();

        Map<Long, CargoPackagePackingProfile> profilesByPackageId =
                packingProfileRepository == null
                        ? Map.of()
                        : packingProfileRepository
                        .findByCargoPackageIdIn(packageIds)
                        .stream()
                        .collect(Collectors.toMap(
                                profile -> profile.getCargoPackage().getId(),
                                Function.identity()
                        ));

        Map<Long, DeliveryRequirementRepository.PackageRequirementInfo> infoByPackageId =
                deliveryRequirementRepository.findPackageRequirementInfo(
                                companyId,
                                packageIds
                        )
                        .stream()
                        .collect(Collectors.toMap(
                                DeliveryRequirementRepository.PackageRequirementInfo::getPackageId,
                                Function.identity()
                        ));

        Page<PackageResponse> mapped = packagePage.map(pkg -> {
            PackageResponse response = mapToResponse(
                    pkg,
                    profilesByPackageId.get(pkg.getId())
            );

            var info = infoByPackageId.get(pkg.getId());

            if (info != null) {
                response.setDeliveryRequirementId(
                        info.getDeliveryRequirementId()
                );
                response.setCustomerName(info.getCustomerName());
                response.setReceivedPackageCount(
                        Math.toIntExact(info.getReceivedPackageCount())
                );
                response.setExpectedPackageCount(
                        info.getExpectedPackageCount()
                );
            }

            return response;
        });
        fillSourceGroupSize(companyId, mapped.getContent());
        return mapped;

    }

    public static DeliveryRequirementDestination matchDestination(DeliveryRequirement requirement, String address) {
        if (requirement.getDestinations() == null || requirement.getDestinations().isEmpty()) {
            return null;
        }
        if (address == null || address.isBlank()) {
            return requirement.getDestinations().get(0);
        }
        String needle = address.trim();
        return requirement.getDestinations().stream()
                .filter(destination -> needle.equalsIgnoreCase(destination.getAddress())
                        || needle.equalsIgnoreCase(destination.getStopName()))
                .findFirst()
                .orElse(requirement.getDestinations().get(0));
    }
}
