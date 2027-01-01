package fu.se184491.loadmaster_be.service.vehicle.Impl;

import fu.se184491.loadmaster_be.dto.PageResponse;
import fu.se184491.loadmaster_be.dto.request.vehicle.CreateVehicleTypeObstacleRequest;
import fu.se184491.loadmaster_be.dto.request.vehicle.CreateVehicleTypeRequest;
import fu.se184491.loadmaster_be.dto.request.vehicle.VehicleTypeRequest;
import fu.se184491.loadmaster_be.dto.response.vehicle.VehicleTypeObstacleResponse;
import fu.se184491.loadmaster_be.dto.response.vehicle.VehicleTypeResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleType;
import fu.se184491.loadmaster_be.entity.vehicle.VehicleTypeObstacle;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.constant.trip.TripStatus;
import fu.se184491.loadmaster_be.constant.vehicle.VehicleBodyStyle;
import fu.se184491.loadmaster_be.repository.optimization.LoadPlanRepository;
import fu.se184491.loadmaster_be.repository.trip.TripRepository;
import fu.se184491.loadmaster_be.repository.vehicle.VehicleTypeRepository;
import fu.se184491.loadmaster_be.service.optimization.SupersededLoadJobs;
import fu.se184491.loadmaster_be.service.vehicle.VehicleTypeService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class VehicleTypeServiceImpl implements VehicleTypeService {

    private final VehicleTypeRepository vehicleTypeRepository;
    // We would need CompanyRepository here to get company reference, simulating with EntityManager or proxy
    // Assuming companyId is valid from the context, we can use a proxy reference to avoid DB hit for company lookup
    private final jakarta.persistence.EntityManager entityManager;
    private final CurrentUserService currentUserService;
    private final fu.se184491.loadmaster_be.repository.vehicle.VehicleRepository vehicleRepository;
    private final TripRepository tripRepository;
    private final LoadPlanRepository loadPlanRepository;
    private final SupersededLoadJobs supersededLoadJobs;


    @Transactional
    public VehicleTypeResponse createVehicleType(
            CreateVehicleTypeRequest request
    ) {
        User currentUser =
                currentUserService.getCurrentUser();


        validateDoor(request);
        validateAxle(request);
        VehicleBodyStyle bodyStyle = bodyStyleOf(request);


        if (currentUser.getCompany() == null) {
            throw new AppException(
                    ErrorCode.COMPANY_REQUIRED
            );
        }

        VehicleType vehicleType =
                VehicleType.builder()
                        .company(currentUser.getCompany())
                        .name(request.name())

                        .innerLength(request.innerLength())
                        .innerWidth(request.innerWidth())
                        .innerHeight(request.innerHeight())
                        .doorWidth(request.doorWidth())
                        .doorHeight(request.doorHeight())

                        .maxPayloadKg(request.maxPayloadKg())
                        .frontAxleLimitKg(
                                request.frontAxleLimitKg()
                        )
                        .rearAxleLimitKg(
                                request.rearAxleLimitKg()
                        )
                        .frontAxleX(request.frontAxleX())
                        .rearAxleX(request.rearAxleX())
                        .emptyFrontAxleLoadKg(request.emptyFrontAxleLoadKg())
                        .emptyRearAxleLoadKg(request.emptyRearAxleLoadKg())
                        .maxCogOffsetRatio(
                                request.maxCogOffsetRatio() != null
                                        ? request.maxCogOffsetRatio()
                                        : new BigDecimal("0.15")
                        )
                        .maxCogOffsetRatioY(request.maxCogOffsetRatioY())
                        .floorLoadCapacityKgM2(request.floorLoadCapacityKgM2())
                        .hazardousCapable(
                                Boolean.TRUE.equals(
                                        request.hazardousCapable()
                                )
                        )
                        .bodyStyle(bodyStyle)
                        .build();

        if (request.obstacles() != null) {
            for (
                    CreateVehicleTypeObstacleRequest obstacleRequest
                    : request.obstacles()
            ) {
                vehicleType.addObstacle(toObstacle(obstacleRequest));
            }
        }

        VehicleType savedVehicleType = vehicleTypeRepository.save(vehicleType);

        return toResponse(savedVehicleType);
    }

    /**
     * Thông số trục cho HC-12: đủ cả sáu số hoặc không số nào (OptimizeService bỏ qua HC-12 khi không có số nào,
     * khi khai thiếu hay khai vô lý — chuyến vẫn chạy nhưng không có số tải trục); trục sau phải nằm sau trục trước.
     */
    static void validateAxle(CreateVehicleTypeRequest request) {
        List<BigDecimal> values = java.util.Arrays.asList(
                request.frontAxleX(), request.rearAxleX(),
                request.frontAxleLimitKg(), request.rearAxleLimitKg(),
                request.emptyFrontAxleLoadKg(), request.emptyRearAxleLoadKg());
        long present = values.stream().filter(java.util.Objects::nonNull).count();
        if (present == 0) {
            return;
        }
        if (present != values.size()) {
            throw new AppException(ErrorCode.VEHICLE_AXLE_CONFIG_INCOMPLETE);
        }
        if (request.rearAxleX().compareTo(request.frontAxleX()) <= 0) {
            throw new AppException(ErrorCode.VEHICLE_AXLE_ORDER);
        }
    }

    /**
     * Kiểu thân xe gửi lên: null khi không gửi, tên của {@link VehicleBodyStyle} khi có. Giá trị lạ (kể cả chuỗi trống, chữ
     * thường) là VEHICLE_BODY_STYLE_INVALID; gửi kèm {@code clearBodyStyle: true} là INVALID_INPUT.
     */
    static VehicleBodyStyle bodyStyleOf(CreateVehicleTypeRequest request) {
        String value = request.bodyStyle();
        if (value == null) {
            return null;
        }
        if (Boolean.TRUE.equals(request.clearBodyStyle())) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Không gửi cùng lúc bodyStyle và clearBodyStyle");
        }
        try {
            return VehicleBodyStyle.valueOf(value);
        } catch (IllegalArgumentException unknown) {
            throw new AppException(ErrorCode.VEHICLE_BODY_STYLE_INVALID);
        }
    }

    /** Cửa khoang hàng (cm): cả hai số hoặc không số nào, dương, không vượt lòng thùng. */
    private static void validateDoor(CreateVehicleTypeRequest request) {
        Integer doorWidth = request.doorWidth();
        Integer doorHeight = request.doorHeight();
        if ((doorWidth == null) != (doorHeight == null)) {
            throw new AppException(ErrorCode.VEHICLE_WIDTH_HIGH);
        }
        if (doorWidth != null) {
            if (doorWidth <= 0 || doorHeight <= 0) {
                throw new AppException(ErrorCode.VEHICLE_SIZE);
            }
            if (doorWidth > request.innerWidth()) {
                throw new AppException(ErrorCode.WIDTH_RATIO);
            }
            if (doorHeight > request.innerHeight()) {
                throw new AppException(ErrorCode.HIGH_RATIO);
            }
        }
    }

    private static VehicleTypeObstacle toObstacle(CreateVehicleTypeObstacleRequest obstacleRequest) {
        return
                        VehicleTypeObstacle.builder()
                                .name(
                                        obstacleRequest.name()
                                )
                                .type(
                                        obstacleRequest.type()
                                )
                                .x(obstacleRequest.x())
                                .y(obstacleRequest.y())
                                .z(obstacleRequest.z())
                                .length(
                                        obstacleRequest.length()
                                )
                                .width(
                                        obstacleRequest.width()
                                )
                                .height(
                                        obstacleRequest.height()
                                )
                                .loadBearing(
                                        Boolean.TRUE.equals(
                                                obstacleRequest
                                                        .loadBearing()
                                        )
                                )
                                .build();
    }

    /**
     * Sửa loại xe: tên, lòng thùng, cửa, tải trọng, giới hạn trục, độ lệch trọng tâm thay hẳn bằng số gửi lên; độ lệch trọng tâm,
     * hàng nguy hiểm và danh sách vật cản vắng thì giữ như cũ. Vị trí trục và tải rỗng không sửa ở đây. Đổi phần nào ngoài tên thì
     * phương án của chuyến chưa rời kho dùng xe thuộc loại này thành lỗi thời. Kiểu thân xe vắng thì giữ, {@code clearBodyStyle}
     * bỏ về trống; đổi kiểu thân xe không làm phương án lỗi thời (chỉ đổi hình 3D).
     */
    // PUT /api/vehicle-types/{id}
    @Override
    @Transactional
    public VehicleTypeResponse updateVehicleType(Long id, CreateVehicleTypeRequest request) {
        Long companyId = currentUserService.getCurrentCompanyId();
        VehicleType type = vehicleTypeRepository.findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.VEHICLE_TYPE_NOT_FOUND));
        validateDoor(request);
        validateAxle(request);
        VehicleBodyStyle bodyStyle = bodyStyleOf(request);

        String before = specOf(type);
        type.setName(request.name().trim());
        type.setInnerLength(request.innerLength());
        type.setInnerWidth(request.innerWidth());
        type.setInnerHeight(request.innerHeight());
        type.setDoorWidth(request.doorWidth());
        type.setDoorHeight(request.doorHeight());
        type.setMaxPayloadKg(request.maxPayloadKg());
        type.setFrontAxleLimitKg(request.frontAxleLimitKg());
        type.setRearAxleLimitKg(request.rearAxleLimitKg());
        type.setFrontAxleX(request.frontAxleX());
        type.setRearAxleX(request.rearAxleX());
        type.setEmptyFrontAxleLoadKg(request.emptyFrontAxleLoadKg());
        type.setEmptyRearAxleLoadKg(request.emptyRearAxleLoadKg());
        if (request.maxCogOffsetRatio() != null) {
            type.setMaxCogOffsetRatio(request.maxCogOffsetRatio());
        }
        // Trường mới (spec 8.1): FE cũ không gửi → giữ giá trị đang có, không xoá.
        if (request.maxCogOffsetRatioY() != null) {
            type.setMaxCogOffsetRatioY(request.maxCogOffsetRatioY());
        }
        if (request.floorLoadCapacityKgM2() != null) {
            type.setFloorLoadCapacityKgM2(request.floorLoadCapacityKgM2());
        }
        if (request.hazardousCapable() != null) {
            type.setHazardousCapable(request.hazardousCapable());
        }
        // Kiểu thân xe: vắng là giữ (client cũ không gửi); clearBodyStyle bỏ về trống. Không thuộc specOf: chỉ đổi hình 3D.
        if (bodyStyle != null) {
            type.setBodyStyle(bodyStyle);
        } else if (Boolean.TRUE.equals(request.clearBodyStyle())) {
            type.setBodyStyle(null);
        }
        if (request.obstacles() != null) {
            for (VehicleTypeObstacle obstacle : List.copyOf(type.getObstacles())) {
                type.removeObstacle(obstacle);
            }
            request.obstacles().forEach(obstacle -> type.addObstacle(toObstacle(obstacle)));
        }

        if (!before.equals(specOf(type))) {
            List<Trip> trips = lockPlanningTripsOf(id, companyId);
            supersededLoadJobs.end(trips, SupersededLoadJobs.TRIP_INPUT_CHANGED);
            trips.forEach(trip -> loadPlanRepository.markStaleByTripId(trip.getId()));
        }
        return toResponse(vehicleTypeRepository.save(type));
    }

    /**
     * Khoá các chuyến chưa rời kho dùng loại xe này rồi khoá các xe của loại: chuyến trước, xe sau, cùng thứ tự với lệnh đổi xe của chuyến
     * và lệnh nhận lần tối ưu. Chuyến vừa nhận xe thuộc loại này giữa hai lần khoá thì chưa được khoá; khoá thêm lúc này là ngược thứ tự
     * nên từ chối để người dùng làm lại.
     */
    private List<Trip> lockPlanningTripsOf(Long typeId, Long companyId) {
        List<TripStatus> planning = List.of(TripStatus.DRAFT, TripStatus.PLANNED);
        List<Trip> locked = tripRepository.findByVehicleTypeIdForUpdate(companyId, typeId, planning);
        vehicleRepository.findByVehicleTypeIdForUpdate(typeId);
        Set<Long> ids = locked.stream().map(Trip::getId).collect(Collectors.toSet());
        if (!tripRepository.findByVehicle_VehicleType_IdAndStatusIn(typeId, planning).stream()
                .allMatch(trip -> ids.contains(trip.getId()))) {
            throw new AppException(ErrorCode.REQUEST_IN_PROGRESS);
        }
        return locked;
    }

    /** Mọi số của loại xe mà phương án xếp hàng dùng (không gồm tên), để biết lần sửa có đổi đầu vào tối ưu không. */
    private static String specOf(VehicleType type) {
        StringBuilder spec = new StringBuilder()
                .append(type.getInnerLength()).append('|')
                .append(type.getInnerWidth()).append('|')
                .append(type.getInnerHeight()).append('|')
                .append(type.getDoorWidth()).append('|')
                .append(type.getDoorHeight()).append('|')
                .append(plain(type.getMaxPayloadKg())).append('|')
                .append(plain(type.getFrontAxleLimitKg())).append('|')
                .append(plain(type.getRearAxleLimitKg())).append('|')
                .append(plain(type.getFrontAxleX())).append('|')
                .append(plain(type.getRearAxleX())).append('|')
                .append(plain(type.getEmptyFrontAxleLoadKg())).append('|')
                .append(plain(type.getEmptyRearAxleLoadKg())).append('|')
                .append(plain(type.getMaxCogOffsetRatio())).append('|')
                .append(plain(type.getMaxCogOffsetRatioY())).append('|')
                .append(plain(type.getFloorLoadCapacityKgM2())).append('|')
                .append(type.getHazardousCapable());
        for (VehicleTypeObstacle obstacle : type.getObstacles()) {
            spec.append('|').append(obstacle.getType())
                    .append(',').append(plain(obstacle.getX()))
                    .append(',').append(plain(obstacle.getY()))
                    .append(',').append(plain(obstacle.getZ()))
                    .append(',').append(obstacle.getLength())
                    .append(',').append(obstacle.getWidth())
                    .append(',').append(obstacle.getHeight())
                    .append(',').append(obstacle.getLoadBearing());
        }
        return spec.toString();
    }

    private static String plain(BigDecimal value) {
        return value == null ? "-" : value.stripTrailingZeros().toPlainString();
    }




    @Override
    @Transactional
    // DELETE /api/vehicle-types/{id}
    public void deleteVehicleType(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();
        VehicleType type = vehicleTypeRepository.findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.VEHICLE_TYPE_NOT_FOUND));
        // Kể cả xe đã ngừng sử dụng: bản ghi xe vẫn trỏ tới loại
        if (vehicleRepository.countByVehicleTypeId(id) > 0) {
            throw new AppException(ErrorCode.VEHICLE_TYPE_IN_USE);
        }
        vehicleTypeRepository.delete(type);
    }

    @Transactional(readOnly = true)
    public PageResponse<VehicleTypeResponse> getVehicleTypes(
            int page,
            int size,
            String search
    ) {
        User currentUser =
                currentUserService.getCurrentUser();

        if (currentUser.getCompany() == null) {
            throw new AppException(
                    ErrorCode.COMPANY_REQUIRED
            );
        }

        Long companyId =
                currentUser.getCompany().getId();

        Pageable pageable = PageRequest.of(
                page,
                size,
                Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id"))
        );

        Page<VehicleType> result;

        if (search != null && !search.isBlank()) {
            result =
                    vehicleTypeRepository
                            .findAllByCompanyIdAndNameContainingIgnoreCase(
                                    companyId,
                                    search.trim(),
                                    pageable
                            );
        } else {
            result =
                    vehicleTypeRepository
                            .findAllByCompanyId(
                                    companyId,
                                    pageable
                            );
        }

        List<Long> typeIds = result.getContent()
                .stream()
                .map(VehicleType::getId)
                .toList();

        Map<Long, Long> vehicleCounts = new HashMap<>();

        Map<Long, VehicleType> typesWithObstacles = new HashMap<>();

        if (!typeIds.isEmpty()) {

            // 1. Đếm số xe của toàn bộ loại xe trên trang.
            for (Object[] row : vehicleRepository
                    .countVehiclesByTypeIds(typeIds)) {

                Long typeId = (Long) row[0];
                Long count = (Long) row[1];

                vehicleCounts.put(typeId, count);
            }

            // 2. Tải Obstacles cho toàn bộ loại xe trên trang.
            for (VehicleType type : vehicleTypeRepository
                    .findAllWithObstaclesByIds(companyId, typeIds)) {

                typesWithObstacles.put(type.getId(), type);
            }
        }

        Page<VehicleTypeResponse> response = result.map(type -> {

            VehicleType loadedType = typesWithObstacles
                    .getOrDefault(type.getId(), type);

            long vehicleCount = vehicleCounts
                    .getOrDefault(type.getId(), 0L);

            return toResponse(loadedType, vehicleCount);
        });

        return PageResponse.of(
                "Vehicle types retrieved successfully",
                response
        );
    }

    private VehicleTypeResponse toResponse(
            VehicleType vehicleType,
            long vehicleCount
    ) {
        return VehicleTypeResponse.builder()
                .id(vehicleType.getId())
                .name(vehicleType.getName())

                .innerLength(vehicleType.getInnerLength())
                .innerWidth(vehicleType.getInnerWidth())
                .innerHeight(vehicleType.getInnerHeight())
                .doorWidth(vehicleType.getDoorWidth())
                .doorHeight(vehicleType.getDoorHeight())

                .maxPayloadKg(vehicleType.getMaxPayloadKg())
                .frontAxleLimitKg(vehicleType.getFrontAxleLimitKg())
                .rearAxleLimitKg(vehicleType.getRearAxleLimitKg())
                .frontAxleX(vehicleType.getFrontAxleX())
                .rearAxleX(vehicleType.getRearAxleX())
                .emptyFrontAxleLoadKg(vehicleType.getEmptyFrontAxleLoadKg())
                .emptyRearAxleLoadKg(vehicleType.getEmptyRearAxleLoadKg())
                .maxCogOffsetRatio(vehicleType.getMaxCogOffsetRatio())
                .maxCogOffsetRatioY(vehicleType.getMaxCogOffsetRatioY())
                .floorLoadCapacityKgM2(vehicleType.getFloorLoadCapacityKgM2())
                .hazardousCapable(vehicleType.getHazardousCapable())
                .bodyStyle(VehicleBodyStyle.nameOf(vehicleType))
                .obstacles(
                        vehicleType.getObstacles().stream()
                                .map(obstacle -> VehicleTypeObstacleResponse.builder()
                                        .id(obstacle.getId())
                                        .name(obstacle.getName())
                                        .type(obstacle.getType())
                                        .x(obstacle.getX())
                                        .y(obstacle.getY())
                                        .z(obstacle.getZ())
                                        .length(obstacle.getLength())
                                        .width(obstacle.getWidth())
                                        .height(obstacle.getHeight())
                                        .loadBearing(obstacle.getLoadBearing())
                                        .build()
                                ).toList()
                )
                .vehicleCount(vehicleCount)
                .build();
    }

    private VehicleTypeResponse toResponse(VehicleType vehicleType) {
        long vehicleCount = vehicleRepository.countByVehicleTypeId(
                vehicleType.getId()
        );

        return toResponse(vehicleType, vehicleCount);
    }
}
