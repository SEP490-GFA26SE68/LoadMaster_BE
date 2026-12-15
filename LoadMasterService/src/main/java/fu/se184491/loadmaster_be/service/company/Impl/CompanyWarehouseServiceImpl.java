package fu.se184491.loadmaster_be.service.company.Impl;


import fu.se184491.loadmaster_be.client.ApiboxClient;
import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.request.company.CompanyWarehouseRequest;
import fu.se184491.loadmaster_be.dto.request.company.WarehouseRegionRequest;
import fu.se184491.loadmaster_be.dto.response.company.TripDestinationResponse;
import fu.se184491.loadmaster_be.dto.response.company.WarehouseRegionResponse;
import fu.se184491.loadmaster_be.dto.response.company.CompanyWarehouseResponse;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.company.CompanyWarehouse;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.helpers.VietnamTime;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.company.CompanyWarehouseRepository;
import fu.se184491.loadmaster_be.service.company.CompanyWarehouseService;
import fu.se184491.loadmaster_be.service.company.RegionalRules;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CompanyWarehouseServiceImpl implements CompanyWarehouseService {

    private final CompanyWarehouseRepository warehouseRepository;
    private final CompanyRepository companyRepository;
    private final CurrentUserService currentUserService;
    private final ApiboxClient apibox;

    private Region resolveRegion(CompanyWarehouseRequest request) {
        if (request.latitude() == null || request.longitude() == null) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Cần chọn vị trí kho");
        }
        return apibox.lookupWageAt(request.latitude(), request.longitude(), LocalDate.now(VietnamTime.ZONE).toString()).region();
    }

    @Override
    public WarehouseRegionResponse lookupRegion(WarehouseRegionRequest request) {
        currentUserService.getCurrentCompanyId();
        return apibox.lookupWageAt(request.latitude(), request.longitude(), LocalDate.now(VietnamTime.ZONE).toString());
    }

    @Override
    @Transactional(readOnly = true)
    public List<TripDestinationResponse> getTripDestinations() {
        RegionalRules.workRegion(currentUserService.getCurrentUser());
        Long companyId = currentUserService.getCurrentCompanyId();
        return warehouseRepository.findByCompanyIdAndIsActiveTrueOrderByWarehouseNameAsc(companyId).stream()
                .filter(w -> w.getRegion() != null && w.getLatitude() != null && w.getLongitude() != null)
                .map(w -> new TripDestinationResponse(w.getId(), w.getWarehouseName(), w.getRegion()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<CompanyWarehouseResponse> getWarehouses(
            boolean activeOnly
    ) {
        Long companyId = currentUserService.getCurrentCompanyId();

        List<CompanyWarehouse> warehouses = activeOnly
                ? warehouseRepository
                .findByCompanyIdAndIsActiveTrueOrderByWarehouseNameAsc(companyId)
                : warehouseRepository
                .findByCompanyIdOrderByIsDefaultDescWarehouseNameAsc(companyId);

        Region region = RegionalRules.viewRegion(currentUserService.getCurrentUser());
        return warehouses.stream()
                .filter(w -> region == null || w.getRegion() == region)
                .map(CompanyWarehouseResponse::fromEntity)
                .toList();
    }

    @Transactional(readOnly = true)
    public CompanyWarehouseResponse getWarehouse(Long warehouseId) {
        Long companyId = currentUserService.getCurrentCompanyId();

        Region region = RegionalRules.viewRegion(currentUserService.getCurrentUser());
        CompanyWarehouse warehouse = warehouseRepository
                .findByIdAndCompanyId(warehouseId, companyId)
                .filter(w -> region == null || w.getRegion() == region)
                .orElseThrow(() ->
                        new AppException(ErrorCode.INVALID_INPUT)
                );

        return CompanyWarehouseResponse.fromEntity(warehouse);
    }

    @Transactional
    public CompanyWarehouseResponse createWarehouse(
            CompanyWarehouseRequest request
    ) {
        Long companyId = currentUserService.getCurrentCompanyId();

        Company company = companyRepository.findById(companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.COMPANY_NOT_FOUND)
                );

        // Kho đầu tiên của công ty sẽ được chọn mặc định.
        boolean makeDefault = warehouseRepository
                .findByCompanyIdOrderByIsDefaultDescWarehouseNameAsc(companyId)
                .isEmpty();

        CompanyWarehouse warehouse = CompanyWarehouse.builder()
                .company(company)
                .region(resolveRegion(request))
                .warehouseName(request.warehouseName().trim())
                .address(request.address().trim())
                .latitude(request.latitude())
                .longitude(request.longitude())
                .isDefault(makeDefault)
                .isActive(true)
                .build();

        CompanyWarehouse saved = warehouseRepository.save(warehouse);

        return CompanyWarehouseResponse.fromEntity(saved);
    }

    @Transactional
    public CompanyWarehouseResponse updateWarehouse(
            Long warehouseId,
            CompanyWarehouseRequest request
    ) {
        Long companyId = currentUserService.getCurrentCompanyId();

        CompanyWarehouse warehouse = warehouseRepository
                .findByIdAndCompanyId(warehouseId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.INVALID_INPUT)
                );

        var region = resolveRegion(request);
        if (warehouse.getRegion() != null) {
            Region.requireSame(warehouse.getRegion(), region);
        }
        warehouse.setRegion(region);
        warehouse.setWarehouseName(request.warehouseName().trim());
        warehouse.setAddress(request.address().trim());
        warehouse.setLatitude(request.latitude());
        warehouse.setLongitude(request.longitude());

        return CompanyWarehouseResponse.fromEntity(warehouse);
    }

    @Transactional
    public CompanyWarehouseResponse setDefaultWarehouse(
            Long warehouseId
    ) {
        Long companyId = currentUserService.getCurrentCompanyId();

        CompanyWarehouse selected = warehouseRepository
                .findByIdAndCompanyId(warehouseId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.INVALID_INPUT)
                );

        if (!selected.isActive()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        if (selected.isDefault()) {
            return CompanyWarehouseResponse.fromEntity(selected);
        }

        // Bỏ cờ mặc định cũ trước để không vi phạm
        // unique index trong PostgreSQL.
        warehouseRepository.clearDefaultWarehouse(companyId);

        // Repository dùng clearAutomatically = true,
        // nên phải truy vấn lại entity.
        CompanyWarehouse warehouse = warehouseRepository
                .findByIdAndCompanyId(warehouseId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.INVALID_INPUT)
                );

        warehouse.setDefault(true);
        warehouseRepository.flush();

        return CompanyWarehouseResponse.fromEntity(warehouse);
    }

    @Transactional
    public CompanyWarehouseResponse setWarehouseActive(
            Long warehouseId,
            boolean active
    ) {
        Long companyId = currentUserService.getCurrentCompanyId();

        CompanyWarehouse warehouse = warehouseRepository
                .findByIdAndCompanyId(warehouseId, companyId)
                .orElseThrow(() ->
                        new AppException(ErrorCode.INVALID_INPUT)
                );

        // Không cho ngừng hoạt động kho mặc định.
        // Cần chọn kho mặc định khác trước.
        if (!active && warehouse.isDefault()) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }

        warehouse.setActive(active);

        return CompanyWarehouseResponse.fromEntity(warehouse);
    }
}
