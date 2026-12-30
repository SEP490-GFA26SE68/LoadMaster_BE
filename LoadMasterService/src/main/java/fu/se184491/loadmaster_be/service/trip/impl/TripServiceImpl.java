package fu.se184491.loadmaster_be.service.trip.impl;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.cargo.PackageStatus;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.constant.optimization.LoadingExecutionStatus;
import fu.se184491.loadmaster_be.constant.trip.DeliveryStopStatus;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleBodyStyle;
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
import fu.se184491.loadmaster_be.exception.RequirementPackagesIncompleteException;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.account.UserRepository;
import fu.se184491.loadmaster_be.repository.cargo.CargoPackageRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.warehouse.LoadingExecutionRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.repository.route.RoutePlanRepository;
import fu.se184491.loadmaster_be.repository.trip.DeliveryStopRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository;
import fu.se184491.loadmaster_be.service.company.RegionalRules;
import fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs;
import fu.se184491.loadmaster_be.service.planning.PackageDestinations;
import fu.se184491.loadmaster_be.service.planning.RequirementCargoPriority;
import fu.se184491.loadmaster_be.constant.optimization.PackingReview3;
import fu.se184491.loadmaster_be.service.trip.DriverAssignment;
import fu.se184491.loadmaster_be.service.trip.RequirementPackageRules;
import fu.se184491.loadmaster_be.service.trip.TripPackageResolver;
import fu.se184491.loadmaster_be.service.trip.VehicleCargoFit;
import fu.se184491.loadmaster_be.service.trip.TripService;
import fu.se184491.loadmaster_be.service.trip.TripStatusService;
import fu.se184491.loadmaster_be.service.vehicle.VehicleDepartureEligibility;
import jakarta.persistence.criteria.JoinType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
public class TripServiceImpl implements TripService {

    private final CargoPackageRepository cargoPackageRepository;
    private final CompanyWarehouseRepository companyWarehouseRepository;
    private final TripRepository tripRepository;
    private final VehicleDepartureEligibility vehicleEligibility;
    private final VehicleRepository vehicleRepository;
    private final UserRepository userRepository;
    private final CurrentUserService currentUserService;
    private final DeliveryStopRepository deliveryStopRepository;
    private final DeliveryRequirementRepository deliveryRequirementRepository;
    private final RoutePlanRepository routePlanRepository;
    private final TripStatusService tripStatusService;
    private final LoadPlanRepository loadPlanRepository;
    private final RequirementCargoPriority requirementCargoPriority;
    private final TripPackageResolver tripPackageResolver;
    private final LoadingExecutionRepository loadingExecutionRepository;
    private final SupersededLoadJobs supersededLoadJobs;

    /** Cờ Review 3: thêm yêu cầu vào chuyến làm xe trượt lớp 1 thì từ chối (giai đoạn 5, G8). */
    @Value(PackingReview3.FLAG)
    private boolean packingReview3;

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

        Region.requireSame(creator.getRegion(), warehouse.getRegion());
        if (request.destinationWarehouseId() == null) throw new AppException(ErrorCode.INVALID_INPUT);
        CompanyWarehouse destination = companyWarehouseRepository
                .findByIdAndCompanyId(request.destinationWarehouseId(), companyId)
                .filter(w -> w.isActive() && w.getRegion() != null && w.getLatitude() != null && w.getLongitude() != null)
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT, "Kho đích không hợp lệ"));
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

        Region.requireSame(creator.getRegion(), vehicle.getRegion());

        // 2b. Review 3 giai đoạn 5 (G7): tạo chuyến kèm yêu cầu giao trong cùng giao dịch — xe phải chở được hàng của
        //     các yêu cầu (lớp 1, errors.issues); lỗi ở bất kỳ bước nào thì không tạo gì.
        List<Long> requirementIds = request.requirementIds();
        if (requirementIds != null) {
            if (requirementIds.isEmpty() || requirementIds.stream().anyMatch(Objects::isNull)
                    || new HashSet<>(requirementIds).size() != requirementIds.size()) {
                throw new AppException(ErrorCode.INVALID_INPUT, "Danh sách yêu cầu giao không hợp lệ");
            }
            List<CargoPackage> cargo = new ArrayList<>();
            for (Long requirementId : requirementIds) {
                deliveryRequirementRepository.findByIdAndCompanyId(requirementId, companyId)
                        .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
                List<Long> ids = cargoPackageRepository.findIdsByRequirementId(requirementId);
                if (!ids.isEmpty()) cargo.addAll(cargoPackageRepository.findAllById(ids));
            }
            VehicleCargoFit.requireCarries(vehicle.getVehicleType(), cargo, !packingReview3);
        }

        // 3. Kiểm tra tài xế (không bắt buộc).
        User driver = request.driverId() == null ? null : DriverAssignment
                .lockForDirectAssignment(userRepository, tripRepository, companyId, request.driverId(), creator.getRegion());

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
                .region(creator.getRegion())
                .tripCode(tripCode)
                .tripName(request.tripName().trim())
                .departureTime(request.departureTime())

                .originWarehouse(warehouse)
                .destinationWarehouse(destination)
                .originName(warehouse.getWarehouseName())
                .originAddress(warehouse.getAddress())
                .originLatitude(warehouse.getLatitude())
                .originLongitude(warehouse.getLongitude())

                .status(TripStatus.DRAFT)
                .createdAt(Instant.now())
                .build();

        Trip savedTrip = tripRepository.save(trip);
        if (requirementIds != null) {
            // Gán từng yêu cầu theo đúng thứ tự giao bằng chính hàm gán hiện có (cùng luật, cùng mã lỗi).
            for (Long requirementId : requirementIds) {
                assignRequirementToTrip(savedTrip.getId(), requirementId);
            }
        }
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

        Region workRegion = RegionalRules.workRegion(currentUser);
        List<User> drivers =
                userRepository.findByCompanyIdAndUserRoleTypeAndStatus(
                        companyId,
                        UserRole.DRIVER,
                        UserStatus.ACTIVE
                );

        Set<Long> busy = new HashSet<>(tripRepository.findAssignedDriverIds(companyId, TripStatus.UNFINISHED));
        return drivers.stream()
                .filter(driver -> driver.getRegion() == workRegion)
                .map(driver -> new DriverResponse(
                        driver.getId(),
                        driver.getFullName(),
                        busy.contains(driver.getId())
                ))
                .toList();
    }

    private Trip visibleTrip(Long tripId) {
        Long companyId = currentUserService.getCurrentCompanyId();
        User actor = currentUserService.getCurrentUser();
        boolean driver = actor.getUserRoleType() == UserRole.DRIVER;
        Region region = driver ? null : RegionalRules.viewRegion(actor);
        return tripRepository.findByIdAndCompanyId(tripId, companyId)
                .filter(trip -> driver
                        ? trip.getDriver() != null && actor.getId().equals(trip.getDriver().getId())
                        : region == null || trip.getRegion() == region)
                .orElseThrow(() -> new AppException(ErrorCode.TRIP_NOT_FOUND));
    }

    @Override
    @Transactional(readOnly = true)
    public TripResponse getTripById(Long tripId) {
        return toResponse(visibleTrip(tripId));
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

        // Vùng làm việc dùng tính lương. Tài xế vẫn theo chuyến được giao khi đi liên vùng.
        boolean driver = currentUser.getUserRoleType() == UserRole.DRIVER;
        Region region = driver ? null : RegionalRules.viewRegion(currentUser);
        Specification<Trip> spec = (root, query, cb) -> {

            // Chỉ fetch quan hệ khi lấy danh sách Trips.
            // Không fetch trong truy vấn COUNT của phân trang.
            if (query.getResultType() != Long.class
                    && query.getResultType() != long.class) {

                root.fetch("vehicle", JoinType.LEFT);
                root.fetch("driver", JoinType.LEFT);
            }

            var sameCompany = cb.equal(root.get("company").get("id"), companyId);
            if (driver) {
                return cb.and(sameCompany, cb.equal(root.get("driver").get("id"), currentUser.getId()));
            }
            return region == null ? sameCompany : cb.and(sameCompany, cb.equal(root.get("region"), region));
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
        Trip trip = visibleTrip(tripId);

        // Lấy Stops cùng Delivery Requirements trong một SELECT.
        List<TripStopResponse> stops = deliveryStopRepository
                .findByTripIdWithRequirementOrderByStopSequenceAsc(tripId)
                .stream()
                .map(TripStopResponse::fromEntity)
                .toList();

        return TripDetailResponse.builder()
                .trip(toResponse(trip))
                .stops(stops)
                .loadingCompleted(loadingCompleted(trip))
                .build();
    }

    /**
     * Kho đã xếp xong: phiên xếp mới nhất của chuyến đã hoàn tất. Không hỏi "có phiên nào đã xong": chuyến quay về lập kế
     * hoạch rồi xếp lại thì phiên cũ không nói gì về lần xếp này. Ngoài các trạng thái dưới thì không cần đọc phiên.
     */
    private boolean loadingCompleted(Trip trip) {
        return switch (trip.getStatus()) {
            case LOADING, IN_TRANSIT, DELIVERED -> loadingExecutionRepository.findLatestByTripIds(List.of(trip.getId()))
                    .stream().anyMatch(session -> session.getStatus() == LoadingExecutionStatus.COMPLETED);
            default -> false;
        };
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
        if (trip.getRegion() != null || requirement.getRegion() != null) {
            Region.requireSame(trip.getRegion(), requirement.getRegion());
            Region.requireSame(trip.getRegion(), currentUserService.getCurrentUser().getRegion());
        }
        if (requirement.getStatus() != DeliveryRequirementStatus.PENDING
                || requirement.getTrip() != null) {
            throw new AppException(
                    ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION
            );
        }

        // 5. Kiểm tra yêu cầu đã tiếp nhận đủ kiện (luật dùng chung với gợi ý xe: RequirementPackageRules).
        int expected = RequirementPackageRules.requireExpected(requirement.getExpectedPackageCount());
        List<Long> packageIds = cargoPackageRepository.findIdsByRequirementId(requirementId);
        List<CargoPackage> packages = packageIds.isEmpty() ? List.of()
                : cargoPackageRepository.findAllByIdForUpdate(packageIds);
        RequirementPackageRules.requireComplete(companyId, expected, packageIds, packages,
                () -> deliveryRequirementRepository.countOtherAssignedPackageLinks(packageIds, requirementId));

        // 6. Đề phòng yêu cầu đã có điểm giao (bỏ qua điểm của chuyến đã huỷ).
        if (deliveryStopRepository
                .existsByDeliveryRequirementIdAndTrip_StatusNot(
                        requirementId,
                        TripStatus.CANCELLED
                )) {
            throw new AppException(ErrorCode.INVALID_DELIVERY_REQUIREMENT_TRANSITION);
        }

        // Kiện còn mang điểm đến của yêu cầu giữ nó trước đây thì không ghép được với điểm giao nào.
        PackageDestinations.repair(requirement);

        // Trước khi ghi điểm giao (thứ tự khoá: xem SupersededLoadJobs).
        supersededLoadJobs.lockFenced(tripId);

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

        // Hàng của chuyến vừa thêm: lần tối ưu đang chạy dừng lại, phương án xếp đã có tính cho hàng cũ, thành lỗi thời.
        supersededLoadJobs.end(trip, SupersededLoadJobs.TRIP_INPUT_CHANGED);
        loadPlanRepository.markStaleByTripId(tripId);

        // 10. Thêm điểm giao làm tuyến đã tối ưu không còn đúng: bỏ tuyến, chuyến về Nháp.
        if (trip.getStatus() == TripStatus.PLANNED || trip.getRoutePlan() != null) {
            tripStatusService.invalidateRoute(
                    trip,
                    currentUserService.getCurrentUser().getId()
            );
        }

        // 11. Review 3 giai đoạn 5 (G8): xe của chuyến phải còn chở được cả hàng sau khi thêm (lớp 1); không thì từ
        //     chối và giao dịch quay lại — không lưu gì. Bớt yêu cầu thì luôn được.
        if (packingReview3 && trip.getVehicle() != null) {
            VehicleCargoFit.requireCarries(trip.getVehicle().getVehicleType(),
                    tripPackageResolver.packagesOfTrip(tripId), false);
        }

        return TripStopResponse.fromEntity(savedStop);
    }

    @Override
    @Transactional(readOnly = true)
    public TripVehicleConfigResponse getTripVehicleConfig(Long tripId) {
        Trip trip = visibleTrip(tripId);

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
                VehicleBodyStyle.nameOf(type)
        );
    }


    private TripResponse toResponse(Trip trip) {
        return TripResponse.builder()
                .id(trip.getId())
                .tripCode(trip.getTripCode())
                .region(trip.getRegion())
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
                .destinationWarehouseId(trip.getDestinationWarehouse() == null ? null : trip.getDestinationWarehouse().getId())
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
                .region(trip.getRegion())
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
                .destinationWarehouseId(trip.getDestinationWarehouse() == null ? null : trip.getDestinationWarehouse().getId())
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
