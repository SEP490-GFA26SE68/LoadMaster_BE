package fu.se184491.loadmaster_be.service.planning.Impl;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.dto.request.planning.DeliveryRequirementRequest;
import fu.se184491.loadmaster_be.dto.request.planning.ExtendDeliveryDeadlineRequest;
import fu.se184491.loadmaster_be.dto.request.planning.UpdateDeliveryRequirementRequest;
import fu.se184491.loadmaster_be.dto.request.planning.UpdateRequirementCoordinatesRequest;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.dto.response.planning.RequirementExcelPreview;
import fu.se184491.loadmaster_be.entity.Customer;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.common.AuditLog;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.customer.CustomerRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementFileRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import fu.se184491.loadmaster_be.service.planning.RequirementListQuery;
import fu.se184491.loadmaster_be.service.planning.PackageDestinations;
import fu.se184491.loadmaster_be.service.planning.RequirementPackageResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static fu.se184491.loadmaster_be.constant.cargo.PackageStatus.RETURNED;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DeliveryRequirementServiceImpl implements DeliveryRequirementService {

    private final DeliveryRequirementRepository deliveryRequirementRepository;
    private final CustomerRepository customerRepository;
    private final DeliveryStopRepository deliveryStopRepository;
    private final AuditLogRepository auditLogRepository;
    private final UserRepository userRepository;
    private final CargoPackageRepository cargoPackageRepository;
    private final RequirementPackageResolver requirementPackageResolver;
    private final DeliveryRequirementFileRepository deliveryRequirementFileRepository;
    private final CompanyWarehouseRepository companyWarehouseRepository;


    private record PackageSummary(
            Long packageId,
            boolean returned,
            BigDecimal actualWeightKg
    ) {}

    @Override
    @Transactional
    public DeliveryRequirementResponse create(
            Long companyId,
            Long userId,
            DeliveryRequirementRequest request
    ) {
        Customer customer = customerRepository
                .findById(request.getCustomerId())
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT));

        // Không cho phép lấy khách hàng thuộc công ty logistics khác.
        if (customer.getCompany() == null
                || !companyId.equals(customer.getCompany().getId())) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        User creator = userRepository.findById(userId)
                .filter(u -> u.getCompany() != null && companyId.equals(u.getCompany().getId()))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        DeliveryRequirement requirement = DeliveryRequirement.builder()
                .region(resolveRegion(companyId, creator, request.getOriginWarehouseId()))
                .company(Company.builder().id(companyId).build())
                .customer(customer)
                .destination(request.getDestination().trim())
                .destinationLat(request.getDestinationLat())
                .destinationLng(request.getDestinationLng())
                .deadline(request.getDeadline())
                .priority(request.getPriority())
                .expectedPackageCount(request.getExpectedPackageCount())
                .note(request.getNote() == null ? null : request.getNote().trim())
                .status(DeliveryRequirementStatus.PENDING)
                .createdBy(creator)
                // Kiện điều phối viên chọn từ kho kiện; kho vẫn bổ sung kiện sau khi tiếp nhận hàng.
                .packages(requirementPackageResolver.resolve(companyId, null, request.getPackageIds()))
                .build();
        requirement.getDestinations().add(DeliveryRequirementDestination.builder()
                .requirement(requirement)
                .sequenceNo(1)
                .stopName(request.getDestination().trim())
                .address(request.getDestination().trim())
                .latitude(request.getDestinationLat())
                .longitude(request.getDestinationLng())
                .build());

        DeliveryRequirement saved =
                deliveryRequirementRepository.save(requirement);
        // Kiện có thể còn mang điểm đến của yêu cầu giữ nó trước đây.
        requirement.getPackages().forEach(pkg -> PackageDestinations.join(requirement, pkg));

        return toResponse(saved);
    }

    private Region resolveRegion(Long companyId, User creator, Long originWarehouseId) {
        if (creator.getUserRoleType() == UserRole.MANAGER) {
            if (originWarehouseId == null) {
                throw new AppException(ErrorCode.INVALID_INPUT, "Vui lòng chọn kho xuất phát");
            }
            return companyWarehouseRepository.findByIdAndCompanyId(originWarehouseId, companyId)
                    .filter(CompanyWarehouse::isActive)
                    .map(CompanyWarehouse::getRegion)
                    .orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT,
                            "Vui lòng chọn kho đang hoạt động và đã gán vùng trong công ty"));
        }
        if (creator.getRegion() == null) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Người tạo chưa có vùng làm việc");
        }
        return creator.getRegion();
    }

    @Override
    public DeliveryRequirementResponse getById(Long companyId, Long id) {
        DeliveryRequirement requirement = deliveryRequirementRepository
                .findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
        return toResponse(requirement);
    }

    @Override
    public Page<DeliveryRequirementResponse> list(
            Long companyId,
            DeliveryRequirementStatus status,
            LocalDateTime deadlineFrom,
            LocalDateTime deadlineTo,
            Pageable pageable
    ) {
        return search(companyId, null, status == null ? null : status.name(), null, deadlineFrom, deadlineTo, false, pageable);
    }

    @Override
    public Page<DeliveryRequirementResponse> search(Long companyId, String search, String status, String priority,
            LocalDateTime deadlineFrom, LocalDateTime deadlineTo, boolean exclusive, Pageable pageable) {
        RequirementListQuery.validate(status, priority, deadlineFrom, deadlineTo, pageable);
        var spec = RequirementListQuery.spec(
                companyId, search, status, priority, deadlineFrom, deadlineTo, exclusive, pageable.getSort());
        Page<DeliveryRequirement> page =
                deliveryRequirementRepository.findAll(
                        spec,
                        PageRequest.of(
                                pageable.getPageNumber(),
                                pageable.getPageSize()
                        )
                );

        if (page.isEmpty()) {
            return page.map(this::toResponse);
        }

        List<Long> requirementIds = page.getContent()
                .stream()
                .map(DeliveryRequirement::getId)
                .toList();

        Map<Long, List<PackageSummary>> packagesByRequirementId =
                new HashMap<>();

        for (var row : deliveryRequirementRepository
                .findPackageInfoByRequirementIds(companyId, requirementIds)) {

            packagesByRequirementId
                    .computeIfAbsent(
                            row.getRequirementId(),
                            ignored -> new ArrayList<>()
                    )
                    .add(new PackageSummary(
                            row.getPackageId(),
                            PackageStatus.RETURNED.name()
                                    .equals(row.getPackageStatus()),
                            null
                    ));
        }

        Map<Long, Long> droppedByRequirementId =
                cargoPackageRepository
                        .countDroppedByRequirementIds(
                                companyId,
                                requirementIds
                        )
                        .stream()
                        .collect(Collectors.toMap(
                                CargoPackageRepository
                                        .DroppedRequirementCount
                                        ::getRequirementId,
                                CargoPackageRepository
                                        .DroppedRequirementCount
                                        ::getDroppedCount
                        ));

        return page.map(requirement ->
                toResponse(
                        requirement,
                        droppedByRequirementId.getOrDefault(
                                requirement.getId(), 0L
                        ),
                        packagesByRequirementId.getOrDefault(
                                requirement.getId(), List.of()
                        )
                )
        );
    }


    @Override
    @Transactional
    public DeliveryRequirementResponse update(
            Long companyId,
            Long id,
            UpdateDeliveryRequirementRequest request
    ) {
        DeliveryRequirement requirement = deliveryRequirementRepository
                .findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new AppException(
                        ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND
                ));

        // Chỉ cho chỉnh sửa khi yêu cầu chưa được đưa vào chuyến.

        boolean assignedToTrip = requirement.getTrip() != null;

        if (!assignedToTrip
                && requirement.getStatus() != DeliveryRequirementStatus.PENDING) {
            throw new AppException(
                    ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION
            );
        }

        if (assignedToTrip) {
            Trip trip = requirement.getTrip();

            if (trip.getStatus() != TripStatus.DRAFT
                    && trip.getStatus() != TripStatus.PLANNED) {
                throw new AppException(
                        ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION
                );
            }

            // Khi đã vào Trip, request chỉ được chứa
            // deadline và priority.
            if (request.getCustomerId() != null
                    || request.getDestination() != null
                    || request.getDestinationLat() != null
                    || request.getDestinationLng() != null
                    || request.getExpectedPackageCount() != null
                    || request.getNote() != null
                    || request.getPackageIds() != null) {
                throw new AppException(ErrorCode.INVALID_INPUT);
            }

            if (request.getDeadline() != null) {
                requirement.setDeadline(request.getDeadline());
            }

            if (request.getPriority() != null) {
                requirement.setPriority(request.getPriority());
            }

            return toResponse(requirement);
        }


        boolean hasPackages = !requirement.getPackages().isEmpty();

        // Khi đã nhận kiện, không cho đổi chủ hàng hoặc điểm giao.
        if (hasPackages) {
            if (request.getCustomerId() != null
                    && !request.getCustomerId().equals(
                    requirement.getCustomer() == null
                            ? null
                            : requirement.getCustomer().getId()
            )) {
                throw new AppException(ErrorCode.INVALID_INPUT);
            }

            if (request.getDestination() != null
                    && !request.getDestination().trim()
                    .equals(requirement.getDestination())) {
                throw new AppException(ErrorCode.INVALID_INPUT);
            }

            if (request.getDestinationLat() != null
                    && (requirement.getDestinationLat() == null
                    || request.getDestinationLat().compareTo(
                    requirement.getDestinationLat()) != 0)) {
                throw new AppException(ErrorCode.INVALID_INPUT);
            }

            if (request.getDestinationLng() != null
                    && (requirement.getDestinationLng() == null
                    || request.getDestinationLng().compareTo(
                    requirement.getDestinationLng()) != 0)) {
                throw new AppException(ErrorCode.INVALID_INPUT);
            }
        } else {
            // Chưa có kiện: cho phép đổi khách hàng.
            if (request.getCustomerId() != null) {
                Customer customer = customerRepository
                        .findById(request.getCustomerId())
                        .orElseThrow(() -> new AppException(
                                ErrorCode.INVALID_INPUT
                        ));

                if (customer.getCompany() == null
                        || !companyId.equals(customer.getCompany().getId())) {
                    throw new AppException(ErrorCode.INVALID_INPUT);
                }

                requirement.setCustomer(customer);
            }

            // Chưa có kiện: cho phép đổi điểm giao.
            if (request.getDestination() != null) {
                String destination = request.getDestination().trim();

                if (destination.isEmpty()) {
                    throw new AppException(ErrorCode.INVALID_INPUT);
                }

                requirement.setDestination(destination);
            }

            if (request.getDestinationLat() != null) {
                requirement.setDestinationLat(request.getDestinationLat());
            }

            if (request.getDestinationLng() != null) {
                requirement.setDestinationLng(request.getDestinationLng());
            }
        }

        // Các trường được cập nhật khi yêu cầu còn PENDING.
        if (request.getDeadline() != null) {
            requirement.setDeadline(request.getDeadline());
        }

        if (request.getPriority() != null) {
            requirement.setPriority(request.getPriority());
        }

        if (request.getExpectedPackageCount() != null) {
            requirement.setExpectedPackageCount(
                    request.getExpectedPackageCount()
            );
        }

        if (request.getNote() != null) {
            requirement.setNote(request.getNote().trim());
        }

        // Thay cả tập kiện của yêu cầu còn chờ xếp chuyến; kiện bỏ ra quay về kho kiện.
        if (request.getPackageIds() != null) {
            var packages = requirementPackageResolver.resolve(companyId, requirement.getId(), request.getPackageIds());
            Set<Long> before = requirement.getPackages().stream().map(CargoPackage::getId).collect(Collectors.toSet());
            Set<Long> after = packages.stream().map(CargoPackage::getId).collect(Collectors.toSet());
            requirement.getPackages().stream().filter(pkg -> !after.contains(pkg.getId())).forEach(PackageDestinations::leave);
            requirement.getPackages().clear();
            requirement.getPackages().addAll(packages);
            packages.stream().filter(pkg -> !before.contains(pkg.getId()))
                    .forEach(pkg -> PackageDestinations.join(requirement, pkg));
        }
        PackageDestinations.repair(requirement);

        return toResponse(requirement);
    }


    @Override
    @Transactional
    public void delete(Long companyId, Long id) {
        DeliveryRequirement requirement = deliveryRequirementRepository
                .findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new AppException(
                        ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND
                ));

        if (requirement.getStatus() != DeliveryRequirementStatus.PENDING
                || requirement.getTrip() != null
                || !requirement.getPackages().isEmpty()) {
            throw new AppException(
                    ErrorCode.DELIVERY_REQUIREMENT_NOT_PENDING
            );
        }

        deliveryRequirementRepository.delete(requirement);
    }


    @Override
    @Transactional
    public DeliveryRequirementResponse updateCoordinates(
            Long companyId,
            Long id,
            UpdateRequirementCoordinatesRequest request
    ) {
        DeliveryRequirement requirement =
                deliveryRequirementRepository
                        .findByIdAndCompanyId(id, companyId)
                        .orElseThrow(() -> new AppException(
                                ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND
                        ));

        // Chỉ được bổ sung tọa độ còn thiếu,
        // không thay đổi vị trí đã xác nhận.
        if (requirement.getDestinationLat() != null
                || requirement.getDestinationLng() != null) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        Trip trip = requirement.getTrip();

        if (trip != null) {
            // Không thay đổi điểm giao khi chuyến đã bắt đầu xếp hàng.
            if (trip.getStatus() != TripStatus.DRAFT
                    && trip.getStatus() != TripStatus.PLANNED) {
                throw new AppException(
                        ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION
                );
            }

            List<DeliveryStop> stops =
                    deliveryStopRepository
                            .findByTripIdAndDeliveryRequirementId(
                                    trip.getId(),
                                    requirement.getId()
                            );

            // Nếu yêu cầu đã vào chuyến nhưng không tìm được
            // điểm giao, dữ liệu đang không nhất quán.
            if (stops.isEmpty()) {
                throw new AppException(ErrorCode.INVALID_INPUT);
            }

            // Chỉ bổ sung tọa độ cho điểm giao chưa có tọa độ.
            // Không ghi đè các tọa độ đã được xác nhận.
            for (DeliveryStop stop : stops) {
                if (stop.getLatitude() != null
                        || stop.getLongitude() != null) {
                    throw new AppException(ErrorCode.INVALID_INPUT);
                }

                stop.setLatitude(request.destinationLat());
                stop.setLongitude(request.destinationLng());
            }
        }

        requirement.setDestinationLat(request.destinationLat());
        requirement.setDestinationLng(request.destinationLng());

        return toResponse(requirement);
    }


    @Override
    @Transactional
    public DeliveryRequirementResponse markAssigned(Long companyId, Long id) {
        DeliveryRequirement requirement = findByTenant(companyId, id);
        requireStatus(requirement, DeliveryRequirementStatus.PENDING);
        requirement.setStatus(DeliveryRequirementStatus.ASSIGNED);
        return toResponse(requirement);
    }

    @Override
    @Transactional
    public DeliveryRequirementResponse markInTrip(Long companyId, Long id) {
        DeliveryRequirement requirement = findByTenant(companyId, id);
        requireStatus(requirement, DeliveryRequirementStatus.ASSIGNED);
        requirement.setStatus(DeliveryRequirementStatus.IN_TRIP);
        return toResponse(requirement);
    }



    @Override
    @Transactional
    public DeliveryRequirementResponse extendDeadline(
            Long companyId,
            Long userId,
            Long requirementId,
            ExtendDeliveryDeadlineRequest request
    ) {
        DeliveryRequirement requirement = deliveryRequirementRepository
                .findByIdAndCompanyId(requirementId, companyId)
                .orElseThrow(() -> new AppException(
                        ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND
                ));

        Trip trip = requirement.getTrip();

        // Chỉ gia hạn khi chuyến đang vận chuyển.
        if (trip == null || trip.getStatus() != TripStatus.IN_TRANSIT) {
            throw new AppException(
                    ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION
            );
        }

        LocalDateTime oldDeadline = requirement.getDeadline();
        LocalDateTime newDeadline = request.getNewDeadline();

        if (newDeadline == null
                || !newDeadline.isAfter(LocalDateTime.now())
                || (oldDeadline != null
                && !newDeadline.isAfter(oldDeadline))) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        String reason = request.getReason() == null
                ? ""
                : request.getReason().trim();

        if (reason.isBlank()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        // Chỉ cập nhật deadline, không thay đổi ETA hoặc thông tin điểm giao.
        requirement.setDeadline(newDeadline);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT));

        if (user.getCompany() == null
                || !companyId.equals(user.getCompany().getId())) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        AuditLog auditLog = AuditLog.builder()
                .companyId(companyId)
                .user(user)
                .actionType("DELIVERY_DEADLINE_EXTENDED")
                .entityName("DeliveryRequirement")
                .entityId(requirementId.toString())
                .oldValues(Map.of(
                        "deadline", oldDeadline == null
                                ? ""
                                : oldDeadline.toString()
                ))
                .newValues(Map.of(
                        "deadline", newDeadline.toString(),
                        "reason", reason,
                        "tripId", trip.getId()
                ))
                .createdAt(Instant.now())
                .build();

        auditLogRepository.save(auditLog);

        return toResponse(requirement);
    }



    private DeliveryRequirement findByTenant(Long companyId, Long id) {
        return deliveryRequirementRepository.findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
    }

    private void requireStatus(
            DeliveryRequirement requirement,
            DeliveryRequirementStatus expectedStatus
    ) {
        if (requirement.getStatus() != expectedStatus) {
            throw new AppException(ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION);
        }
    }

    private DeliveryRequirementResponse toResponse(
            DeliveryRequirement requirement
    ) {
        long dropped = cargoPackageRepository != null
                && requirement.getId() != null
                ? cargoPackageRepository.countByDroppedRequirementId(
                requirement.getId())
                : 0;

        return toResponse(requirement, dropped);
    }

    private DeliveryRequirementResponse toResponse(
            DeliveryRequirement requirement,
            long dropped
    ) {
        List<PackageSummary> summaries = requirement.getPackages()
                .stream()
                .map(pkg -> new PackageSummary(
                        pkg.getId(),
                        pkg.getStatus() == PackageStatus.RETURNED,
                        pkg.getActualWeightKg()
                ))
                .toList();

        return toResponse(requirement, dropped, summaries);
    }
    private DeliveryRequirementResponse toResponse(
            DeliveryRequirement requirement,
            long dropped,
            List<PackageSummary> packageSummaries
    ) {
        Customer customer = requirement.getCustomer();

        List<Long> packageIds = packageSummaries.stream()
                .map(PackageSummary::packageId)
                .sorted()
                .toList();

        long returned = packageSummaries.stream()
                .filter(PackageSummary::returned)
                .count();
        BigDecimal totalWeightKg = packageSummaries.stream()
                .map(PackageSummary::actualWeightKg)
                .filter(Objects::nonNull)
                .reduce(BigDecimal::add)
                .orElse(null);

        if (packageSummaries.isEmpty()) {
            totalWeightKg = BigDecimal.ZERO;
        }

        return DeliveryRequirementResponse.builder()
                .id(requirement.getId())
                .companyId(requirement.getCompany().getId())
                .region(requirement.getRegion())

                // Khách hàng gửi hàng
                .customerId(customer == null ? null : customer.getId())
                .customerName(customer == null ? null : customer.getName())

                // Thông tin giao hàng
                .destination(requirement.getDestination())
                .destinationLat(requirement.getDestinationLat())
                .destinationLng(requirement.getDestinationLng())
                .destinations(destinationsOf(requirement))
                .hasExcelFile(requirement.getId() != null
                        && deliveryRequirementFileRepository != null
                        && deliveryRequirementFileRepository.existsByRequirementId(requirement.getId()))
                .deadline(requirement.getDeadline())
                .priority(requirement.getPriority())

                // Thông tin kiện hàng
                .expectedPackageCount(requirement.getExpectedPackageCount())
                .receivedPackageCount(packageIds.size())
                .packageIds(packageIds)
                .totalWeightKg(totalWeightKg)

                // Thông tin yêu cầu và chuyến
                .note(requirement.getNote())
                .status(requirement.getStatus())
                .droppedPackageCount((int) dropped)
                .shortDelivered(dropped > 0 || returned > 0)
                .tripId(requirement.getTrip() == null
                        ? null
                        : requirement.getTrip().getId())
                .tripCode(requirement.getTrip() == null
                        ? null
                        : requirement.getTrip().getTripCode())
                // Thông tin tạo
                .createdBy(requirement.getCreatedBy() == null
                        ? null
                        : requirement.getCreatedBy().getId())
                .createdByName(requirement.getCreatedBy() == null
                        ? null
                        : requirement.getCreatedBy().getFullName())
                .createdAt(requirement.getCreatedAt())

                .build();
    }

    private List<RequirementExcelPreview.Destination> destinationsOf(DeliveryRequirement requirement) {
        if (requirement.getDestinations() == null || requirement.getDestinations().isEmpty()) {
            return List.of();
        }
        Map<Long, Integer> counts = new HashMap<>();
        if (requirement.getPackages() != null) {
            for (var pkg : requirement.getPackages()) {
                if (pkg.getRequirementDestination() != null && pkg.getRequirementDestination().getId() != null) {
                    counts.merge(pkg.getRequirementDestination().getId(), 1, Integer::sum);
                }
            }
        }
        List<DeliveryRequirementDestination> unique = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (DeliveryRequirementDestination destination : requirement.getDestinations()) {
            if (destination.getId() != null && !seen.add(destination.getId())) {
                continue;
            }
            unique.add(destination);
        }
        unique.sort(Comparator.comparing(
                DeliveryRequirementDestination::getSequenceNo,
                Comparator.nullsLast(Integer::compareTo)));
        return unique.stream()
                .map(destination -> new RequirementExcelPreview.Destination(
                        destination.getStopName(),
                        destination.getAddress(),
                        counts.getOrDefault(destination.getId(), 0),
                        destination.getLatitude(),
                        destination.getLongitude(),
                        destination.getDeadline()))
                .toList();
    }

}
