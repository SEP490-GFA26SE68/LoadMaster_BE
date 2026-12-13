
package fu.se184491.loadmaster_be.service.trip.impl;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleStatus;
import fu.se184491.loadmaster_be.dto.request.trip.DriverResponse;
import fu.se184491.loadmaster_be.dto.request.trip.TripCreateRequest;
import fu.se184491.loadmaster_be.dto.response.trip.TripDetailResponse;
import fu.se184491.loadmaster_be.dto.response.trip.TripResponse;
import fu.se184491.loadmaster_be.dto.response.trip.TripStopResponse;
import fu.se184491.loadmaster_be.dto.response.trip.TripVehicleConfigResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.trip.DeliveryStop;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.Vehicle;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.trip.TripService;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import jakarta.persistence.criteria.JoinType;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class TripServiceImpl implements TripService {

    private final fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository cargoPackageRepository;
    private final CompanyWarehouseRepository companyWarehouseRepository;
    private final TripRepository tripRepository;
    private final fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility vehicleEligibility;
    private final VehicleRepository vehicleRepository;
    private final UserRepository userRepository;
    private final CurrentUserService currentUserService;
    private final DeliveryStopRepository deliveryStopRepository;
    private final DeliveryRequirementRepository deliveryRequirementRepository;
    private final RoutePlanRepository routePlanRepository;
    private final TripStatusService tripStatusService;
    private final fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository loadPlanRepository;
    private final fu.se184491.loadmaster_be.service.planning.RequirementCargoPriority requirementCargoPriority;

    @Transactional
    public TripResponse createTrip(TripCreateRequest request) {

        // 1. Lấy điều phối viên và công ty hiện tại.
        User creator = currentUserService.getCurrentUser();

        if (creator.getCompany() == null) {
            throw new AppException(
                    ErrorCode.USER_COMPANY_NOT_FOUND
            );
        }

        Long companyId = creator.getCompany().getId();

        // Kiểm tra kho xuất phát thuộc công ty đăng nhập.
        CompanyWarehouse warehouse = companyWarehouseRepository
                .findByIdAndCompanyId(
                        request.originWarehouseId(),
                        companyId
                )
                .orElseThrow(() ->
                        new AppException(ErrorCode.INVALID_INPUT)
                );

        // Không cho sử dụng kho đã ngừng hoạt động.
        if (!warehouse.isActive()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        // Kho phải có tọa độ để lập kế hoạch tuyến đường.
        if (warehouse.getLatitude() == null
                || warehouse.getLongitude() == null) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }


        // 2. Kiểm tra xe.
        Vehicle vehicle = vehicleEligibility.requireLocked(companyId, request.originWarehouseId(), request.vehicleId(), null);

        // 3. Kiểm tra tài xế (không bắt buộc).
        User driver = null;

        if (request.driverId() != null) {
            driver = userRepository
                    .findById(request.driverId())
                    .orElseThrow(() ->
                            new AppException(
                                    ErrorCode.USER_NOT_FOUND
                            )
                    );

            if (driver.getCompany() == null
                    || !companyId.equals(driver.getCompany().getId())) {
                throw new AppException(
                        ErrorCode.DRIVER_COMPANY_MISMATCH
                );
            }

            if (driver.getUserRoleType() != UserRole.DRIVER) {
                throw new AppException(
                        ErrorCode.USER_IS_NOT_DRIVER
                );
            }

            if (driver.getStatus() != UserStatus.ACTIVE) {
                throw new AppException(
                        ErrorCode.DRIVER_NOT_AVAILABLE
                );
            }
        }

        // 4. Sinh mã chuyến.
        String tripCode = "TRIP-"
                + UUID.randomUUID()
                .toString()
                .substring(0, 12)
                .toUpperCase();

        // 5. Tạo chuyến ở trạng thái DRAFT.
        Trip trip = Trip.builder()
                .company(creator.getCompany())
                .vehicle(vehicle)
                .driver(driver)
                .createdByDispatcher(creator)
                .tripCode(tripCode)
                .tripName(request.tripName().trim())
                .departureTime(request.departureTime())

                .originWarehouse(warehouse)
                .originName(warehouse.getWarehouseName())
                .originAddress(warehouse.getAddress())
                .originLatitude(warehouse.getLatitude())
                .originLongitude(warehouse.getLongitude())

                .status(TripStatus.DRAFT)
                .createdAt(Instant.now())
                .build();

        Trip savedTrip = tripRepository.save(trip);
        return toResponse(savedTrip);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DriverResponse> getDrivers() {
        User currentUser = currentUserService.getCurrentUser();

        if (currentUser.getCompany() == null) {
            throw new AppException(
                    ErrorCode.USER_COMPANY_NOT_FOUND
            );
        }

        Long companyId = currentUser.getCompany().getId();

        List<User> drivers =
                userRepository.findByCompanyIdAndUserRoleTypeAndStatus(
                        companyId,
                        UserRole.DRIVER,
                        UserStatus.ACTIVE
                );

        return drivers.stream()
                .map(driver -> new DriverResponse(
                        driver.getId(),
                        driver.getFullName()
                ))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public TripResponse getTripById(Long tripId) {

        // 1. Xác định công ty từ người đăng nhập.
        Long companyId = currentUserService.getCurrentCompanyId();

        // 2. Chỉ tìm chuyến thuộc công ty hiện tại.
        Trip trip = tripRepository
                .findByIdAndCompanyId(tripId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.TRIP_NOT_FOUND)
                );

        // 3. Trả DTO, không trả trực tiếp JPA Entity.
        return toResponse(trip);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TripResponse> getTrips(
            Pageable pageable,
            String search,
            TripStatus status,
            LocalDate fromDate,
            LocalDate toDate,
            Long vehicleId,
            Long driverId,
            boolean unassignedDriver
    ) {
        User currentUser = currentUserService.getCurrentUser();

        if (currentUser.getCompany() == null) {
            throw new AppException(ErrorCode.COMPANY_NOT_FOUND);
        }

        Long companyId = currentUser.getCompany().getId();

        Specification<Trip> spec = (root, query, cb) -> {

            // Chỉ fetch quan hệ khi lấy danh sách Trips.
            // Không fetch trong truy vấn COUNT của phân trang.
            if (query.getResultType() != Long.class
                    && query.getResultType() != long.class) {

                root.fetch("vehicle", JoinType.LEFT);
                root.fetch("driver", JoinType.LEFT);
            }

            return cb.equal(
                    root.get("company").get("id"),
                    companyId
            );
        };

        if (search != null && !search.isBlank()) {
            String keyword = "%" + search.trim().toLowerCase() + "%";

            spec = spec.and((root, query, cb) -> cb.or(
                    cb.like(cb.lower(root.get("tripName")), keyword),
                    cb.like(cb.lower(root.get("tripCode")), keyword)
            ));
        }

        if (status != null) {
            spec = spec.and((root, query, cb) ->
                    cb.equal(root.get("status"), status));
        }

        if (fromDate != null) {
            spec = spec.and((root, query, cb) ->
                    cb.greaterThanOrEqualTo(
                            root.get("departureTime"),
                            fromDate.atStartOfDay()
                    ));
        }

        if (toDate != null) {
            spec = spec.and((root, query, cb) ->
                    cb.lessThan(
                            root.get("departureTime"),
                            toDate.plusDays(1).atStartOfDay()
                    ));
        }

        if (vehicleId != null) {
            spec = spec.and((root, query, cb) ->
                    cb.equal(root.get("vehicle").get("id"), vehicleId));
        }

        if (unassignedDriver) {
            spec = spec.and((root, query, cb) ->
                    cb.isNull(root.get("driver")));
        } else if (driverId != null) {
            spec = spec.and((root, query, cb) ->
                    cb.equal(root.get("driver").get("id"), driverId));
        }


        Page<Trip> tripPage = tripRepository.findAll(spec, pageable);

        if (tripPage.isEmpty()) {
            return tripPage.map(this::toResponse);
        }

        List<Long> tripIds = tripPage.getContent()
                .stream()
                .map(Trip::getId)
                .toList();

// 1. Đếm số điểm giao theo chuyến
        Map<Long, Integer> stopCountByTrip = new HashMap<>();

        for (Object[] result :
                deliveryStopRepository.countStopsByTripIds(tripIds)) {

            Long tripId = (Long) result[0];
            Long count = (Long) result[1];

            stopCountByTrip.put(tripId, Math.toIntExact(count));
        }

// 2. Đếm số kiện thực tế theo chuyến
        Map<Long, Integer> packageCountByTrip = new HashMap<>();

        for (Object[] result :
                deliveryRequirementRepository.countPackagesByTripIds(tripIds)) {

            Long tripId = (Long) result[0];
            Long count = (Long) result[1];

            packageCountByTrip.put(tripId, Math.toIntExact(count));
        }

// 3. Kiểm tra chuyến đã tối ưu tuyến đường hay chưa
        Set<Long> tripsWithActiveRoutePlan = new HashSet<>(
                routePlanRepository.findTripIdsWithActiveRoutePlan(tripIds)
        );

// 4. Ánh xạ dữ liệu vào TripResponse
        return tripPage.map(trip -> toResponse(
                trip,
                stopCountByTrip.getOrDefault(trip.getId(), 0),
                packageCountByTrip.getOrDefault(trip.getId(), 0),
                tripsWithActiveRoutePlan.contains(trip.getId())
        ));

    }


    @Override
    @Transactional(readOnly = true)
    public TripDetailResponse getTripDetail(Long tripId) {
        Long companyId = currentUserService.getCurrentCompanyId();

        // Kiểm tra chuyến thuộc công ty đang đăng nhập.
        Trip trip = tripRepository
                .findByIdAndCompanyId(tripId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.TRIP_NOT_FOUND)
                );

        // Lấy Stops cùng Delivery Requirements trong một SELECT.
        List<TripStopResponse> stops = deliveryStopRepository
                .findByTripIdWithRequirementOrderByStopSequenceAsc(tripId)
                .stream()
                .map(TripStopResponse::fromEntity)
                .toList();

        return TripDetailResponse.builder()
                .trip(toResponse(trip))
                .stops(stops)
                .build();
    }


    @Override
    @Transactional
    public TripStopResponse assignRequirementToTrip(
            Long tripId,
            Long requirementId
    ) {
        Long companyId = currentUserService.getCurrentCompanyId();

        // 1. Kiểm tra Trip thuộc công ty đang đăng nhập.
        Trip trip = tripRepository
                .findByIdAndCompanyIdForUpdate(tripId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.TRIP_NOT_FOUND)
                );

        // 2. Chỉ phân chuyến khi Trip còn Nháp hoặc Đã lập kế hoạch
        //    (thêm điểm vào chuyến Đã lập kế hoạch đưa chuyến về Nháp, xem bước 9).
        if (trip.getStatus() != TripStatus.DRAFT
                && trip.getStatus() != TripStatus.PLANNED) {
            throw new AppException(ErrorCode.TRIP_NOT_EDITABLE);
        }

        // 3. Khóa yêu cầu để tránh hai Dispatcher gán trùng.
        DeliveryRequirement requirement =
                deliveryRequirementRepository
                        .findByIdAndCompanyIdForUpdate(
                                requirementId,
                                companyId
                        )
                        .orElseThrow(() ->
                                new AppException(
                                        ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND
                                )
                        );

        // 4. Kiểm tra yêu cầu chưa được phân chuyến.
        if (requirement.getStatus() != DeliveryRequirementStatus.PENDING
                || requirement.getTrip() != null) {
            throw new AppException(
                    ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION
            );
        }

        // 5. Kiểm tra yêu cầu đã tiếp nhận đủ kiện.
        Integer expected = requirement.getExpectedPackageCount();
        if (expected == null || expected < 1) {
            throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_COUNT_INVALID);
        }
        List<Long> packageIds = cargoPackageRepository.findIdsByRequirementId(requirementId);
        List<CargoPackage> packages = packageIds.isEmpty() ? List.of()
                : cargoPackageRepository.findAllByIdForUpdate(packageIds);
        for (CargoPackage cargo : packages) {
            if (cargo.getCompany() == null || !companyId.equals(cargo.getCompany().getId())) {
                throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_COMPANY_MISMATCH);
            }
            if (cargo.getFlag() != null) throw new AppException(ErrorCode.PACKAGE_FLAGGED);
            if (cargo.getOrder() != null && cargo.getOrder().getDeliveryStop() != null
                    && cargo.getOrder().getDeliveryStop().getTrip() != null
                    && cargo.getOrder().getDeliveryStop().getTrip().getStatus() != TripStatus.CANCELLED) {
                throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_ALREADY_ASSIGNED);
            }
        }
        if (!packageIds.isEmpty() && deliveryRequirementRepository.countOtherAssignedPackageLinks(packageIds, requirementId) > 0) {
            throw new AppException(ErrorCode.REQUIREMENT_PACKAGE_ALREADY_ASSIGNED);
        }
        // PENDING is the persisted initial state used by import/manual intake; there is no RECEIVED enum.
        long received = packages.stream().filter(p -> p.getStatus() == PackageStatus.PENDING).count();
        // Invalid linked state is a different failure from genuinely missing received packages.
        if (packages.size() != packageIds.size() || received != packages.size()) {
            throw new AppException(ErrorCode.REQUIREMENT_PACKAGES_INELIGIBLE);
        }
        if (received < expected) {
            throw new fu.se184491.loadmaster_be.exception.RequirementPackagesIncompleteException(expected, (int) received);
        }

        // 6. Đề phòng yêu cầu đã có điểm giao (bỏ qua điểm của chuyến đã huỷ).
        if (deliveryStopRepository
                .existsByDeliveryRequirementIdAndTrip_StatusNot(
                        requirementId,
                        TripStatus.CANCELLED
                )) {
            throw new AppException(ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION);
        }

        // 7. Tạo một điểm giao cho mỗi địa chỉ của yêu cầu (Excel nhiều điểm).
        int nextSequence =
                deliveryStopRepository.findMaxStopSequenceByTripId(
                        tripId
                ) + 1;

        List<fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination> destinations =
                requirement.getDestinations() == null || requirement.getDestinations().isEmpty()
                        ? List.of()
                        : requirement.getDestinations().stream()
                        .sorted(java.util.Comparator.comparing(
                                fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination::getSequenceNo,
                                java.util.Comparator.nullsLast(Integer::compareTo)))
                        .toList();

        DeliveryStop savedStop;
        if (destinations.isEmpty()) {
            DeliveryStop stop = DeliveryStop.builder()
                    .trip(trip)
                    .deliveryRequirement(requirement)
                    .stopSequence(nextSequence)
                    .stopName(requirement.getDestination())
                    .address(requirement.getDestination())
                    .latitude(requirement.getDestinationLat())
                    .longitude(requirement.getDestinationLng())
                    .status(DeliveryStopStatus.PENDING)
                    .build();
            savedStop = deliveryStopRepository.save(stop);
        } else {
            savedStop = null;
            for (fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination destination : destinations) {
                DeliveryStop stop = DeliveryStop.builder()
                        .trip(trip)
                        .deliveryRequirement(requirement)
                        .requirementDestination(destination)
                        .stopSequence(nextSequence++)
                        .stopName(destination.getStopName() != null ? destination.getStopName() : destination.getAddress())
                        .address(destination.getAddress())
                        .latitude(destination.getLatitude())
                        .longitude(destination.getLongitude())
                        .status(DeliveryStopStatus.PENDING)
                        .build();
                DeliveryStop persisted = deliveryStopRepository.save(stop);
                if (savedStop == null) {
                    savedStop = persisted;
                }
            }
        }

        requirement.setTrip(trip);
        requirement.setStatus(DeliveryRequirementStatus.ASSIGNED);

        // 9. Kiện của yêu cầu vào kế hoạch chuyến.
        for (CargoPackage cargoPackage : requirement.getPackages()) {
            if (cargoPackage.getStatus() == PackageStatus.PENDING) {
                cargoPackage.setStatus(PackageStatus.PLANNED);
            }
        }
        requirementCargoPriority.apply(packages, requirement.getPriority());

        // Hàng của chuyến vừa thêm: phương án xếp đã có tính cho hàng cũ, thành lỗi thời.
        loadPlanRepository.markStaleByTripId(tripId);

        // 10. Thêm điểm giao làm tuyến đã tối ưu không còn đúng: bỏ tuyến, chuyến về Nháp.
        if (trip.getStatus() == TripStatus.PLANNED || trip.getRoutePlan() != null) {
            tripStatusService.invalidateRoute(
                    trip,
                    currentUserService.getCurrentUser().getId()
            );
        }

        return TripStopResponse.fromEntity(savedStop);
    }

    @Override
    @Transactional(readOnly = true)
    public TripVehicleConfigResponse getTripVehicleConfig(Long tripId) {
        Long companyId = currentUserService.getCurrentCompanyId();

        // Chỉ cho phép xem chuyến thuộc công ty hiện tại.
        Trip trip = tripRepository
                .findByIdAndCompanyId(tripId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.TRIP_NOT_FOUND)
                );

        Vehicle vehicle = trip.getVehicle();

        if (vehicle == null || vehicle.getVehicleType() == null) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        VehicleType type = vehicle.getVehicleType();

        List<TripVehicleConfigResponse.Obstacle> obstacles =
                type.getObstacles().stream()
                        .map(obstacle -> new TripVehicleConfigResponse.Obstacle(
                                obstacle.getId(),
                                obstacle.getName(),
                                obstacle.getType().name(),
                                obstacle.getX(),
                                obstacle.getY(),
                                obstacle.getZ(),
                                obstacle.getLength(),
                                obstacle.getWidth(),
                                obstacle.getHeight(),
                                obstacle.getLoadBearing()
                        ))
                        .toList();

        return new TripVehicleConfigResponse(
                vehicle.getId(),
                vehicle.getName(),
                vehicle.getLicensePlate(),

                type.getId(),
                type.getName(),

                type.getInnerLength(),
                type.getInnerWidth(),
                type.getInnerHeight(),

                type.getDoorWidth(),
                type.getDoorHeight(),

                type.getMaxPayloadKg(),
                type.getFrontAxleLimitKg(),
                type.getRearAxleLimitKg(),
                type.getMaxCogOffsetRatio(),

                type.getFrontAxleX(),
                type.getRearAxleX(),
                type.getEmptyFrontAxleLoadKg(),
                type.getEmptyRearAxleLoadKg(),

                obstacles,
                fu.se184491.loadmaster_be.constant.vehicle.VehicleBodyStyle.nameOf(type)
        );
    }


    private TripResponse toResponse(Trip trip) {
        return TripResponse.builder()
                .id(trip.getId())
                .tripCode(trip.getTripCode())
                .tripName(trip.getTripName())
                .companyId(trip.getCompany() != null ? trip.getCompany().getId() : null)
                .vehicleId(trip.getVehicle().getId())
                .vehicleName(trip.getVehicle().getName())
                .licensePlate(trip.getVehicle().getLicensePlate())
                .driverId(trip.getDriver() != null ? trip.getDriver().getId() : null)
                .driverName(trip.getDriver() != null ? trip.getDriver().getFullName() : null)
                .createdByDispatcherId(trip.getCreatedByDispatcher().getId())
                .departureTime(trip.getDepartureTime())
                .originWarehouseId(trip.getOriginWarehouse() == null ? null : trip.getOriginWarehouse().getId())
                .originName(trip.getOriginName())
                .originAddress(trip.getOriginAddress())
                .originLatitude(trip.getOriginLatitude())
                .originLongitude(trip.getOriginLongitude())
                .status(trip.getStatus())
                .cancelReason(trip.getCancelReason())
                .cancelledFromStatus(trip.getCancelledFromStatus())
                .cancelReturnedCount(trip.getCancelReturnedCount())
                .createdAt(trip.getCreatedAt())
                .build();
    }


    private TripResponse toResponse(
            Trip trip,
            int stopCount,
            int packageCount,
            boolean hasActiveRoutePlan
    ) {
        return TripResponse.builder()
                .id(trip.getId())
                .tripCode(trip.getTripCode())
                .tripName(trip.getTripName())
                .companyId(
                        trip.getCompany() != null
                                ? trip.getCompany().getId()
                                : null
                )
                .vehicleId(trip.getVehicle().getId())
                .vehicleName(trip.getVehicle().getName())
                .licensePlate(trip.getVehicle().getLicensePlate())
                .driverId(
                        trip.getDriver() != null
                                ? trip.getDriver().getId()
                                : null
                )
                .driverName(
                        trip.getDriver() != null
                                ? trip.getDriver().getFullName()
                                : null
                )
                .createdByDispatcherId(
                        trip.getCreatedByDispatcher().getId()
                )
                .departureTime(trip.getDepartureTime())
                .originWarehouseId(trip.getOriginWarehouse() == null ? null : trip.getOriginWarehouse().getId())
                .originName(trip.getOriginName())
                .originAddress(trip.getOriginAddress())
                .originLatitude(trip.getOriginLatitude())
                .originLongitude(trip.getOriginLongitude())
                .status(trip.getStatus())
                .cancelReason(trip.getCancelReason())
                .cancelledFromStatus(trip.getCancelledFromStatus())
                .cancelReturnedCount(trip.getCancelReturnedCount())
                .createdAt(trip.getCreatedAt())
                .stopCount(stopCount)
                .packageCount(packageCount)
                .hasActiveRoutePlan(hasActiveRoutePlan)
                .build();
    }



}
