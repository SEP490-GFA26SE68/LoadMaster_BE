package fu.se184491.loadmaster_be.service.company;

import fu.se184491.loadmaster_be.dto.request.company.CompanyWarehouseRequest;
import fu.se184491.loadmaster_be.dto.request.company.WarehouseRegionRequest;
import fu.se184491.loadmaster_be.dto.response.company.CompanyWarehouseResponse;
import fu.se184491.loadmaster_be.dto.response.company.TripDestinationResponse;
import fu.se184491.loadmaster_be.dto.response.company.WarehouseRegionResponse;

import java.util.List;

public interface CompanyWarehouseService {
    WarehouseRegionResponse lookupRegion(WarehouseRegionRequest request);

    List<TripDestinationResponse> getTripDestinations();

    List<CompanyWarehouseResponse> getWarehouses(
            boolean activeOnly
    );

    CompanyWarehouseResponse getWarehouse(Long warehouseId);

    CompanyWarehouseResponse createWarehouse(
            CompanyWarehouseRequest request
    );

    CompanyWarehouseResponse updateWarehouse(
            Long warehouseId,
            CompanyWarehouseRequest request
    );

    CompanyWarehouseResponse setDefaultWarehouse(
            Long warehouseId
    );

    CompanyWarehouseResponse setWarehouseActive(
            Long warehouseId,
            boolean active
    );
}
