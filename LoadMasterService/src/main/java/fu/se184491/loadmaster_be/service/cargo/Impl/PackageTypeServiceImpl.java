
package fu.se184491.loadmaster_be.service.cargo.Impl;

import fu.se184491.loadmaster_be.dto.request.packagetype.PackageTypeRequest;
import fu.se184491.loadmaster_be.dto.response.packagetype.PackageTypeResponse;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.repository.cargo.PackageTypeRepository;
import fu.se184491.loadmaster_be.service.cargo.PackageTypeService;
import fu.se184491.loadmaster_be.service.cargo.PackedCargoTrips;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class PackageTypeServiceImpl implements PackageTypeService {

    private final PackageTypeRepository packageTypeRepository;
    private final CurrentUserService currentUserService;
    private final PackedCargoTrips packedCargoTrips;

    /** Những gì bộ tối ưu xếp hàng đọc của một loại kiện, để so trước và sau khi ghi (10, 10.0 và 10.00 là một). */
    private static List<Object> packingInputOf(PackageType type) {
        BigDecimal maxStackWeightKg = type.getMaxStackWeightKg();
        return Arrays.<Object>asList(
                type.getLength(),
                type.getWidth(),
                type.getHeight(),
                maxStackWeightKg == null ? null : maxStackWeightKg.stripTrailingZeros().toPlainString(),
                type.getRotationAllowed(),
                type.getAllowRotateX(),
                type.getAllowRotateY(),
                type.getAllowRotateZ(),
                type.getFragile()
        );
    }

    @Override
    @Transactional
    public PackageTypeResponse createPackageType(
            Long companyId,
            PackageTypeRequest request
    ) {
        request.validatePackingClearFields();
        User currentUser = currentUserService.getCurrentUser();

        Long currentCompanyId = getCurrentCompanyId();
        String typeCode = normalizeTypeCode(request.getTypeCode());

        if (typeCode != null &&
                packageTypeRepository.existsByCompanyIdAndTypeCodeIgnoreCase(
                        currentCompanyId, typeCode)) {
            throw new AppException(ErrorCode.PACKAGE_TYPE_CODE_ALREADY_EXISTS);
        }

        PackageType packageType = PackageType.builder()
                .company(currentUser.getCompany())
                .typeCode(typeCode)
                .name(request.getName().trim())
                .length(request.getLength())
                .width(request.getWidth())
                .height(request.getHeight())
                .weightKg(request.getWeightKg())
                .maxStackingWeightKg(request.getMaxStackingWeightKg())
                .topLoadCapacityKgM2(request.getTopLoadCapacityKgM2())
                .minSupportRatio(request.getMinSupportRatio())
                .isFragile(defaultFalse(request.getIsFragile()))
                .rotationAllowed(defaultTrue(request.getRotationAllowed()))
                .allowRotateX(defaultTrue(request.getAllowRotateX()))
                .allowRotateY(defaultTrue(request.getAllowRotateY()))
                .allowRotateZ(defaultTrue(request.getAllowRotateZ()))
                .build();

        PackageType saved = packageTypeRepository.save(packageType);

        return toResponse(saved);
    }

    @Override
    @Transactional
    public PackageTypeResponse updatePackageType(
            Long companyId,
            Long id,
            PackageTypeRequest request
    ) {
        request.validatePackingClearFields();
        Long currentCompanyId = getCurrentCompanyId();

        // Khoá trước khi đọc: hai người cùng sửa thì người sau so với số người trước vừa ghi.
        packageTypeRepository.lockIdsByCompany(currentCompanyId, id);
        PackageType packageType = packageTypeRepository
                .findByIdAndCompanyId(id, currentCompanyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.PACKAGE_TYPE_NOT_FOUND)
                );

        String typeCode = normalizeTypeCode(request.getTypeCode());

        if (typeCode != null &&
                packageTypeRepository.existsByCompanyIdAndTypeCodeIgnoreCaseAndIdNot(
                        currentCompanyId, typeCode, id)) {
            throw new AppException(ErrorCode.PACKAGE_TYPE_CODE_ALREADY_EXISTS);
        }

        List<Object> before = packingInputOf(packageType);

        packageType.setTypeCode(typeCode);
        packageType.setName(request.getName().trim());
        packageType.setLength(request.getLength());
        packageType.setWidth(request.getWidth());
        packageType.setHeight(request.getHeight());
        packageType.setWeightKg(request.getWeightKg());
        // Trường tuỳ chọn: không gửi → giữ giá trị đang có; xoá tải trên tối đa bằng clearFields.
        if (request.clears(PackageTypeRequest.MAX_STACKING_WEIGHT_KG)) {
            packageType.setMaxStackWeightKg(null);
        } else if (request.getMaxStackingWeightKg() != null) {
            packageType.setMaxStackWeightKg(request.getMaxStackingWeightKg());
        }
        if (request.getTopLoadCapacityKgM2() != null) {
            packageType.setTopLoadCapacityKgM2(request.getTopLoadCapacityKgM2());
        }
        if (request.getMinSupportRatio() != null) {
            packageType.setMinSupportRatio(request.getMinSupportRatio());
        }

        packageType.setFragile(defaultFalse(request.getIsFragile()));
        packageType.setRotationAllowed(defaultTrue(request.getRotationAllowed()));
        packageType.setAllowRotateX(defaultTrue(request.getAllowRotateX()));
        packageType.setAllowRotateY(defaultTrue(request.getAllowRotateY()));
        packageType.setAllowRotateZ(defaultTrue(request.getAllowRotateZ()));

        if (!before.equals(packingInputOf(packageType))) {
            packedCargoTrips.packageTypeChanged(currentCompanyId, id);
        }

        return toResponse(packageType);
    }

    @Override
    @Transactional(readOnly = true)
    public PackageTypeResponse getPackageTypeById(
            Long companyId,
            Long id
    ) {
        Long currentCompanyId = getCurrentCompanyId();

        PackageType packageType = packageTypeRepository
                .findByIdAndCompanyId(id, currentCompanyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.PACKAGE_TYPE_NOT_FOUND)
                );

        return toResponse(packageType);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PackageTypeResponse> getAllPackageTypes(
            Long companyId,
            Pageable pageable
    ) {
        Long currentCompanyId = getCurrentCompanyId();

        return packageTypeRepository
                .findByCompanyId(currentCompanyId, pageable)
                .map(this::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PackageTypeResponse> searchPackageTypes(Long companyId, String search, Pageable pageable) {
        Long currentCompanyId = getCurrentCompanyId();
        var page = fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.pageable(
            pageable, null, null, fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.TYPES);
        return packageTypeRepository.findAll(
            fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.types(currentCompanyId, search, page.getSort()),
            fu.se184491.loadmaster_be.service.cargo.WarehouseListQuery.window(page)).map(this::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PackageTypeResponse> getAllPackageTypes(Long companyId) {
        Long currentCompanyId = getCurrentCompanyId();

        return packageTypeRepository
                .findByCompanyId(currentCompanyId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public void deletePackageType(Long companyId, Long id) {
        Long currentCompanyId = getCurrentCompanyId();

        PackageType packageType = packageTypeRepository
                .findByIdAndCompanyId(id, currentCompanyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.PACKAGE_TYPE_NOT_FOUND)
                );

        packageTypeRepository.delete(packageType);
    }

    private PackageTypeResponse toResponse(PackageType entity) {
        return PackageTypeResponse.builder()
                .id(entity.getId())
                .companyId(
                        entity.getCompany() != null
                                ? entity.getCompany().getId()
                                : null
                )
                .typeCode(entity.getTypeCode())
                .name(entity.getName())
                .length(entity.getLength())
                .width(entity.getWidth())
                .height(entity.getHeight())
                .weightKg(entity.getWeightKg())
                .maxStackingWeightKg(entity.getMaxStackWeightKg())
                .topLoadCapacityKgM2(entity.getTopLoadCapacityKgM2())
                .minSupportRatio(entity.getMinSupportRatio())
                .isFragile(entity.getFragile())
                .rotationAllowed(entity.getRotationAllowed())
                .allowRotateX(entity.getAllowRotateX())
                .allowRotateY(entity.getAllowRotateY())
                .allowRotateZ(entity.getAllowRotateZ())
                .build();
    }

    private Long getCurrentCompanyId() {
        return getCurrentCompanyId(currentUserService.getCurrentUser());
    }

    private Long getCurrentCompanyId(User currentUser) {
        if (currentUser.getCompany() == null) {
            throw new AppException(ErrorCode.COMPANY_REQUIRED);
        }

        return currentUser.getCompany().getId();
    }

    private boolean defaultTrue(Boolean value) {
        return value == null || value;
    }

    private boolean defaultFalse(Boolean value) {
        return Boolean.TRUE.equals(value);
    }

    private String normalizeTypeCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }
}
